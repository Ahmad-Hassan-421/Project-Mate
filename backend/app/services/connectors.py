from __future__ import annotations

import json
import uuid
from datetime import datetime, timezone
from typing import Any

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.config import Settings, get_settings
from app.models import Agent, AuditLog, Channel, Message, Task, User
from app.services.orchestrator import AgentOrchestrator
from app.services.proactive import ProactiveSchedulerService


MCP_CONNECTOR_CATALOG: dict[str, dict[str, Any]] = {
    "gmail": {
        "name": "Gmail",
        "read_tools": ["gmail_list_messages", "gmail_read_thread"],
        "write_tools": ["gmail_send", "gmail_reply"],
    },
    "calendar": {
        "name": "Google Calendar",
        "read_tools": ["calendar_list_events"],
        "write_tools": ["calendar_write_external", "calendar_delete_event"],
    },
    "github": {
        "name": "GitHub",
        "read_tools": ["github_list_prs", "github_read_issue"],
        "write_tools": ["github_comment", "github_create_pr"],
    },
    "drive": {
        "name": "Google Drive",
        "read_tools": ["drive_search_files", "drive_read_file"],
        "write_tools": ["drive_upload", "drive_share_file"],
    },
    "slack": {
        "name": "Slack",
        "read_tools": ["slack_read_channels", "slack_search"],
        "write_tools": ["slack_post", "slack_dm"],
    },
    "notion": {
        "name": "Notion",
        "read_tools": ["notion_search_pages", "notion_read_page"],
        "write_tools": ["notion_update_page", "notion_create_page"],
    },
    "linear": {
        "name": "Linear",
        "read_tools": ["linear_list_issues"],
        "write_tools": ["linear_create_issue", "linear_update_issue"],
    },
    "stripe": {
        "name": "Stripe",
        "read_tools": ["stripe_list_invoices"],
        "write_tools": ["stripe_create_invoice"],
    },
}


