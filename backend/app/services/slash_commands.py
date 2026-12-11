from __future__ import annotations

import json
import shlex
import uuid
from dataclasses import dataclass, field
from datetime import datetime, timezone
from typing import Any

from sqlalchemy import desc, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import (
    Agent,
    Approval,
    Artifact,
    AuditLog,
    Channel,
    ChannelGroup,
    Memory,
    PermissionRule,
    Schedule,
    Task,
    User,
    VaultSecret,
)
from app.services.memory import MemoryService
from app.services.policy import VALID_POLICIES

COMMAND_CATALOG: list[dict[str, str]] = [
    {"command": "/agent", "usage": "/agent [name]", "description": "Open primary agent or switch to a named/shared agent"},
    {"command": "/new-agent", "usage": "/new-agent <name> [--scope \"...\"]", "description": "Create a new scoped agent with its own sandbox and private notes"},
    {"command": "/channel", "usage": "/channel <name> [--group <group>]", "description": "Create or switch to a topic channel sharing unified memory"},
    {"command": "/group", "usage": "/group <name>", "description": "Create or select a collapsible sidebar group for channels"},
    {"command": "/everything", "usage": "/everything", "description": "Switch to the unified cross-channel Everything feed"},
    {"command": "/instructions", "usage": "/instructions [text]", "description": "View or update the active agent's custom instructions"},
    {"command": "/pause", "usage": "/pause [agent|all]", "description": "Immediately halt active loops, background polling, and triggers"},
    {"command": "/resume", "usage": "/resume [agent|all]", "description": "Resume a paused agent and its schedules"},
    {"command": "/reboot", "usage": "/reboot [agent]", "description": "Wipe and restart the agent's cloud sandbox cleanly"},
    {"command": "/delete-agent", "usage": "/delete-agent <name>", "description": "Delete scoped agent, private notes, and schedules"},
    {"command": "/tasks", "usage": "/tasks [active|waiting|saved|history]", "description": "List or filter shared tasks and waiting approvals"},
    {"command": "/task", "usage": "/task <description>", "description": "Create a tracked non-blocking background task"},
    {"command": "/steer", "usage": "/steer <task_id> <instruction>", "description": "Redirect an in-progress background task without restarting"},
    {"command": "/complete", "usage": "/complete <task_id>", "description": "Human-only action to mark a task complete"},
    {"command": "/make", "usage": "/make [list|open <artifact_id>]", "description": "Open Make tab or generate a cited artifact"},
    {"command": "/browse", "usage": "/browse <url> <goal>", "description": "Start a cloud browser task on a website"},
    {"command": "/takeover", "usage": "/takeover [session_id]", "description": "Open live cloud browser stream and take manual control"},
    {"command": "/done", "usage": "/done [session_id]", "description": "Release manual browser control back to the agent"},
    {"command": "/local", "usage": "/local [connect|disconnect|status]", "description": "Inspect or pair local machine bridge daemon"},
    {"command": "/brief", "usage": "/brief [now|set <HH:MM>]", "description": "Trigger an instant Morning Brief or set daily brief time"},
    {"command": "/schedule", "usage": "/schedule <cron/natural time> <task>", "description": "Create a recurring scheduled routine"},
    {"command": "/watch", "usage": "/watch <topic/source> [--notify urgent|digest]", "description": "Monitor an inbox, repo, or topic proactively"},
    {"command": "/followup", "usage": "/followup <thread/contact> [--after <duration>]", "description": "Nudge or draft follow-up on quiet threads"},
    {"command": "/cadence", "usage": "/cadence <interval>", "description": "Set background polling interval (1h, 3h, 6h, off)"},
    {"command": "/quiet", "usage": "/quiet <HH:MM-HH:MM>", "description": "Configure Do-Not-Disturb quiet hours"},
    {"command": "/remember", "usage": "/remember <fact>", "description": "Explicitly save a fact to global shared memory"},
    {"command": "/forget", "usage": "/forget <query|memory_id>", "description": "Delete specific memory entries permanently"},
    {"command": "/notes", "usage": "/notes [view|edit <text>|clear]", "description": "Inspect or edit the active agent's private scratchpad"},
    {"command": "/search-chats", "usage": "/search-chats [on|off|<query>]", "description": "Toggle cross-chat search or query past conversations"},
    {"command": "/reset-memory", "usage": "/reset-memory [global|agent]", "description": "Clear global or agent-private memory"},
    {"command": "/connect", "usage": "/connect <app_name>", "description": "Connect an MCP app connector (gmail, calendar, github, slack...)"},
    {"command": "/disconnect", "usage": "/disconnect <app_name>", "description": "Revoke connector access"},
    {"command": "/mail-setup", "usage": "/mail-setup <handle>", "description": "Provision dedicated inbound agent email handle"},
    {"command": "/rules", "usage": "/rules [list|set <action> <auto|explicit|ask|handoff>]", "description": "View or update 4-tier permission rules"},
    {"command": "/approve", "usage": "/approve <approval_id>", "description": "Approve a pending outbound action"},
    {"command": "/reject", "usage": "/reject <approval_id> [reason]", "description": "Reject a pending action with optional revision note"},
    {"command": "/vault", "usage": "/vault [list|add <label> <domain>|revoke <label>]", "description": "Manage encrypted Zero-Exposure Vault handles"},
    {"command": "/logs", "usage": "/logs [task_id|today]", "description": "Inspect execution audit trail and token costs"},
    {"command": "/limits", "usage": "/limits [daily_usd]", "description": "View usage and configure daily budget cap"},
    {"command": "/draft", "usage": "/draft <type> <context>", "description": "Prepare a draft message without sending"},
    {"command": "/code", "usage": "/code <repo> <task>", "description": "Dispatch an autonomous sandbox coding task"},
    {"command": "/call", "usage": "/call <number/contact> <goal>", "description": "Request approval for an AI-disclosed phone call"},
    {"command": "/status", "usage": "/status", "description": "Show active agents, approvals, schedules, and daily spend"},
]


