from __future__ import annotations

import json
import uuid
from datetime import datetime, timedelta, timezone
from typing import Any

from sqlalchemy import desc, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.llm.router import BudgetExceededError, ModelRouter, get_model_router
from app.models import Agent, Approval, AuditLog, Channel, Message, Schedule, Task, User


class ProactiveSchedulerService:
    """Unified trigger engine: self-wake, polling cadence, Morning Brief, quiet hours, and follow-ups."""

    def __init__(self, router: ModelRouter | None = None) -> None:
        self.router = router or get_model_router()

    @staticmethod
    def is_in_quiet_hours(user: User, now: datetime | None = None) -> bool:
        raw_cfg = user.quiet_hours_json
        if isinstance(raw_cfg, dict):
            cfg = raw_cfg
        else:
            try:
                cfg = json.loads(raw_cfg or "{}")
            except Exception:
                return False
        if not cfg.get("enabled"):
            return False
        start_s = str(cfg.get("start") or "22:00")
        end_s = str(cfg.get("end") or "07:00")
        try:
            sh, sm = [int(x) for x in start_s.split(":", 1)]
            eh, em = [int(x) for x in end_s.split(":", 1)]
        except ValueError:
            return False
        cur = now or datetime.now(timezone.utc)
        cur_min = cur.hour * 60 + cur.minute
        start_min = sh * 60 + sm
        end_min = eh * 60 + em
        if start_min <= end_min:
            return start_min <= cur_min < end_min
        return cur_min >= start_min or cur_min < end_min

    async def schedule_self_wake(
        self,
        session: AsyncSession,
        *,
        agent_id: str,
        channel_id: str,
        delay_minutes: int,
        reason: str,
        task_id: str | None = None,
    ) -> Schedule:
        now = datetime.now(timezone.utc)
        next_wake = now + timedelta(minutes=max(1, delay_minutes))
        sch = Schedule(
            id=f"sch_{uuid.uuid4().hex[:8]}",
            agent_id=agent_id,
            channel_id=channel_id,
            trigger_type="self_wake",
            expression_or_interval=f"{delay_minutes}m",
            prompt=f"Self-wake ({task_id or 'general'}): {reason}",
            enabled=True,
            next_run_at=next_wake,
        )
        session.add(sch)
        if task_id:
            task = await session.get(Task, task_id)
            if task:
                task.next_wake_at = next_wake
                task.wake_count = (task.wake_count or 0) + 1
        await session.flush()
        return sch

    async def generate_morning_brief(
        self,
        session: AsyncSession,
        user: User,
        agent: Agent,
        channel: Channel,
        *,
        manual: bool = False,
        connector_items: list[dict[str, Any]] | None = None,
        now: datetime | None = None,
    ) -> dict[str, Any]:
        if not manual and self.is_in_quiet_hours(user, now=now):
            return {"status": "suppressed_quiet_hours", "summary": "Morning brief deferred until end of quiet hours."}

        tasks = (
            await session.execute(select(Task).where(Task.agent_id == agent.id).order_by(desc(Task.updated_at)).limit(12))
        ).scalars().all()
        approvals = (
            await session.execute(select(Approval).where(Approval.agent_id == agent.id, Approval.status == "pending"))
        ).scalars().all()
        open_tasks = [t for t in tasks if t.status in {"active", "waiting_on_user", "suggested_done"}]

        items = connector_items or []
        bullet_lines = [
            f"- Open/Waiting Tasks: **{len(open_tasks)}**",
            f"- Pending Approvals Waiting on You: **{len(approvals)}**",
            f"- Priority External Items: **{len(items)}**",
        ]
        for item in items[:5]:
            bullet_lines.append(f"  - [{item.get('source', 'mail')}] {item.get('subject') or item.get('title', 'Update')}")
        for app in approvals[:3]:
            bullet_lines.append(f"  - Approval `{app.id}`: {app.action_type} -> {app.destination}")

        summary = "**Morning Brief**\n" + "\n".join(bullet_lines)
        msg = Message(
            id=f"msg_{uuid.uuid4().hex[:10]}",
            channel_id=channel.id,
            role="assistant",
            content=summary,
            metadata_json={"kind": "morning_brief", "open_tasks": len(open_tasks), "pending_approvals": len(approvals)},
        )
        session.add(msg)
        await session.flush()
        return {
            "status": "sent",
            "message_id": msg.id,
            "summary": summary,
            "open_tasks": len(open_tasks),
            "pending_approvals": len(approvals),
        }

    async def run_poll_cycle(
        self,
        session: AsyncSession,
        user: User,
        agent: Agent,
        channel: Channel,
        *,
        daily_spent_usd: float = 0.0,
        deltas: list[dict[str, Any]] | None = None,
        now: datetime | None = None,
    ) -> dict[str, Any]:
        if agent.status == "paused":
            return {"status": "skipped_agent_paused"}
        if user.poll_cadence_minutes <= 0:
            return {"status": "skipped_cadence_off"}
        if self.is_in_quiet_hours(user, now=now):
            return {"status": "skipped_quiet_hours"}
        if daily_spent_usd >= user.token_budget_daily:
            return {"status": "paused_budget_cap", "reason": f"Daily budget ${user.token_budget_daily:.2f} reached."}

        items = deltas or []
        if not items:
            return {"status": "no_changes", "actionable_count": 0}

        try:
            triage = await self.router.generate(
                f"Triage these {len(items)} account delta items and identify actionable ones:\n{json.dumps(items)}",
                system_prompt="Be brief and practical.",
                complexity="simple",
                daily_spent_usd=daily_spent_usd,
            )
            session.add(
                AuditLog(
                    id=f"aud_{uuid.uuid4().hex[:10]}",
                    agent_id=agent.id,
                    task_id=None,
                    tool_name="poll_triage",
                    input_summary=f"Polled {len(items)} delta(s)",
                    verification_status="verified",
                    provider_used=triage.provider,
                    tokens_used=triage.input_tokens + triage.output_tokens,
                    cost_usd=triage.cost_usd,
                )
            )
            await session.flush()
            return {"status": "triaged", "actionable_count": len(items), "summary": triage.text, "provider": triage.provider}
        except BudgetExceededError as exc:
            return {"status": "paused_budget_cap", "reason": str(exc)}
