from __future__ import annotations

import json
import uuid
from contextlib import asynccontextmanager
from datetime import datetime, timezone
from typing import Any

from apscheduler.schedulers.asyncio import AsyncIOScheduler
from fastapi import Depends, FastAPI, Header, HTTPException, Query, WebSocket, WebSocketDisconnect
from fastapi.middleware.cors import CORSMiddleware
from pydantic import BaseModel, Field
from sqlalchemy import desc, func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.config import get_settings
from app.database import ensure_seed_data, get_db, get_session_factory, init_db
from app.llm.router import get_model_router
from app.models import (
    Agent,
    Approval,
    Artifact,
    AuditLog,
    Channel,
    ChannelGroup,
    Memory,
    Message,
    PermissionRule,
    Schedule,
    Task,
    User,
    VaultSecret,
)
from app.services.artifacts import ArtifactService
from app.services.connectors import ConnectorHubService
from app.services.memory import MemoryService
from app.services.orchestrator import AgentOrchestrator
from app.services.policy import VALID_POLICIES, PolicyEngine
from app.services.proactive import ProactiveSchedulerService
from app.services.sandbox import SandboxManager
from app.services.slash_commands import SlashCommandHandler, autocomplete_commands
from app.services.vault import VaultService


class ConnectionHub:
    def __init__(self) -> None:
        self.clients: set[WebSocket] = set()
        self.bridge_devices: dict[str, WebSocket] = {}

    async def broadcast(self, event: dict[str, Any]) -> None:
        dead: list[WebSocket] = []
        payload = json.dumps(event, default=str)
        for ws in list(self.clients):
            try:
                await ws.send_text(payload)
            except Exception:
                dead.append(ws)
        for ws in dead:
            self.clients.discard(ws)

    def bridge_status(self) -> dict[str, Any]:
        return {"connected": len(self.bridge_devices) > 0, "devices": list(self.bridge_devices.keys())}


ws_hub = ConnectionHub()
vault_service = VaultService()
memory_service = MemoryService()
policy_engine = PolicyEngine()
artifact_service = ArtifactService()
proactive_service = ProactiveSchedulerService()
connector_service = ConnectorHubService()
sandbox_manager = SandboxManager()
slash_handler = SlashCommandHandler(memory_service=memory_service)
orchestrator = AgentOrchestrator(
    memory=memory_service,
    policy=policy_engine,
    artifacts=artifact_service,
    vault=vault_service,
    event_emitter=ws_hub.broadcast,
)
scheduler = AsyncIOScheduler(timezone="UTC")


async def _background_tick() -> None:
    try:
        factory = get_session_factory()
        async with factory() as session:
            user = await session.get(User, "usr_owner")
            agent = await session.get(Agent, "agt_primary")
            channel = await session.get(Channel, "chn_everything")
            if user and agent and channel and agent.status == "active":
                spent = await orchestrator.daily_spend_usd(session)
                await proactive_service.run_poll_cycle(
                    session,
                    user,
                    agent,
                    channel,
                    daily_spent_usd=spent,
                    deltas=connector_service.get_recent_deltas(),
                )
                await session.commit()
    except Exception:
        pass


@asynccontextmanager
async def lifespan(_: FastAPI):
    try:
        await init_db()
    except Exception as exc:
        print(
            f"[MATE STARTUP ERROR] Database initialization failed: {type(exc).__name__}: {exc}. "
            "If using Supabase on Render Free Tier, ensure your project is unpaused and use the IPv4 Session/Transaction Pooler URI "
            "(*.pooler.supabase.com) instead of the IPv6-only db.<ref>.supabase.co host.",
            flush=True,
        )
        raise

    if not scheduler.running:
        scheduler.add_job(_background_tick, "interval", minutes=15, id="proactive_poll", replace_existing=True)
        scheduler.start()
    yield
    if scheduler.running:
        scheduler.shutdown(wait=False)


settings = get_settings()
app = FastAPI(title="Mate Agent API", version="2.0.1", lifespan=lifespan)

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=False,
    allow_methods=["*"],
    allow_headers=["*"],
)


async def _require_owner(
    session: AsyncSession = Depends(get_db),
) -> User:
    user = await session.get(User, "usr_owner")
    if not user:
        await ensure_seed_data()
        user = await session.get(User, "usr_owner")
    assert user is not None
    return user


# --- Request Schemas ---
class CreateAgentReq(BaseModel):
    name: str
    system_prompt: str = "You are a helpful scoped agent."
    inbound_email_handle: str = ""
    is_shared: bool = False


class UpdateAgentReq(BaseModel):
    name: str | None = None
    system_prompt: str | None = None
    status: str | None = None
    is_shared: bool | None = None


class CreateGroupReq(BaseModel):
    name: str


class CreateChannelReq(BaseModel):
    agent_id: str = "agt_primary"
    group_id: str | None = None
    name: str
    topic_instructions: str = ""


