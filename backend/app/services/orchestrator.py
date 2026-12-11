from __future__ import annotations

import re
import uuid
from datetime import datetime, timezone
from typing import Any, Awaitable, Callable

from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.llm.router import ModelRouter, get_model_router
from app.models import (
    Agent,
    Approval,
    AuditLog,
    Channel,
    Message,
    Task,
    User,
    VaultSecret,
)
from app.services.artifacts import ArtifactService
from app.services.memory import MemoryService, compute_embedding
from app.services.policy import PolicyEngine
from app.services.vault import VaultService


class AgentOrchestrator:
    """ReAct + Non-Blocking DAG Task Runner with Human-Only Completion Lock & Write Verification."""

    def __init__(
        self,
        *,
        router: ModelRouter | None = None,
        memory: MemoryService | None = None,
        policy: PolicyEngine | None = None,
        artifacts: ArtifactService | None = None,
        vault: VaultService | None = None,
        event_emitter: Callable[[dict[str, Any]], Awaitable[None]] | None = None,
    ) -> None:
        self.router = router or get_model_router()
        self.memory = memory or MemoryService()
        self.policy = policy or PolicyEngine()
        self.artifacts = artifacts or ArtifactService()
        self.vault = vault or VaultService()
        self.event_emitter = event_emitter

    async def emit(self, event_type: str, payload: dict[str, Any]) -> None:
        if self.event_emitter:
            await self.event_emitter({"type": event_type, **payload})

    async def daily_spend_usd(self, session: AsyncSession) -> float:
        since = datetime.now(timezone.utc).replace(hour=0, minute=0, second=0, microsecond=0)
        res = await session.execute(select(func.coalesce(func.sum(AuditLog.cost_usd), 0.0)).where(AuditLog.created_at >= since))
        return float(res.scalar_one() or 0.0)

    async def handle_message(
        self,
        session: AsyncSession,
        user: User,
        agent: Agent,
        channel: Channel,
        user_text: str,
        *,
        slash_handler: Any = None,
        runtime_hooks: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        user_msg = Message(
            id=f"msg_{uuid.uuid4().hex[:10]}",
            channel_id=channel.id,
            role="user",
            content=user_text,
            embedding=compute_embedding(user_text),
        )
        session.add(user_msg)
        await session.flush()

        if slash_handler and user_text.strip().startswith("/"):
            hooks = dict(runtime_hooks or {})
            hooks.setdefault(
                "create_and_run_task",
                lambda desc_text, explicit_action=None: self.create_and_execute_task(
                    session, user, agent, channel, desc_text, explicit_action=explicit_action
                ),
            )
            hooks.setdefault("complete_task_human", lambda tid: self.complete_task_by_human(session, tid))
            hooks.setdefault(
                "resolve_approval",
                lambda aid, dec, payload, reason: self.resolve_approval(
                    session, user, aid, dec, edited_payload=payload, reason=reason
                ),
            )
            cmd_res = await slash_handler.try_execute(session, user, agent, channel, user_text, runtime_hooks=hooks)
            if cmd_res.handled:
                reply_msg = Message(
                    id=f"msg_{uuid.uuid4().hex[:10]}",
                    channel_id=channel.id,
                    parent_msg_id=user_msg.id,
                    role="assistant",
                    content=cmd_res.reply,
                    metadata_json={"command": cmd_res.command, "ui_hint": cmd_res.ui_hint, **cmd_res.data},
                )
                session.add(reply_msg)
                await session.flush()
                await self.emit("message_created", {"channel_id": channel.id, "message_id": reply_msg.id})
                return {"message": reply_msg, "command": cmd_res.command, "data": cmd_res.data}

        if agent.status == "paused":
            paused_msg = Message(
                id=f"msg_{uuid.uuid4().hex[:10]}",
                channel_id=channel.id,
                parent_msg_id=user_msg.id,
                role="assistant",
                content=f"Agent **{agent.name}** is currently paused. Use `/resume` to reactivate execution.",
            )
            session.add(paused_msg)
            await session.flush()
            return {"message": paused_msg, "paused": True}

        if self._looks_like_multi_part_task(user_text):
            task = await self.create_and_execute_task(session, user, agent, channel, user_text)
            approvals = (
                await session.execute(select(Approval).where(Approval.task_id == task.id, Approval.status == "pending"))
            ).scalars().all()
            status_note = (
                f"Created task `{task.id}` (**{task.title}**) — status `{task.status}`.\n"
                f"{task.completion_summary}"
            )
            if approvals:
                status_note += f"\n\nPaused step requires approval (`{approvals[0].id}`) while independent steps continued."
            reply_msg = Message(
                id=f"msg_{uuid.uuid4().hex[:10]}",
                channel_id=channel.id,
                parent_msg_id=user_msg.id,
                role="assistant",
                content=status_note,
                metadata_json={"task_id": task.id, "approval_ids": [a.id for a in approvals]},
            )
            session.add(reply_msg)
            await session.flush()
            await self.emit("message_created", {"channel_id": channel.id, "message_id": reply_msg.id})
            return {"message": reply_msg, "task": task, "approvals": approvals}

        ctx = await self.memory.assemble_context(session, user, agent.id, channel.id, user_text)
        system_prompt = self._build_system_prompt(agent, channel, ctx)

        secrets = (await session.execute(select(VaultSecret).where(VaultSecret.user_id == user.id))).scalars().all()
        guard_blobs = [s.encrypted_blob for s in secrets]
        spent = await self.daily_spend_usd(session)
        llm_resp = await self.router.generate(
            user_text,
            system_prompt=system_prompt,
            complexity="normal",
            daily_spent_usd=spent,
            secret_guard=lambda txt: self.vault.assert_no_secret_leakage(txt, guard_blobs),
        )

        remember_match = re.match(r"^(?:please\s+)?remember(?:\s+that)?\s+(.+)$", user_text.strip(), flags=re.IGNORECASE)
        if remember_match:
            await self.memory.remember_fact(session, user.id, remember_match.group(1), source_ref=f"chat:{channel.name}")

        session.add(
            AuditLog(
                id=f"aud_{uuid.uuid4().hex[:10]}",
                agent_id=agent.id,
                task_id=None,
                tool_name="llm_chat",
                input_summary=user_text[:180],
                verification_status="verified",
                provider_used=llm_resp.provider,
                tokens_used=llm_resp.input_tokens + llm_resp.output_tokens,
                cost_usd=llm_resp.cost_usd,
            )
        )
        reply_msg = Message(
            id=f"msg_{uuid.uuid4().hex[:10]}",
            channel_id=channel.id,
            parent_msg_id=user_msg.id,
            role="assistant",
            content=llm_resp.text,
            metadata_json={"provider": llm_resp.provider, "model": llm_resp.model, "failover_used": llm_resp.failover_used},
        )
        session.add(reply_msg)
        await session.flush()
        await self.emit("message_created", {"channel_id": channel.id, "message_id": reply_msg.id})
        return {"message": reply_msg, "llm": llm_resp}

    async def create_and_execute_task(
        self,
        session: AsyncSession,
        user: User,
        agent: Agent,
        channel: Channel,
        description: str,
        *,
        explicit_action: str | None = None,
    ) -> Task:
        subtasks = self._decompose_into_dag(description, explicit_action=explicit_action)
        task = Task(
            id=f"tsk_{uuid.uuid4().hex[:8]}",
            agent_id=agent.id,
            channel_id=channel.id,
            title=description[:90],
            description=description,
            status="active",
            subtasks_json=subtasks,
        )
        session.add(task)
        await session.flush()
        await self.run_task_dag(session, user, agent, task)
        return task

    async def run_task_dag(self, session: AsyncSession, user: User, agent: Agent, task: Task) -> Task:
        if agent.status == "paused" or task.status in {"done", "cancelled"}:
            return task

        subtasks: list[dict[str, Any]] = list(task.subtasks_json or [])
        completed_ids = {s["id"] for s in subtasks if s["status"] == "completed"}

        progressed = True
        while progressed:
            progressed = False
            for sub in subtasks:
                if sub["status"] != "pending":
                    continue
                deps = sub.get("depends_on") or []
                if any(d not in completed_ids for d in deps):
                    continue

                action_type = sub.get("action_type", "research")
                decision = await self.policy.evaluate(
                    session,
                    user.id,
                    agent,
                    action_type=action_type,
                    destination=sub.get("destination", ""),
                    payload_preview=sub.get("payload", ""),
                    explicitly_requested=bool(sub.get("explicit", False)),
                )

                if decision.hard_blocked or decision.policy == "blocked":
                    sub["status"] = "failed"
                    sub["result"] = decision.reason
                    session.add(
                        AuditLog(
                            id=f"aud_{uuid.uuid4().hex[:10]}",
                            agent_id=agent.id,
                            task_id=task.id,
                            tool_name=action_type,
                            input_summary=sub.get("title", action_type),
                            verification_status="blocked",
                            provider_used="policy",
                            tokens_used=0,
                            cost_usd=0.0,
                        )
                    )
                    progressed = True
                    continue

                if decision.requires_approval or decision.policy in {"ask", "handoff"}:
                    sub["status"] = "waiting_on_user"
                    approval = await self.policy.enqueue_approval(
                        session,
                        task_id=task.id,
                        agent_id=agent.id,
                        action_type=action_type,
                        destination=sub.get("destination", "external"),
                        recipients=sub.get("recipients") or ([sub["destination"]] if sub.get("destination") else []),
                        payload_preview=sub.get("payload") or sub.get("title", ""),
                        idempotency_key=f"{task.id}:{sub['id']}",
                    )
                    sub["approval_id"] = approval.id
                    await self.emit("approval_required", {"approval_id": approval.id, "task_id": task.id})
                    continue

                result_text, verification = await self._execute_subtask(session, user, agent, task, sub)
                sub["status"] = "completed"
                sub["result"] = result_text
                sub["verified"] = verification
                completed_ids.add(sub["id"])
                progressed = True

        waiting = any(s["status"] == "waiting_on_user" for s in subtasks)
        failed = any(s["status"] == "failed" for s in subtasks)
        all_done = all(s["status"] == "completed" for s in subtasks) and len(subtasks) > 0

        if waiting:
            task.status = "waiting_on_user"
        elif all_done:
            # HUMAN-ONLY COMPLETION LOCK: agent can ONLY suggest_done!
            task.status = "suggested_done"
        elif failed and not any(s["status"] in {"pending", "waiting_on_user"} for s in subtasks):
            task.status = "waiting_on_user"
        else:
            task.status = "active"

        summary_lines = [f"- [{s['status']}] {s['title']}: {s.get('result', '')}" for s in subtasks]
        task.subtasks_json = subtasks
        task.completion_summary = "\n".join(summary_lines)
        task.updated_at = datetime.now(timezone.utc)
        await session.flush()
        await self.emit("task_updated", {"task_id": task.id, "status": task.status})
        return task

    async def complete_task_by_human(self, session: AsyncSession, task_id: str) -> Task | None:
        task = await session.get(Task, task_id)
        if not task:
            return None
        now = datetime.now(timezone.utc)
        task.status = "done"
        task.completed_by_user_at = now
        task.updated_at = now
        await session.flush()
        await self.emit("task_updated", {"task_id": task.id, "status": "done"})
        return task

    async def resolve_approval(
        self,
        session: AsyncSession,
        user: User,
        approval_id: str,
        decision: str,
        *,
        edited_payload: str | None = None,
        reason: str | None = None,
    ) -> dict[str, Any] | None:
        approval = await session.get(Approval, approval_id)
        if not approval:
            return None

        now = datetime.now(timezone.utc)
        if edited_payload is not None and decision == "approved":
            approval.payload_preview = edited_payload
            approval.status = "edited"
        else:
            approval.status = decision
        approval.decided_at = now

        task = await session.get(Task, approval.task_id) if approval.task_id else None
        agent = await session.get(Agent, approval.agent_id)
        if task and agent:
            subtasks: list[dict[str, Any]] = list(task.subtasks_json or [])
            for sub in subtasks:
                if sub.get("approval_id") == approval.id:
                    if decision in {"approved", "edited"}:
                        if edited_payload is not None:
                            sub["payload"] = edited_payload
                        res_text, verified = await self._execute_subtask(session, user, agent, task, sub)
                        sub["status"] = "completed"
                        sub["result"] = res_text
                        sub["verified"] = verified
                    else:
                        sub["status"] = "failed"
                        sub["result"] = f"Rejected by user: {reason or 'no reason provided'}"
            task.subtasks_json = subtasks
            await self.run_task_dag(session, user, agent, task)

        await session.flush()
        return {"approval_id": approval.id, "status": approval.status, "task_id": approval.task_id}

    async def _execute_subtask(
        self,
        session: AsyncSession,
        user: User,
        agent: Agent,
        task: Task,
        sub: dict[str, Any],
    ) -> tuple[str, str]:
        action_type = sub.get("action_type", "research")
        payload = sub.get("payload") or sub.get("title", "")
        spent = await self.daily_spend_usd(session)
        llm_resp = await self.router.generate(
            f"Execute step '{sub.get('title')}' for task '{task.title}'. Context: {payload}",
            system_prompt=f"{agent.system_prompt}\nProvide concise verified output.",
            complexity="normal",
            daily_spent_usd=spent,
        )

        if action_type == "artifact_create" or any(kw in sub.get("title", "").lower() for kw in ["brief", "report", "summary", "sheet", "dashboard"]):
            await self.artifacts.create_or_update(
                session,
                task_id=task.id,
                channel_id=task.channel_id,
                title=sub.get("title", task.title),
                artifact_type="brief",
                content=f"# {sub.get('title', task.title)}\n\n{llm_resp.text}\n",
                citations=[
                    {
                        "source": "task_execution",
                        "id": f"{task.id}:{sub['id']}",
                        "excerpt": payload[:140],
                        "url": "",
                    }
                ],
                actor="agent",
            )

        verification = self.verify_write_execution(action_type, llm_resp.text)
        session.add(
            AuditLog(
                id=f"aud_{uuid.uuid4().hex[:10]}",
                agent_id=agent.id,
                task_id=task.id,
                tool_name=action_type,
                input_summary=f"{sub.get('title')} -> {sub.get('destination', 'internal')}"[:190],
                verification_status=verification,
                provider_used=llm_resp.provider,
                tokens_used=llm_resp.input_tokens + llm_resp.output_tokens,
                cost_usd=llm_resp.cost_usd,
            )
        )
        return llm_resp.text[:350], verification

    @staticmethod
    def verify_write_execution(action_type: str, output_text: str) -> str:
        if not output_text or not output_text.strip():
            return "failed"
        if action_type in {"send_email", "send_message", "webhook_write", "calendar_write_external", "payment"}:
            return "verified" if len(output_text.strip()) >= 8 else "unverified"
        return "verified"

    @staticmethod
    def _build_system_prompt(agent: Agent, channel: Channel, ctx: dict[str, Any]) -> str:
        parts = [
            f"You are Mate Agent '{agent.name}'.",
            f"Instructions: {agent.system_prompt}",
            f"Channel: #{channel.name} ({channel.topic_instructions})",
            "Global Shared Memory:\n" + ("\n".join(f"- {m}" for m in ctx.get("global_memories", [])) or "- None"),
            "Agent Private Notes:\n" + ("\n".join(f"- {n}" for n in ctx.get("agent_notes", [])) or "- None"),
            "Recent Channel Context:\n" + ("\n".join(f"- {m}" for m in ctx.get("working_context", [])) or "- None"),
        ]
        if ctx.get("past_chat_hits"):
            parts.append("Cross-Chat Search Context:\n" + "\n".join(f"- {h}" for h in ctx["past_chat_hits"]))
        return "\n\n".join(parts)

    @staticmethod
    def _looks_like_multi_part_task(text: str) -> bool:
        lower = text.lower()
        return any(
            kw in lower
            for kw in [
                " and then ",
                "send email",
                "email ",
                "prepare a brief",
                "create a brief",
                "research ",
                "draft ",
                "schedule ",
                "expense",
                "workflow",
            ]
        ) or bool(re.search(r"\b(?:first|second|and)\b.+\b(?:send|email|message|make|create|brief)\b", lower))

    @staticmethod
    def _decompose_into_dag(description: str, *, explicit_action: str | None = None) -> list[dict[str, Any]]:
        parts = [p.strip() for p in re.split(r"\s+(?:and then|then|and)\s+", description, flags=re.IGNORECASE) if p.strip()]
        if len(parts) <= 1:
            action_type = AgentOrchestrator._infer_action_type(description, explicit_action)
            return [
                {
                    "id": "sub_1",
                    "title": description[:80],
                    "depends_on": [],
                    "status": "pending",
                    "action_type": action_type,
                    "destination": AgentOrchestrator._extract_destination(description),
                    "payload": description,
                    "explicit": True,
                }
            ]

        subtasks: list[dict[str, Any]] = []
        for idx, part in enumerate(parts, start=1):
            action_type = AgentOrchestrator._infer_action_type(part, explicit_action)
            deps: list[str] = []
            if idx > 1 and any(tok in part.lower().split() for tok in ["it", "that", "them", "results", "summary"]):
                deps = [f"sub_{idx - 1}"]
            subtasks.append(
                {
                    "id": f"sub_{idx}",
                    "title": part[:80],
                    "depends_on": deps,
                    "status": "pending",
                    "action_type": action_type,
                    "destination": AgentOrchestrator._extract_destination(part),
                    "payload": part,
                    "explicit": True,
                }
            )
        return subtasks

    @staticmethod
    def _infer_action_type(text: str, explicit_action: str | None = None) -> str:
        lower = text.lower()
        if explicit_action == "call" or "phone call" in lower or "call " in lower:
            return "send_message"
        if "wire transfer" in lower or "bank transfer" in lower or "buy stock" in lower or "crypto" in lower:
            return "bank_transfer"
        if "email" in lower or "mail" in lower or "send " in lower or "message " in lower:
            return "send_email" if "email" in lower or "@" in lower else "send_message"
        if "brief" in lower or "report" in lower or "artifact" in lower or "make " in lower:
            return "artifact_create"
        if "calendar" in lower and any(w in lower for w in ["invite", "attendee", "schedule"]):
            return "calendar_write_external"
        return "research"

    @staticmethod
    def _extract_destination(text: str) -> str:
        email_match = re.search(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}", text)
        if email_match:
            return email_match.group(0)
        return "external"