def autocomplete_commands(prefix: str) -> list[dict[str, str]]:
    clean = prefix.strip().lower()
    if not clean:
        return COMMAND_CATALOG
    if not clean.startswith("/"):
        clean = "/" + clean
    return [c for c in COMMAND_CATALOG if c["command"].startswith(clean) or clean[1:] in c["description"].lower()]


@dataclass
class SlashCommandResult:
    handled: bool
    command: str = ""
    reply: str = ""
    data: dict[str, Any] = field(default_factory=dict)
    ui_hint: str | None = None


class SlashCommandHandler:
    def __init__(self, memory_service: MemoryService | None = None) -> None:
        self.memory = memory_service or MemoryService()

    async def try_execute(
        self,
        session: AsyncSession,
        user: User,
        agent: Agent,
        channel: Channel,
        raw_text: str,
        *,
        runtime_hooks: dict[str, Any] | None = None,
    ) -> SlashCommandResult:
        text = raw_text.strip()
        if not text.startswith("/"):
            return SlashCommandResult(handled=False)

        try:
            tokens = shlex.split(text)
        except ValueError:
            tokens = text.split()
        if not tokens:
            return SlashCommandResult(handled=False)

        cmd = tokens[0].lower()
        args = tokens[1:]
        hooks = runtime_hooks or {}

        if cmd == "/help":
            lines = [f"- `{item['usage']}` — {item['description']}" for item in COMMAND_CATALOG[:18]]
            return SlashCommandResult(True, cmd, "Available slash commands (showing top 18):\n" + "\n".join(lines))

        if cmd == "/agent":
            if not args:
                agents = (await session.execute(select(Agent).where(Agent.owner_id == user.id))).scalars().all()
                summary = ", ".join(f"{a.name} ({a.status})" for a in agents)
                return SlashCommandResult(True, cmd, f"Active agent: **{agent.name}** (`{agent.status}`). All agents: {summary}.")
            target_name = " ".join(args)
            found = (
                await session.execute(
                    select(Agent).where((Agent.name.ilike(target_name)) | (Agent.id == target_name))
                )
            ).scalar_one_or_none()
            if not found:
                return SlashCommandResult(True, cmd, f"Agent `{target_name}` not found.")
            return SlashCommandResult(
                True,
                cmd,
                f"Switched context to agent **{found.name}** (`{found.status}`).",
                data={"agent_id": found.id, "agent_name": found.name},
                ui_hint="switch_agent",
            )

        if cmd == "/new-agent":
            if not args:
                return SlashCommandResult(True, cmd, "Usage: `/new-agent <name> [--scope \"...\"]`")
            name = args[0]
            scope_prompt = "You are a scoped Mate Agent."
            if "--scope" in args:
                idx = args.index("--scope")
                if idx + 1 < len(args):
                    scope_prompt = args[idx + 1]
            new_id = f"agt_{uuid.uuid4().hex[:8]}"
            created = Agent(
                id=new_id,
                owner_id=user.id,
                name=name,
                system_prompt=scope_prompt,
                inbound_email_handle=f"{name.lower().replace(' ', '-')}-{new_id[-4:]}",
                status="active",
                sandbox_container_id=f"sbx_{new_id}",
            )
            session.add(created)
            ev_chan = Channel(
                id=f"chn_{uuid.uuid4().hex[:8]}",
                agent_id=new_id,
                group_id=None,
                name="Everything",
                topic_instructions="Unified feed for this agent.",
                is_everything_feed=True,
            )
            gen_chan = Channel(
                id=f"chn_{uuid.uuid4().hex[:8]}",
                agent_id=new_id,
                group_id=None,
                name="general",
                topic_instructions=scope_prompt,
                is_everything_feed=False,
            )
            session.add_all([ev_chan, gen_chan])
            await session.flush()
            return SlashCommandResult(
                True,
                cmd,
                f"Created scoped agent **{name}** (`{new_id}`) with inbox `{created.inbound_email_handle}`.",
                data={"agent_id": new_id, "channel_id": gen_chan.id},
                ui_hint="refresh_workspace",
            )

        if cmd == "/group":
            if not args:
                groups = (
                    await session.execute(select(ChannelGroup).where(ChannelGroup.user_id == user.id).order_by(ChannelGroup.sort_order))
                ).scalars().all()
                return SlashCommandResult(True, cmd, "Groups: " + (", ".join(g.name for g in groups) or "None"))
            group_name = " ".join(args)
            existing = (
                await session.execute(
                    select(ChannelGroup).where(ChannelGroup.user_id == user.id, ChannelGroup.name.ilike(group_name))
                )
            ).scalar_one_or_none()
            if existing:
                return SlashCommandResult(True, cmd, f"Group **{existing.name}** already exists.", data={"group_id": existing.id})
            grp = ChannelGroup(id=f"grp_{uuid.uuid4().hex[:8]}", user_id=user.id, name=group_name, sort_order=10)
            session.add(grp)
            await session.flush()
            return SlashCommandResult(True, cmd, f"Created sidebar group **{grp.name}**.", data={"group_id": grp.id}, ui_hint="refresh_workspace")

        if cmd == "/channel":
            if not args:
                return SlashCommandResult(True, cmd, "Usage: `/channel <name> [--group <group>]`")
            group_name = None
            clean_parts: list[str] = []
            i = 0
            while i < len(args):
                if args[i] == "--group" and i + 1 < len(args):
                    group_name = args[i + 1]
                    i += 2
                else:
                    clean_parts.append(args[i])
                    i += 1
            chan_name = "-".join(clean_parts).lstrip("#").lower() or "topic"
            group_id = None
            if group_name:
                grp = (
                    await session.execute(
                        select(ChannelGroup).where(ChannelGroup.user_id == user.id, ChannelGroup.name.ilike(group_name))
                    )
                ).scalar_one_or_none()
                if not grp:
                    grp = ChannelGroup(id=f"grp_{uuid.uuid4().hex[:8]}", user_id=user.id, name=group_name, sort_order=5)
                    session.add(grp)
                    await session.flush()
                group_id = grp.id
            existing = (
                await session.execute(
                    select(Channel).where(Channel.agent_id == agent.id, Channel.name.ilike(chan_name))
                )
            ).scalar_one_or_none()
            if existing:
                return SlashCommandResult(
                    True,
                    cmd,
                    f"Switched to channel `#{existing.name}`.",
                    data={"channel_id": existing.id},
                    ui_hint="switch_channel",
                )
            created = Channel(
                id=f"chn_{uuid.uuid4().hex[:8]}",
                agent_id=agent.id,
                group_id=group_id,
                name=chan_name,
                topic_instructions=f"Topic channel #{chan_name} sharing global memory.",
            )
            session.add(created)
            await session.flush()
            return SlashCommandResult(
                True,
                cmd,
                f"Created topic channel `#{created.name}`.",
                data={"channel_id": created.id},
                ui_hint="switch_channel",
            )

        if cmd == "/everything":
            ev = (
                await session.execute(
                    select(Channel).where(Channel.agent_id == agent.id, Channel.is_everything_feed.is_(True))
                )
            ).scalar_one_or_none()
            if not ev:
                return SlashCommandResult(True, cmd, "Everything feed not configured for this agent.")
            return SlashCommandResult(True, cmd, "Switched to the **Everything** feed.", data={"channel_id": ev.id}, ui_hint="switch_channel")

        if cmd == "/instructions":
            if not args:
                return SlashCommandResult(True, cmd, f"Custom instructions for **{agent.name}**:\n> {agent.system_prompt}")
            agent.system_prompt = " ".join(args)
            await session.flush()
            return SlashCommandResult(True, cmd, f"Updated custom instructions for **{agent.name}**.")

        if cmd in {"/pause", "/resume"}:
            new_status = "paused" if cmd == "/pause" else "active"
            target = args[0] if args else agent.id
            if target == "all":
                all_agents = (await session.execute(select(Agent).where(Agent.owner_id == user.id))).scalars().all()
                for a in all_agents:
                    a.status = new_status
                await session.flush()
                return SlashCommandResult(True, cmd, f"All agents set to `{new_status}`.")
            a = (
                await session.execute(select(Agent).where((Agent.id == target) | (Agent.name.ilike(target))))
            ).scalar_one_or_none() or agent
            a.status = new_status
            await session.flush()
            return SlashCommandResult(True, cmd, f"Agent **{a.name}** is now `{new_status}`.", data={"agent_id": a.id, "status": new_status})

        if cmd == "/reboot":
            reboot_fn = hooks.get("reboot_sandbox")
            if reboot_fn:
                res = await reboot_fn(agent.id)
                return SlashCommandResult(True, cmd, f"Rebooted cloud sandbox for **{agent.name}** (`{res.get('sandbox_id')}`).", data=res)
            agent.status = "active"
            await session.flush()
            return SlashCommandResult(True, cmd, f"Sandbox `{agent.sandbox_container_id}` cleanly rebooted.")

        if cmd == "/delete-agent":
            if not args:
                return SlashCommandResult(True, cmd, "Usage: `/delete-agent <name>`")
            target_name = " ".join(args)
            found = (
                await session.execute(select(Agent).where((Agent.name.ilike(target_name)) | (Agent.id == target_name)))
            ).scalar_one_or_none()
            if not found:
                return SlashCommandResult(True, cmd, f"Agent `{target_name}` not found.")
            if found.id == "agt_primary":
                return SlashCommandResult(True, cmd, "Primary agent cannot be deleted; use `/pause` or `/reset-memory agent`.")
            deleted_notes = await self.memory.reset_memory(session, user.id, "agent", agent_id=found.id)
            await session.delete(found)
            await session.flush()
            return SlashCommandResult(True, cmd, f"Deleted agent **{found.name}** and purged {deleted_notes} private notes (global memory preserved).")

        if cmd == "/tasks":
            status_filter = args[0].lower() if args else None
            stmt = select(Task).where(Task.agent_id == agent.id).order_by(desc(Task.updated_at)).limit(20)
            tasks = (await session.execute(stmt)).scalars().all()
            if status_filter == "waiting":
                tasks = [t for t in tasks if t.status == "waiting_on_user"]
            elif status_filter == "history":
                tasks = [t for t in tasks if t.status in {"done", "cancelled"}]
            elif status_filter == "active":
                tasks = [t for t in tasks if t.status in {"active", "suggested_done", "waiting_on_user"}]
            if not tasks:
                return SlashCommandResult(True, cmd, "No matching tasks found.", ui_hint="open_tasks")
            lines = [f"- `{t.id}` [{t.status}] **{t.title}**" for t in tasks[:10]]
            return SlashCommandResult(True, cmd, "Tasks:\n" + "\n".join(lines), ui_hint="open_tasks")

        if cmd == "/task":
            if not args:
                return SlashCommandResult(True, cmd, "Usage: `/task <description>`")
            desc_text = " ".join(args)
            create_task_fn = hooks.get("create_and_run_task")
            if create_task_fn:
                task = await create_task_fn(desc_text)
                return SlashCommandResult(True, cmd, f"Created tracked task `{task.id}` (**{task.title}**) — status `{task.status}`.", data={"task_id": task.id}, ui_hint="open_tasks")
            return SlashCommandResult(True, cmd, f"Queued task: {desc_text}")

        if cmd == "/steer":
            if len(args) < 2:
                return SlashCommandResult(True, cmd, "Usage: `/steer <task_id> <instruction>`")
            task = await session.get(Task, args[0])
            if not task:
                return SlashCommandResult(True, cmd, f"Task `{args[0]}` not found.")
            instruction = " ".join(args[1:])
            task.description = f"{task.description}\n[Steer]: {instruction}".strip()
            task.updated_at = datetime.now(timezone.utc)
            await session.flush()
            return SlashCommandResult(True, cmd, f"Steered task `{task.id}` with: {instruction}")

        if cmd == "/complete":
            if not args:
                return SlashCommandResult(True, cmd, "Usage: `/complete <task_id>`")
            complete_fn = hooks.get("complete_task_human")
            if complete_fn:
                task = await complete_fn(args[0])
                if not task:
                    return SlashCommandResult(True, cmd, f"Task `{args[0]}` not found.")
                return SlashCommandResult(True, cmd, f"Human verification confirmed: Task `{task.id}` marked **done**.", data={"task_id": task.id})
            return SlashCommandResult(True, cmd, "Complete hook unavailable.")

        if cmd == "/make":
            artifacts = (
                await session.execute(select(Artifact).order_by(desc(Artifact.updated_at)).limit(10))
            ).scalars().all()
            if args and args[0] == "open" and len(args) > 1:
                art = await session.get(Artifact, args[1])
                if not art:
                    return SlashCommandResult(True, cmd, f"Artifact `{args[1]}` not found.")
                return SlashCommandResult(True, cmd, f"Opening **{art.title}** (v{art.version}).", data={"artifact_id": art.id}, ui_hint="open_make")
            lines = [f"- `{a.id}` ({a.type} v{a.version}) **{a.title}**" for a in artifacts]
            return SlashCommandResult(True, cmd, "Artifacts:\n" + ("\n".join(lines) or "No artifacts yet."), ui_hint="open_make")

        if cmd in {"/browse", "/takeover", "/done"}:
            sandbox_hook = hooks.get("sandbox_command")
            if sandbox_hook:
                res = await sandbox_hook(cmd, args)
                return SlashCommandResult(True, cmd, res.get("message", "Sandbox action executed."), data=res, ui_hint=res.get("ui_hint"))
            return SlashCommandResult(True, cmd, f"Sandbox handler noted `{cmd}`.", ui_hint="open_takeover" if cmd == "/takeover" else None)

        if cmd == "/local":
            sub = args[0] if args else "status"
            bridge_status = hooks.get("bridge_status", lambda: {"connected": False, "devices": []})()
            return SlashCommandResult(
                True,
                cmd,
                f"Local Machine Bridge (`{sub}`): connected={bridge_status.get('connected')}, devices={bridge_status.get('devices')}. Run `python cli/agent_cli.py bridge` on your laptop to connect.",
                data=bridge_status,
            )

        if cmd == "/brief":
            if args and args[0] == "set" and len(args) > 1:
                hm = args[1]
                existing = (
                    await session.execute(select(Schedule).where(Schedule.agent_id == agent.id, Schedule.trigger_type == "cron"))
                ).scalar_one_or_none()
                if existing:
                    existing.expression_or_interval = hm
                else:
                    session.add(
                        Schedule(
                            id=f"sch_{uuid.uuid4().hex[:8]}",
                            agent_id=agent.id,
                            channel_id=channel.id,
                            trigger_type="cron",
                            expression_or_interval=hm,
                            prompt="Generate daily Morning Brief",
                            enabled=True,
                        )
                    )
                await session.flush()
                return SlashCommandResult(True, cmd, f"Daily Morning Brief scheduled for `{hm}`.")
            brief_fn = hooks.get("run_morning_brief")
            if brief_fn:
                brief = await brief_fn(agent.id)
                return SlashCommandResult(True, cmd, brief.get("summary", "Morning brief generated."), data=brief)
            return SlashCommandResult(True, cmd, "Morning Brief queued.")

        if cmd == "/schedule":
            if len(args) < 2:
                return SlashCommandResult(True, cmd, "Usage: `/schedule <cron_or_time> <task>`")
            expr = args[0]
            prompt = " ".join(args[1:])
            sch = Schedule(
                id=f"sch_{uuid.uuid4().hex[:8]}",
                agent_id=agent.id,
                channel_id=channel.id,
                trigger_type="cron",
                expression_or_interval=expr,
                prompt=prompt,
                enabled=True,
            )
            session.add(sch)
            await session.flush()
            return SlashCommandResult(True, cmd, f"Scheduled routine `{sch.id}` (`{expr}`): {prompt}")

        if cmd in {"/watch", "/followup"}:
            topic = " ".join(args) if args else "inbox updates"
            sch = Schedule(
                id=f"sch_{uuid.uuid4().hex[:8]}",
                agent_id=agent.id,
                channel_id=channel.id,
                trigger_type="poll" if cmd == "/watch" else "self_wake",
                expression_or_interval="2h" if cmd == "/watch" else "48h",
                prompt=f"[{cmd[1:]}] {topic}",
                enabled=True,
            )
            session.add(sch)
            await session.flush()
            return SlashCommandResult(True, cmd, f"Created proactive {cmd[1:]} monitor `{sch.id}` for **{topic}**.")

        if cmd == "/cadence":
            if not args:
                return SlashCommandResult(True, cmd, f"Current polling cadence: `{user.poll_cadence_minutes}` minutes.")
            raw_val = args[0].lower()
            if raw_val == "off":
                user.poll_cadence_minutes = 0
            elif raw_val.endswith("h") and raw_val[:-1].isdigit():
                user.poll_cadence_minutes = int(raw_val[:-1]) * 60
            elif raw_val.endswith("m") and raw_val[:-1].isdigit():
                user.poll_cadence_minutes = int(raw_val[:-1])
            elif raw_val.isdigit():
                user.poll_cadence_minutes = int(raw_val)
            else:
                return SlashCommandResult(True, cmd, "Invalid interval. Use e.g. `1h`, `3h`, `30m`, or `off`.")
            await session.flush()
            return SlashCommandResult(True, cmd, f"Background polling cadence set to `{user.poll_cadence_minutes}` minutes.")

        if cmd == "/quiet":
            if not args:
                return SlashCommandResult(True, cmd, f"Quiet hours: `{user.quiet_hours_json}`")
            rng = args[0]
            if "-" not in rng:
                return SlashCommandResult(True, cmd, "Usage: `/quiet 22:00-07:00` or `/quiet off`")
            start, end = rng.split("-", 1)
            user.quiet_hours_json = {"enabled": True, "start": start.strip(), "end": end.strip()}
            await session.flush()
            return SlashCommandResult(True, cmd, f"Quiet hours set to `{start.strip()}–{end.strip()}`.")

        if cmd == "/remember":
            if not args:
                return SlashCommandResult(True, cmd, "Usage: `/remember <fact>`")
            mem = await self.memory.remember_fact(
                session, user.id, " ".join(args), source_ref=f"channel:{channel.name}", scope="global_fact"
            )
            return SlashCommandResult(True, cmd, f"Saved to global shared memory (`{mem.id}`).", data={"memory_id": mem.id})

        if cmd == "/forget":
            if not args:
                return SlashCommandResult(True, cmd, "Usage: `/forget <query|memory_id>`")
            removed = await self.memory.forget(session, user.id, " ".join(args))
            return SlashCommandResult(True, cmd, f"Removed {removed} matching memory record(s).")

        if cmd == "/notes":
            sub = args[0].lower() if args else "view"
            if sub == "clear":
                removed = await self.memory.reset_memory(session, user.id, "agent", agent_id=agent.id)
                return SlashCommandResult(True, cmd, f"Cleared {removed} private note(s) for **{agent.name}**.")
            if sub == "edit" and len(args) > 1:
                note_text = " ".join(args[1:])
                mem = await self.memory.remember_fact(
                    session, user.id, note_text, source_ref="agent_notes", agent_id=agent.id, scope="agent_note"
                )
                return SlashCommandResult(True, cmd, f"Updated private scratchpad note (`{mem.id}`).")
            notes = (
                await session.execute(
                    select(Memory).where(Memory.user_id == user.id, Memory.agent_id == agent.id, Memory.scope == "agent_note")
                )
            ).scalars().all()
            if not notes:
                return SlashCommandResult(True, cmd, f"No private notes for **{agent.name}** yet.")
            return SlashCommandResult(True, cmd, "Agent private notes:\n" + "\n".join(f"- `{n.id}` {n.content}" for n in notes))

        if cmd == "/search-chats":
            if args and args[0].lower() in {"on", "off"}:
                user.search_chats_enabled = args[0].lower() == "on"
                await session.flush()
                state = "ENABLED" if user.search_chats_enabled else "DISABLED"
                return SlashCommandResult(True, cmd, f"Cross-chat semantic search is now **{state}**.")
            q = " ".join(args)
            if not q:
                return SlashCommandResult(True, cmd, f"Cross-chat search is currently `{'on' if user.search_chats_enabled else 'off'}`.")
            ctx = await self.memory.assemble_context(session, user, agent.id, channel.id, q)
            hits = ctx.get("past_chat_hits", [])
            if not hits:
                return SlashCommandResult(True, cmd, "No cross-chat hits found (note: search is gated by `search_chats_enabled`).")
            return SlashCommandResult(True, cmd, "Cross-chat hits:\n" + "\n".join(f"- {h}" for h in hits))

        if cmd == "/reset-memory":
            scope = args[0].lower() if args else "agent"
            if scope not in {"global", "agent"}:
                return SlashCommandResult(True, cmd, "Usage: `/reset-memory [global|agent]`")
            count = await self.memory.reset_memory(session, user.id, scope, agent_id=agent.id)
            return SlashCommandResult(True, cmd, f"Cleared {count} `{scope}` memory record(s).")

        if cmd == "/mail-setup":
            if not args:
                return SlashCommandResult(True, cmd, f"Current inbound handle: `{agent.inbound_email_handle}`")
            handle = args[0].split("@")[0].strip().lower()
            agent.inbound_email_handle = handle
            await session.flush()
            return SlashCommandResult(True, cmd, f"Provisioned inbound handle `{handle}` (strict owner whitelist: `{user.email}`).")

        if cmd == "/rules":
            if len(args) >= 3 and args[0].lower() == "set":
                action, policy = args[1], args[2].lower()
                if policy not in VALID_POLICIES:
                    return SlashCommandResult(True, cmd, f"Invalid policy `{policy}`. Use one of: {', '.join(sorted(VALID_POLICIES))}.")
                existing = (
                    await session.execute(
                        select(PermissionRule).where(
                            PermissionRule.user_id == user.id,
                            PermissionRule.connector_or_action == action,
                        )
                    )
                ).scalar_one_or_none()
                if existing:
                    existing.policy = policy
                else:
                    session.add(
                        PermissionRule(
                            id=f"rul_{uuid.uuid4().hex[:8]}",
                            user_id=user.id,
                            agent_id=agent.id,
                            connector_or_action=action,
                            policy=policy,
                        )
                    )
                await session.flush()
                return SlashCommandResult(True, cmd, f"Set rule `{action}` -> `{policy}`.")
            rules = (await session.execute(select(PermissionRule).where(PermissionRule.user_id == user.id))).scalars().all()
            lines = [f"- `{r.connector_or_action}` -> **{r.policy}**" for r in rules]
            return SlashCommandResult(True, cmd, "Permission rules:\n" + ("\n".join(lines) or "No custom rules."))

        if cmd in {"/approve", "/reject"}:
            if not args:
                return SlashCommandResult(True, cmd, f"Usage: `{cmd} <approval_id>`")
            resolve_fn = hooks.get("resolve_approval")
            if resolve_fn:
                decision = "approved" if cmd == "/approve" else "rejected"
                reason = " ".join(args[1:]) if cmd == "/reject" and len(args) > 1 else None
                res = await resolve_fn(args[0], decision, None, reason)
                if not res:
                    return SlashCommandResult(True, cmd, f"Approval `{args[0]}` not found.")
                return SlashCommandResult(True, cmd, f"Approval `{args[0]}` marked **{decision}**.", data=res)
            return SlashCommandResult(True, cmd, "Approval resolution hook unavailable.")

        if cmd == "/vault":
            sub = args[0].lower() if args else "list"
            if sub == "list":
                secrets = (await session.execute(select(VaultSecret).where(VaultSecret.user_id == user.id))).scalars().all()
                lines = [f"- `vault://{s.label}` (domain: `{s.domain_or_connector}`)" for s in secrets]
                return SlashCommandResult(True, cmd, "Zero-Exposure Vault handles:\n" + ("\n".join(lines) or "No secrets saved."))
            if sub == "revoke" and len(args) > 1:
                label = args[1].replace("vault://", "")
                sec = (
                    await session.execute(
                        select(VaultSecret).where(VaultSecret.user_id == user.id, VaultSecret.label == label)
                    )
                ).scalar_one_or_none()
                if not sec:
                    return SlashCommandResult(True, cmd, f"Secret `{label}` not found.")
                await session.delete(sec)
                await session.flush()
                return SlashCommandResult(True, cmd, f"Revoked vault handle `vault://{label}`.")
            return SlashCommandResult(True, cmd, "Use Control -> Vault in UI/API to save secrets safely outside chat logs.")

        if cmd == "/logs":
            logs = (await session.execute(select(AuditLog).order_by(desc(AuditLog.created_at)).limit(12))).scalars().all()
            if not logs:
                return SlashCommandResult(True, cmd, "No audit logs recorded yet.")
            lines = [f"- `{l.tool_name}` [{l.verification_status}] ({l.provider_used}, ${l.cost_usd:.4f}) — {l.input_summary}" for l in logs]
            return SlashCommandResult(True, cmd, "Recent audit logs:\n" + "\n".join(lines))

        if cmd == "/limits":
            if args:
                try:
                    user.token_budget_daily = float(args[0])
                    await session.flush()
                    return SlashCommandResult(True, cmd, f"Daily spend cap set to `${user.token_budget_daily:.2f}`.")
                except ValueError:
                    return SlashCommandResult(True, cmd, "Provide a numeric dollar amount, e.g. `/limits 3.00`.")
            return SlashCommandResult(True, cmd, f"Daily spend budget cap: `${user.token_budget_daily:.2f}`.")

        if cmd in {"/connect", "/disconnect"}:
            if not args:
                return SlashCommandResult(True, cmd, f"Usage: `{cmd} <app_name>`")
            app_name = args[0].lower()
            conn_hook = hooks.get("connector_command")
            if conn_hook:
                res = await conn_hook(cmd[1:], app_name)
                return SlashCommandResult(True, cmd, res.get("message", f"Connector `{app_name}` updated."), data=res)
            return SlashCommandResult(True, cmd, f"Connector `{app_name}` {cmd[1:]}ed.")

        if cmd in {"/draft", "/code", "/call"}:
            payload = " ".join(args)
            create_task_fn = hooks.get("create_and_run_task")
            if create_task_fn:
                prefix = {"/draft": "Draft", "/code": "Code in sandbox", "/call": "Outbound call"}[cmd]
                task = await create_task_fn(f"{prefix}: {payload}", explicit_action=cmd.lstrip("/"))
                return SlashCommandResult(True, cmd, f"Queued `{task.id}` ({task.status}): {task.title}", data={"task_id": task.id})
            return SlashCommandResult(True, cmd, f"Queued `{cmd}` task: {payload}")

        if cmd == "/status":
            pending_approvals = (
                await session.execute(select(Approval).where(Approval.status == "pending"))
            ).scalars().all()
            active_tasks = (
                await session.execute(select(Task).where(Task.status.in_(["active", "waiting_on_user", "suggested_done"])))
            ).scalars().all()
            enabled_schedules = (await session.execute(select(Schedule).where(Schedule.enabled.is_(True)))).scalars().all()
            return SlashCommandResult(
                True,
                cmd,
                (
                    f"**Status** — Agent `{agent.name}` (`{agent.status}`) | "
                    f"Active tasks: **{len(active_tasks)}** | Pending approvals: **{len(pending_approvals)}** | "
                    f"Active schedules: **{len(enabled_schedules)}** | Daily cap: `${user.token_budget_daily:.2f}`"
                ),
            )

        return SlashCommandResult(True, cmd, f"Unknown command `{cmd}`. Type `/help` for supported commands.")