class SendMessageReq(BaseModel):
    channel_id: str = "chn_general"
    agent_id: str = "agt_primary"
    content: str
    parent_msg_id: str | None = None
    attachments: list[dict[str, Any]] = Field(default_factory=list)


class ReactMessageReq(BaseModel):
    emoji: str


class CreateTaskReq(BaseModel):
    agent_id: str = "agt_primary"
    channel_id: str = "chn_general"
    description: str


class SteerTaskReq(BaseModel):
    instruction: str


class ApprovalDecisionReq(BaseModel):
    decision: str  # approved | edited | rejected
    edited_payload: str | None = None
    reason: str | None = None


class UpdateRuleReq(BaseModel):
    connector_or_action: str
    policy: str
    condition_text: str = ""
    agent_id: str | None = None


class AddVaultSecretReq(BaseModel):
    label: str
    domain_or_connector: str
    payload: dict[str, Any]
    require_confirm_new_domain: bool = True


class CreateArtifactReq(BaseModel):
    task_id: str | None = None
    channel_id: str | None = "chn_general"
    title: str
    type: str = "brief"
    content: str
    citations: list[dict[str, Any]] = Field(default_factory=list)


class EditArtifactReq(BaseModel):
    title: str | None = None
    content: str


class CreateMemoryReq(BaseModel):
    content: str
    scope: str = "global_fact"
    agent_id: str | None = None
    source_ref: str = "manual"


class CreateScheduleReq(BaseModel):
    agent_id: str = "agt_primary"
    channel_id: str = "chn_general"
    trigger_type: str = "cron"
    expression_or_interval: str
    prompt: str


class UpdateSettingsReq(BaseModel):
    search_chats_enabled: bool | None = None
    token_budget_daily: float | None = None
    poll_cadence_minutes: int | None = None
    quiet_hours: dict[str, Any] | None = None


class InboundMailReq(BaseModel):
    sender_email: str
    recipient_handle: str
    subject: str
    body_text: str
    spf_pass: bool = False
    dkim_pass: bool = False
    approved_team_senders: list[str] = Field(default_factory=list)


class SandboxStartReq(BaseModel):
    agent_id: str = "agt_primary"
    url: str
    goal: str


class SandboxDoneReq(BaseModel):
    save_vault_label: str | None = None
    secret_payload: dict[str, Any] | None = None
    domain: str | None = None


class SandboxFillSecretReq(BaseModel):
    agent_id: str = "agt_primary"
    session_id: str
    selector: str
    secret_handle: str
    current_domain: str


class RegisterFcmReq(BaseModel):
    token: str
    device_name: str = "Android"


# --- Health & Diagnostics ---
@app.api_route("/", methods=["GET", "HEAD"])
async def root_status() -> dict[str, Any]:
    return {"service": "Mate Agent API", "status": "ok", "health": "/healthz"}


@app.api_route("/healthz", methods=["GET", "HEAD"])
async def healthz() -> dict[str, Any]:
    """UptimeRobot health endpoint verifying API + active LLM router + Redis mode."""
    cfg = get_settings()
    router = get_model_router()
    return {
        "status": "ok",
        "version": "2.0.1",
        "timestamp": datetime.now(timezone.utc).isoformat(),
        "llm": router.status_snapshot(),
        "redis_mode": "upstash_rest_fallback" if cfg.redis_url.startswith("https://") else ("tcp" if cfg.redis_url else "in_process"),
        "sandbox_mode": cfg.sandbox_mode,
        "fcm": connector_service.fcm_status(),
    }


@app.get("/api/commands/autocomplete")
async def get_command_autocomplete(q: str = Query(default="")) -> dict[str, Any]:
    return {"items": autocomplete_commands(q)}


# --- Workspace: Agents, Groups, Channels, Everything Feed ---
@app.get("/api/workspace")
async def get_workspace(
    user: User = Depends(_require_owner),
    session: AsyncSession = Depends(get_db),
) -> dict[str, Any]:
    agents = (await session.execute(select(Agent).order_by(Agent.created_at))).scalars().all()
    groups = (await session.execute(select(ChannelGroup).where(ChannelGroup.user_id == user.id).order_by(ChannelGroup.sort_order))).scalars().all()
    channels = (await session.execute(select(Channel).order_by(Channel.created_at))).scalars().all()
    spent = await orchestrator.daily_spend_usd(session)
    return {
        "user": {
            "id": user.id,
            "email": user.email,
            "timezone": user.timezone,
            "token_budget_daily": user.token_budget_daily,
            "daily_spent_usd": round(spent, 5),
            "search_chats_enabled": user.search_chats_enabled,
            "quiet_hours": user.quiet_hours_json or {},
            "poll_cadence_minutes": user.poll_cadence_minutes,
        },
        "agents": [
            {
                "id": a.id,
                "name": a.name,
                "system_prompt": a.system_prompt,
                "inbound_email_handle": a.inbound_email_handle,
                "status": a.status,
                "is_shared": a.is_shared,
                "sandbox_container_id": a.sandbox_container_id,
            }
            for a in agents
        ],
        "groups": [{"id": g.id, "name": g.name, "sort_order": g.sort_order, "is_collapsed": g.is_collapsed} for g in groups],
        "channels": [
            {
                "id": c.id,
                "agent_id": c.agent_id,
                "group_id": c.group_id,
                "name": c.name,
                "topic_instructions": c.topic_instructions,
                "is_everything_feed": c.is_everything_feed,
            }
            for c in channels
        ],
        "llm": get_model_router().status_snapshot(),
        "bridge": ws_hub.bridge_status(),
    }