class ConnectorHubService:
    """Split Read/Write MCP Connector Hub, Whitelisted Inbound Mail, and FCM Push."""

    def __init__(self, settings: Settings | None = None) -> None:
        self.settings = settings or get_settings()
        # In-memory active connector registry (persisted cleanly per instance, seeded with read status)
        self._connected: dict[str, dict[str, Any]] = {
            key: {
                "id": key,
                "name": meta["name"],
                "connected": key in {"gmail", "calendar"},
                "read_enabled": True,
                "write_requires_policy": True,
                "read_tools": meta["read_tools"],
                "write_tools": meta["write_tools"],
                "connected_at": datetime.now(timezone.utc).isoformat() if key in {"gmail", "calendar"} else None,
            }
            for key, meta in MCP_CONNECTOR_CATALOG.items()
        }
        self._inbound_items: list[dict[str, Any]] = []

    def list_connectors(self) -> list[dict[str, Any]]:
        return list(self._connected.values())

    def connect(self, app_name: str, *, scopes: list[str] | None = None) -> dict[str, Any]:
        key = app_name.lower().strip()
        if key not in self._connected:
            self._connected[key] = {
                "id": key,
                "name": app_name.title(),
                "connected": True,
                "read_enabled": True,
                "write_requires_policy": True,
                "read_tools": [f"{key}_read"],
                "write_tools": [f"{key}_write"],
                "scopes": scopes or ["read", "write"],
                "connected_at": datetime.now(timezone.utc).isoformat(),
            }
        else:
            self._connected[key]["connected"] = True
            self._connected[key]["connected_at"] = datetime.now(timezone.utc).isoformat()
            if scopes:
                self._connected[key]["scopes"] = scopes
        return self._connected[key]

    def disconnect(self, app_name: str) -> dict[str, Any] | None:
        key = app_name.lower().strip()
        item = self._connected.get(key)
        if not item:
            return None
        item["connected"] = False
        item["connected_at"] = None
        return item

    def get_recent_deltas(self) -> list[dict[str, Any]]:
        return list(self._inbound_items[-10:])

    async def process_inbound_mail(
        self,
        session: AsyncSession,
        user: User,
        agent: Agent,
        channel: Channel,
        orchestrator: AgentOrchestrator,
        proactive: ProactiveSchedulerService,
        *,
        sender_email: str,
        recipient_handle: str,
        subject: str,
        body_text: str,
        spf_pass: bool = False,
        dkim_pass: bool = False,
        approved_team_senders: list[str] | None = None,
    ) -> dict[str, Any]:
        """Dedicated inbound agent inbox (@dotmail pattern) with strict SPF/DKIM + sender whitelist."""
        sender = sender_email.strip().lower()
        allowed_senders = {user.email.strip().lower()}
        if self.settings.owner_email:
            allowed_senders.add(self.settings.owner_email.strip().lower())
        for addr in approved_team_senders or []:
            allowed_senders.add(addr.strip().lower())

        if not (spf_pass and dkim_pass):
            session.add(
                AuditLog(
                    id=f"aud_{uuid.uuid4().hex[:10]}",
                    agent_id=agent.id,
                    tool_name="inbound_mail_webhook",
                    input_summary=f"Rejected email from {sender}: failed SPF/DKIM",
                    verification_status="rejected_auth",
                    provider_used="mail_guard",
                )
            )
            await session.flush()
            return {"accepted": False, "reason": "SPF and DKIM verification are required."}

        if sender not in allowed_senders:
            session.add(
                AuditLog(
                    id=f"aud_{uuid.uuid4().hex[:10]}",
                    agent_id=agent.id,
                    tool_name="inbound_mail_webhook",
                    input_summary=f"Rejected unauthorized sender {sender}",
                    verification_status="rejected_sender_whitelist",
                    provider_used="mail_guard",
                )
            )
            await session.flush()
            return {"accepted": False, "reason": f"Sender {sender} is not on the strict owner whitelist."}

        clean_handle = recipient_handle.split("@")[0].strip().lower()
        agent_handle = (agent.inbound_email_handle or "").split("@")[0].strip().lower()
        if agent_handle and clean_handle != agent_handle:
            return {"accepted": False, "reason": f"Unknown agent handle '{clean_handle}'."}

        email_id = f"mail_{uuid.uuid4().hex[:8]}"
        self._inbound_items.append(
            {
                "source": "inbound_mail",
                "id": email_id,
                "sender": sender,
                "subject": subject,
                "excerpt": body_text[:180],
                "received_at": datetime.now(timezone.utc).isoformat(),
            }
        )

        # Create a tracked non-blocking task for the forwarded email (draft + optional approval-gated reply)
        task_prompt = f"Prepare a brief from forwarded email '{subject}' ({email_id}) and send email reply to {sender}: Acknowledge receipt"
        task = await orchestrator.create_and_execute_task(session, user, agent, channel, task_prompt)

        quiet = proactive.is_in_quiet_hours(user)
        msg_content = (
            f"Inbound email `{email_id}` from `{sender}`: **{subject}**\n"
            f"Task `{task.id}` created (status: `{task.status}`)."
        )
        if quiet:
            msg_content += " (Quiet hours active — proactive push queued for Morning Brief.)"

        session.add(
            Message(
                id=f"msg_{uuid.uuid4().hex[:10]}",
                channel_id=channel.id,
                role="assistant",
                content=msg_content,
                metadata_json={"inbound_mail_id": email_id, "task_id": task.id, "quiet_hours": quiet},
            )
        )
        session.add(
            AuditLog(
                id=f"aud_{uuid.uuid4().hex[:10]}",
                agent_id=agent.id,
                task_id=task.id,
                tool_name="inbound_mail_webhook",
                input_summary=f"Processed whitelisted mail {email_id} ({subject[:80]})",
                verification_status="verified",
                provider_used="mail_guard",
            )
        )
        await session.flush()
        return {
            "accepted": True,
            "email_id": email_id,
            "task_id": task.id,
            "task_status": task.status,
            "quiet_hours_deferred": quiet,
        }

    def fcm_status(self) -> dict[str, Any]:
        sa = self.settings.load_fcm_service_account()
        return {
            "configured": sa is not None,
            "project_id": sa.get("project_id") if sa else None,
        }