@app.post("/api/agents")
async def create_agent(req: CreateAgentReq, user: User = Depends(_require_owner), session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    aid = f"agt_{uuid.uuid4().hex[:8]}"
    handle = req.inbound_email_handle.strip() or f"{req.name.lower().replace(' ', '-')}-{aid[-4:]}"
    agent = Agent(
        id=aid,
        owner_id=user.id,
        name=req.name,
        system_prompt=req.system_prompt,
        inbound_email_handle=handle,
        status="active",
        is_shared=req.is_shared,
        sandbox_container_id=f"sbx_{aid}",
    )
    session.add(agent)
    ev = Channel(id=f"chn_{uuid.uuid4().hex[:8]}", agent_id=aid, name="Everything", topic_instructions="Unified feed", is_everything_feed=True)
    gen = Channel(id=f"chn_{uuid.uuid4().hex[:8]}", agent_id=aid, name="general", topic_instructions=req.system_prompt)
    session.add_all([ev, gen])
    await session.commit()
    return {"id": agent.id, "name": agent.name, "channel_id": gen.id}


@app.patch("/api/agents/{agent_id}")
async def update_agent(agent_id: str, req: UpdateAgentReq, session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    agent = await session.get(Agent, agent_id)
    if not agent:
        raise HTTPException(status_code=404, detail="Agent not found")
    if req.name is not None:
        agent.name = req.name
    if req.system_prompt is not None:
        agent.system_prompt = req.system_prompt
    if req.status is not None:
        agent.status = req.status
    if req.is_shared is not None:
        agent.is_shared = req.is_shared
    await session.commit()
    return {"id": agent.id, "name": agent.name, "status": agent.status}


@app.post("/api/agents/{agent_id}/reboot")
async def reboot_agent_sandbox(agent_id: str, session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    agent = await session.get(Agent, agent_id)
    if not agent:
        raise HTTPException(status_code=404, detail="Agent not found")
    res = sandbox_manager.reboot(agent_id)
    agent.sandbox_container_id = res["sandbox_id"]
    agent.status = "active"
    await session.commit()
    return res


@app.delete("/api/agents/{agent_id}")
async def delete_agent(agent_id: str, user: User = Depends(_require_owner), session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    if agent_id == "agt_primary":
        raise HTTPException(status_code=400, detail="Primary agent cannot be deleted.")
    agent = await session.get(Agent, agent_id)
    if not agent:
        raise HTTPException(status_code=404, detail="Agent not found")
    purged = await memory_service.reset_memory(session, user.id, "agent", agent_id=agent_id)
    await session.delete(agent)
    await session.commit()
    return {"deleted": agent_id, "purged_private_notes": purged}


@app.post("/api/groups")
async def create_group(req: CreateGroupReq, user: User = Depends(_require_owner), session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    grp = ChannelGroup(id=f"grp_{uuid.uuid4().hex[:8]}", user_id=user.id, name=req.name, sort_order=10)
    session.add(grp)
    await session.commit()
    return {"id": grp.id, "name": grp.name}


@app.post("/api/channels")
async def create_channel(req: CreateChannelReq, session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    chan = Channel(
        id=f"chn_{uuid.uuid4().hex[:8]}",
        agent_id=req.agent_id,
        group_id=req.group_id,
        name=req.name.lstrip("#").lower(),
        topic_instructions=req.topic_instructions or "Topic channel sharing global memory.",
    )
    session.add(chan)
    await session.commit()
    return {"id": chan.id, "name": chan.name, "agent_id": chan.agent_id, "group_id": chan.group_id}


# --- Messages & Everything Feed ---
@app.get("/api/channels/{channel_id}/messages")
async def list_messages(channel_id: str, session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    chan = await session.get(Channel, channel_id)
    if not chan:
        raise HTTPException(status_code=404, detail="Channel not found")
    if chan.is_everything_feed:
        # Aggregate cross-channel feed for this agent
        sub_channels = (await session.execute(select(Channel.id).where(Channel.agent_id == chan.agent_id))).scalars().all()
        msgs = (
            await session.execute(select(Message).where(Message.channel_id.in_(sub_channels)).order_by(Message.created_at).limit(100))
        ).scalars().all()
    else:
        msgs = (
            await session.execute(select(Message).where(Message.channel_id == channel_id).order_by(Message.created_at).limit(100))
        ).scalars().all()
    return {
        "messages": [
            {
                "id": m.id,
                "channel_id": m.channel_id,
                "parent_msg_id": m.parent_msg_id,
                "role": m.role,
                "content": m.content,
                "reactions": m.reactions_json or {},
                "metadata": m.metadata_json or {},
                "created_at": m.created_at.isoformat(),
            }
            for m in msgs
        ]
    }


@app.post("/api/messages")
async def send_message(req: SendMessageReq, user: User = Depends(_require_owner), session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    agent = await session.get(Agent, req.agent_id)
    channel = await session.get(Channel, req.channel_id)
    if not agent or not channel:
        raise HTTPException(status_code=404, detail="Agent or channel not found")

    hooks = {
        "reboot_sandbox": lambda aid: _reboot_hook(session, aid),
        "sandbox_command": lambda cmd, args: _sandbox_slash_hook(session, user, agent, cmd, args),
        "connector_command": lambda action, app_name: _connector_slash_hook(action, app_name),
        "run_morning_brief": lambda aid: proactive_service.generate_morning_brief(
            session, user, agent, channel, manual=True, connector_items=connector_service.get_recent_deltas()
        ),
        "bridge_status": ws_hub.bridge_status,
    }
    result = await orchestrator.handle_message(
        session, user, agent, channel, req.content, slash_handler=slash_handler, runtime_hooks=hooks
    )
    await session.commit()
    reply = result["message"]
    return {
        "reply": {
            "id": reply.id,
            "channel_id": reply.channel_id,
            "role": reply.role,
            "content": reply.content,
            "metadata": reply.metadata_json or {},
            "created_at": reply.created_at.isoformat(),
        },
        "task_id": result["task"].id if "task" in result and result["task"] else None,
        "approval_ids": [a.id for a in result.get("approvals", [])],
    }


@app.post("/api/messages/{message_id}/react")
async def react_message(message_id: str, req: ReactMessageReq, session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    msg = await session.get(Message, message_id)
    if not msg:
        raise HTTPException(status_code=404, detail="Message not found")
    reactions = dict(msg.reactions_json or {})
    reactions[req.emoji] = int(reactions.get(req.emoji, 0)) + 1
    msg.reactions_json = reactions
    await session.commit()
    return {"id": msg.id, "reactions": reactions}


async def _reboot_hook(session: AsyncSession, aid: str) -> dict[str, Any]:
    res = sandbox_manager.reboot(aid)
    ag = await session.get(Agent, aid)
    if ag:
        ag.sandbox_container_id = res["sandbox_id"]
        ag.status = "active"
    return res


async def _sandbox_slash_hook(session: AsyncSession, user: User, agent: Agent, cmd: str, args: list[str]) -> dict[str, Any]:
    if cmd == "/browse":
        url = args[0] if args else "https://example.com"
        goal = " ".join(args[1:]) if len(args) > 1 else "Inspect page"
        brw = sandbox_manager.start_browse(agent.id, url, goal)
        return {
            "message": f"Browser session `{brw.session_id}` started (`{brw.status}`). {brw.takeover_reason}",
            "session_id": brw.session_id,
            "status": brw.status,
            "novnc_url": brw.novnc_url,
            "ui_hint": "open_takeover" if brw.status == "waiting_human_takeover" else None,
        }
    if cmd == "/takeover":
        sid = args[0] if args else (sandbox_manager.list_sessions(agent.id)[-1]["session_id"] if sandbox_manager.list_sessions(agent.id) else "")
        brw = sandbox_manager.take_over(sid)
        if not brw:
            return {"message": "No active browser session to take over."}
        return {"message": f"Live Browser Take Over active for `{brw.session_id}`.", "session_id": brw.session_id, "novnc_url": brw.novnc_url, "ui_hint": "open_takeover"}
    if cmd == "/done":
        sid = args[0] if args else (sandbox_manager.list_sessions(agent.id)[-1]["session_id"] if sandbox_manager.list_sessions(agent.id) else "")
        brw = await sandbox_manager.release_done(session, vault_service, user.id, sid)
        if not brw:
            return {"message": "No browser session found."}
        return {"message": f"Control returned to **{agent.name}** (`{brw.session_id}` resumed).", "session_id": brw.session_id, "status": brw.status}
    return {"message": "Unknown sandbox command."}


async def _connector_slash_hook(action: str, app_name: str) -> dict[str, Any]:
    if action == "connect":
        res = connector_service.connect(app_name)
        return {"message": f"Connected **{res['name']}** (read tools active; write tools policy-gated).", "connector": res}
    res = connector_service.disconnect(app_name)
    return {"message": f"Disconnected **{app_name}** across all channels.", "connector": res}


# --- Tasks (Human-Only Completion Lock) & Approvals ---
@app.get("/api/tasks")
async def list_tasks(status: str | None = Query(default=None), session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    stmt = select(Task).order_by(desc(Task.updated_at))
    if status:
        stmt = stmt.where(Task.status == status)
    tasks = (await session.execute(stmt)).scalars().all()
    return {
        "tasks": [
            {
                "id": t.id,
                "agent_id": t.agent_id,
                "channel_id": t.channel_id,
                "title": t.title,
                "description": t.description,
                "status": t.status,
                "subtasks": t.subtasks_json or [],
                "completion_summary": t.completion_summary,
                "next_wake_at": t.next_wake_at.isoformat() if t.next_wake_at else None,
                "completed_by_user_at": t.completed_by_user_at.isoformat() if t.completed_by_user_at else None,
                "updated_at": t.updated_at.isoformat(),
            }
            for t in tasks
        ]
    }


@app.post("/api/tasks")
async def create_task(req: CreateTaskReq, user: User = Depends(_require_owner), session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    agent = await session.get(Agent, req.agent_id)
    channel = await session.get(Channel, req.channel_id)
    if not agent or not channel:
        raise HTTPException(status_code=404, detail="Agent or channel not found")
    task = await orchestrator.create_and_execute_task(session, user, agent, channel, req.description)
    await session.commit()
    return {"id": task.id, "title": task.title, "status": task.status, "subtasks": task.subtasks_json or []}


@app.post("/api/tasks/{task_id}/steer")
async def steer_task(task_id: str, req: SteerTaskReq, session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    task = await session.get(Task, task_id)
    if not task:
        raise HTTPException(status_code=404, detail="Task not found")
    task.description = f"{task.description}\n[Steer]: {req.instruction}".strip()
    task.updated_at = datetime.now(timezone.utc)
    await session.commit()
    return {"id": task.id, "description": task.description}


@app.post("/api/tasks/{task_id}/complete")
async def human_complete_task(task_id: str, session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    """Human-only Done transition."""
    task = await orchestrator.complete_task_by_human(session, task_id)
    if not task:
        raise HTTPException(status_code=404, detail="Task not found")
    await session.commit()
    return {"id": task.id, "status": task.status, "completed_by_user_at": task.completed_by_user_at.isoformat()}


@app.get("/api/approvals")
async def list_approvals(status: str = Query(default="pending"), session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    stmt = select(Approval).order_by(desc(Approval.created_at))
    if status != "all":
        stmt = stmt.where(Approval.status == status)
    items = (await session.execute(stmt)).scalars().all()
    return {
        "approvals": [
            {
                "id": a.id,
                "task_id": a.task_id,
                "agent_id": a.agent_id,
                "action_type": a.action_type,
                "destination": a.destination,
                "recipients": a.recipients_json or [],
                "payload_preview": a.payload_preview,
                "status": a.status,
                "created_at": a.created_at.isoformat(),
                "decided_at": a.decided_at.isoformat() if a.decided_at else None,
            }
            for a in items
        ]
    }


@app.post("/api/approvals/{approval_id}/decide")
async def decide_approval(
    approval_id: str,
    req: ApprovalDecisionReq,
    user: User = Depends(_require_owner),
    session: AsyncSession = Depends(get_db),
) -> dict[str, Any]:
    if req.decision not in {"approved", "rejected"}:
        raise HTTPException(status_code=400, detail="Decision must be approved or rejected")
    res = await orchestrator.resolve_approval(
        session, user, approval_id, req.decision, edited_payload=req.edited_payload, reason=req.reason
    )
    if not res:
        raise HTTPException(status_code=404, detail="Approval not found")
    await session.commit()
    return res


# --- Make Tab Artifacts ---
@app.get("/api/artifacts")
async def list_artifacts(channel_id: str | None = None, session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    arts = await artifact_service.list_artifacts(session, channel_id=channel_id)
    return {
        "artifacts": [
            {
                "id": a.id,
                "task_id": a.task_id,
                "channel_id": a.channel_id,
                "title": a.title,
                "type": a.type,
                "content": a.content_md_or_json,
                "citations": a.citations_json or [],
                "version": a.version,
                "last_edited_by": a.last_edited_by,
                "updated_at": a.updated_at.isoformat(),
            }
            for a in arts
        ]
    }


@app.post("/api/artifacts")
async def create_artifact(req: CreateArtifactReq, session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    art = await artifact_service.create_or_update(
        session,
        task_id=req.task_id,
        channel_id=req.channel_id,
        title=req.title,
        artifact_type=req.type,
        content=req.content,
        citations=req.citations,
        actor="agent",
    )
    await session.commit()
    return {"id": art.id, "title": art.title, "version": art.version}


@app.patch("/api/artifacts/{artifact_id}")
async def user_edit_artifact(artifact_id: str, req: EditArtifactReq, session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    art = await artifact_service.user_edit(session, artifact_id, content=req.content, title=req.title)
    if not art:
        raise HTTPException(status_code=404, detail="Artifact not found")
    await session.commit()
    return {"id": art.id, "version": art.version, "last_edited_by": art.last_edited_by}


# --- 3-Tier Memory, Rules, Vault, Connectors, Schedules, Audit & Budget ---
@app.get("/api/memories")
async def list_memories(user: User = Depends(_require_owner), session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    rows = (await session.execute(select(Memory).where(Memory.user_id == user.id).order_by(desc(Memory.updated_at)))).scalars().all()
    return {
        "memories": [
            {
                "id": m.id,
                "agent_id": m.agent_id,
                "scope": m.scope,
                "content": m.content,
                "source_ref": m.source_ref,
                "updated_at": m.updated_at.isoformat(),
            }
            for m in rows
        ]
    }


@app.post("/api/memories")
async def create_memory(req: CreateMemoryReq, user: User = Depends(_require_owner), session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    mem = await memory_service.remember_fact(
        session, user.id, req.content, source_ref=req.source_ref, agent_id=req.agent_id, scope=req.scope
    )
    await session.commit()
    return {"id": mem.id, "scope": mem.scope, "content": mem.content}


@app.delete("/api/memories/{memory_id}")
async def delete_memory(memory_id: str, user: User = Depends(_require_owner), session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    removed = await memory_service.forget(session, user.id, memory_id)
    await session.commit()
    return {"removed": removed}


@app.get("/api/rules")
async def list_rules(user: User = Depends(_require_owner), session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    rules = (await session.execute(select(PermissionRule).where(PermissionRule.user_id == user.id))).scalars().all()
    return {
        "rules": [
            {"id": r.id, "connector_or_action": r.connector_or_action, "policy": r.policy, "condition_text": r.condition_text}
            for r in rules
        ]
    }


@app.post("/api/rules")
async def upsert_rule(req: UpdateRuleReq, user: User = Depends(_require_owner), session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    if req.policy not in VALID_POLICIES:
        raise HTTPException(status_code=400, detail=f"Invalid policy. Allowed: {sorted(VALID_POLICIES)}")
    existing = (
        await session.execute(
            select(PermissionRule).where(PermissionRule.user_id == user.id, PermissionRule.connector_or_action == req.connector_or_action)
        )
    ).scalar_one_or_none()
    if existing:
        existing.policy = req.policy
        existing.condition_text = req.condition_text
        rule = existing
    else:
        rule = PermissionRule(
            id=f"rul_{uuid.uuid4().hex[:8]}",
            user_id=user.id,
            agent_id=req.agent_id,
            connector_or_action=req.connector_or_action,
            policy=req.policy,
            condition_text=req.condition_text,
        )
        session.add(rule)
    await session.commit()
    return {"id": rule.id, "connector_or_action": rule.connector_or_action, "policy": rule.policy}


@app.get("/api/vault")
async def list_vault(user: User = Depends(_require_owner), session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    """Never returns decrypted plaintext secrets — ONLY handles and metadata."""
    rows = (await session.execute(select(VaultSecret).where(VaultSecret.user_id == user.id))).scalars().all()
    return {
        "secrets": [
            {
                "id": s.id,
                "handle": vault_service.handle_for(s.label),
                "label": s.label,
                "domain_or_connector": s.domain_or_connector,
                "require_confirm_new_domain": s.require_confirm_new_domain,
                "last_used_at": s.last_used_at.isoformat() if s.last_used_at else None,
            }
            for s in rows
        ]
    }


@app.post("/api/vault")
async def add_vault_secret(req: AddVaultSecretReq, user: User = Depends(_require_owner), session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    blob = vault_service.encrypt_secret(req.payload)
    existing = (
        await session.execute(select(VaultSecret).where(VaultSecret.user_id == user.id, VaultSecret.label == req.label))
    ).scalar_one_or_none()
    if existing:
        existing.encrypted_blob = blob
        existing.domain_or_connector = req.domain_or_connector
        existing.require_confirm_new_domain = req.require_confirm_new_domain
        sec = existing
    else:
        sec = VaultSecret(
            id=f"sec_{uuid.uuid4().hex[:8]}",
            user_id=user.id,
            label=req.label,
            domain_or_connector=req.domain_or_connector,
            encrypted_blob=blob,
            require_confirm_new_domain=req.require_confirm_new_domain,
        )
        session.add(sec)
    await session.commit()
    return {"id": sec.id, "handle": vault_service.handle_for(sec.label), "domain": sec.domain_or_connector}


@app.delete("/api/vault/{label}")
async def delete_vault_secret(label: str, user: User = Depends(_require_owner), session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    clean = label.replace("vault://", "")
    sec = (await session.execute(select(VaultSecret).where(VaultSecret.user_id == user.id, VaultSecret.label == clean))).scalar_one_or_none()
    if not sec:
        raise HTTPException(status_code=404, detail="Vault handle not found")
    await session.delete(sec)
    await session.commit()
    return {"revoked": f"vault://{clean}"}


@app.get("/api/connectors")
async def list_connectors() -> dict[str, Any]:
    return {"connectors": connector_service.list_connectors()}


@app.post("/api/connectors/{app_name}/connect")
async def connect_app(app_name: str) -> dict[str, Any]:
    return {"connector": connector_service.connect(app_name)}


@app.post("/api/connectors/{app_name}/disconnect")
async def disconnect_app(app_name: str) -> dict[str, Any]:
    res = connector_service.disconnect(app_name)
    if not res:
        raise HTTPException(status_code=404, detail="Connector not found")
    return {"connector": res}


@app.get("/api/schedules")
async def list_schedules(session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    rows = (await session.execute(select(Schedule))).scalars().all()
    return {
        "schedules": [
            {
                "id": s.id,
                "agent_id": s.agent_id,
                "trigger_type": s.trigger_type,
                "expression_or_interval": s.expression_or_interval,
                "prompt": s.prompt,
                "enabled": s.enabled,
            }
            for s in rows
        ]
    }


@app.post("/api/schedules")
async def create_schedule(req: CreateScheduleReq, session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    sch = Schedule(
        id=f"sch_{uuid.uuid4().hex[:8]}",
        agent_id=req.agent_id,
        channel_id=req.channel_id,
        trigger_type=req.trigger_type,
        expression_or_interval=req.expression_or_interval,
        prompt=req.prompt,
        enabled=True,
    )
    session.add(sch)
    await session.commit()
    return {"id": sch.id, "trigger_type": sch.trigger_type}


@app.post("/api/proactive/brief")
async def trigger_brief(agent_id: str = "agt_primary", user: User = Depends(_require_owner), session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    agent = await session.get(Agent, agent_id)
    ev = (await session.execute(select(Channel).where(Channel.agent_id == agent_id, Channel.is_everything_feed.is_(True)))).scalar_one_or_none()
    if not agent or not ev:
        raise HTTPException(status_code=404, detail="Agent or Everything feed not found")
    res = await proactive_service.generate_morning_brief(
        session, user, agent, ev, manual=True, connector_items=connector_service.get_recent_deltas()
    )
    await session.commit()
    return res


@app.patch("/api/settings")
async def update_settings(req: UpdateSettingsReq, user: User = Depends(_require_owner), session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    if req.search_chats_enabled is not None:
        user.search_chats_enabled = req.search_chats_enabled
    if req.token_budget_daily is not None:
        user.token_budget_daily = req.token_budget_daily
    if req.poll_cadence_minutes is not None:
        user.poll_cadence_minutes = req.poll_cadence_minutes
    if req.quiet_hours is not None:
        user.quiet_hours_json = req.quiet_hours
    await session.commit()
    return {"ok": True, "search_chats_enabled": user.search_chats_enabled, "token_budget_daily": user.token_budget_daily}


@app.get("/api/audit")
async def get_audit_and_usage(session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    logs = (await session.execute(select(AuditLog).order_by(desc(AuditLog.created_at)).limit(40))).scalars().all()
    total_tokens = (await session.execute(select(func.coalesce(func.sum(AuditLog.tokens_used), 0)))).scalar_one()
    spent_today = await orchestrator.daily_spend_usd(session)
    return {
        "daily_spent_usd": round(float(spent_today), 6),
        "total_tokens": int(total_tokens or 0),
        "logs": [
            {
                "id": l.id,
                "agent_id": l.agent_id,
                "task_id": l.task_id,
                "tool_name": l.tool_name,
                "input_summary": l.input_summary,
                "verification_status": l.verification_status,
                "provider_used": l.provider_used,
                "tokens_used": l.tokens_used,
                "cost_usd": l.cost_usd,
                "created_at": l.created_at.isoformat(),
            }
            for l in logs
        ],
    }


@app.post("/api/devices/fcm")
async def register_fcm_token(req: RegisterFcmReq, user: User = Depends(_require_owner), session: AsyncSession = Depends(get_db)) -> dict[str, Any]:
    tokens: list[Any] = list(user.fcm_tokens_json or [])
    tokens = [t for t in tokens if (isinstance(t, dict) and t.get("token") != req.token) or t != req.token]
    tokens.append({"token": req.token, "device": req.device_name, "registered_at": datetime.now(timezone.utc).isoformat()})
    user.fcm_tokens_json = tokens[-10:]
    await session.commit()
    return {"registered": True, "count": len(tokens)}


# --- Inbound Mail Webhook (Dotmail) ---
@app.post("/webhooks/inbound-mail")
async def inbound_mail_webhook(
    req: InboundMailReq,
    x_webhook_secret: str | None = Header(default=None),
    user: User = Depends(_require_owner),
    session: AsyncSession = Depends(get_db),
) -> dict[str, Any]:
    expected_secret = get_settings().inbound_mail_webhook_secret
    if expected_secret and x_webhook_secret != expected_secret:
        raise HTTPException(status_code=401, detail="Invalid inbound webhook secret")
    clean_handle = req.recipient_handle.split("@")[0].strip().lower()
    agent = (await session.execute(select(Agent).where(Agent.inbound_email_handle == clean_handle))).scalar_one_or_none()
    if not agent:
        agent = await session.get(Agent, "agt_primary")
    channel = (await session.execute(select(Channel).where(Channel.agent_id == agent.id, Channel.is_everything_feed.is_(True)))).scalar_one_or_none()
    res = await connector_service.process_inbound_mail(
        session,
        user,
        agent,
        channel,
        orchestrator,
        proactive_service,
        sender_email=req.sender_email,
        recipient_handle=req.recipient_handle,
        subject=req.subject,
        body_text=req.body_text,
        spf_pass=req.spf_pass,
        dkim_pass=req.dkim_pass,
        approved_team_senders=req.approved_team_senders,
    )
    await session.commit()
    if not res.get("accepted"):
        raise HTTPException(status_code=403, detail=res.get("reason", "Rejected"))
    return res


# --- Cloud Sandbox & Live Browser Take Over ---
@app.get("/api/sandbox/sessions")
async def list_sandbox_sessions(agent_id: str | None = None) -> dict[str, Any]:
    return {"sessions": sandbox_manager.list_sessions(agent_id)}


@app.post("/api/sandbox/start")
async def start_sandbox_browser(req: SandboxStartReq) -> dict[str, Any]:
    brw = sandbox_manager.start_browse(req.agent_id, req.url, req.goal)
    await ws_hub.broadcast({"type": "sandbox_updated", "session": brw.__dict__})
    return brw.__dict__


@app.post("/api/sandbox/{session_id}/takeover")
async def sandbox_takeover(session_id: str) -> dict[str, Any]:
    brw = sandbox_manager.take_over(session_id)
    if not brw:
        raise HTTPException(status_code=404, detail="Browser session not found")
    await ws_hub.broadcast({"type": "sandbox_takeover", "session_id": brw.session_id})
    return brw.__dict__


@app.post("/api/sandbox/{session_id}/done")
async def sandbox_done(
    session_id: str,
    req: SandboxDoneReq,
    user: User = Depends(_require_owner),
    session: AsyncSession = Depends(get_db),
) -> dict[str, Any]:
    brw = await sandbox_manager.release_done(
        session,
        vault_service,
        user.id,
        session_id,
        save_vault_label=req.save_vault_label,
        secret_payload=req.secret_payload,
        domain=req.domain,
    )
    if not brw:
        raise HTTPException(status_code=404, detail="Browser session not found")
    await session.commit()
    await ws_hub.broadcast({"type": "sandbox_resumed", "session_id": brw.session_id})
    return brw.__dict__


@app.post("/api/sandbox/fill-secret")
async def sandbox_fill_secret(
    req: SandboxFillSecretReq,
    user: User = Depends(_require_owner),
    session: AsyncSession = Depends(get_db),
) -> dict[str, Any]:
    res = await sandbox_manager.browser_fill_secret(
        session,
        vault_service,
        user.id,
        req.agent_id,
        session_id=req.session_id,
        selector=req.selector,
        secret_handle=req.secret_handle,
        current_domain=req.current_domain,
    )
    await session.commit()
    return res


# --- Live WebSocket Events & Local Machine Bridge ---
@app.websocket("/ws/events")
async def ws_events(websocket: WebSocket) -> None:
    await websocket.accept()
    ws_hub.clients.add(websocket)
    try:
        while True:
            await websocket.receive_text()
    except WebSocketDisconnect:
        ws_hub.clients.discard(websocket)


@app.websocket("/ws/bridge/{device_name}")
async def ws_local_bridge(websocket: WebSocket, device_name: str) -> None:
    await websocket.accept()
    ws_hub.bridge_devices[device_name] = websocket
    await ws_hub.broadcast({"type": "bridge_status", **ws_hub.bridge_status()})
    try:
        while True:
            raw = await websocket.receive_text()
            await ws_hub.broadcast({"type": "bridge_message", "device": device_name, "payload": raw})
    except WebSocketDisconnect:
        ws_hub.bridge_devices.pop(device_name, None)
        await ws_hub.broadcast({"type": "bridge_status", **ws_hub.bridge_status()})
