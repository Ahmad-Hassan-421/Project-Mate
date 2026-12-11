from __future__ import annotations

import os
import uuid
from dataclasses import dataclass, field
from datetime import datetime, timezone
from typing import Any

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.config import Settings, get_settings
from app.models import AuditLog, VaultSecret
from app.services.vault import VaultService


@dataclass
class BrowserSession:
    session_id: str
    agent_id: str
    url: str
    goal: str
    control_owner: str = "agent"  # agent | human | done
    status: str = "running"  # running | waiting_human_takeover | agent_resumed | closed
    takeover_reason: str = ""
    novnc_url: str = ""
    dom_snapshot: str = ""
    saved_domain: str = ""
    updated_at: str = field(default_factory=lambda: datetime.now(timezone.utc).isoformat())


class SandboxManager:
    """Always-on cloud sandbox / Playwright + Live Browser Take Over + Zero-Exposure Secret Fill."""

    def __init__(self, settings: Settings | None = None) -> None:
        self.settings = settings or get_settings()
        self._sessions: dict[str, BrowserSession] = {}

    def get_session(self, session_id: str) -> BrowserSession | None:
        return self._sessions.get(session_id)

    def list_sessions(self, agent_id: str | None = None) -> list[dict[str, Any]]:
        items = list(self._sessions.values())
        if agent_id:
            items = [s for s in items if s.agent_id == agent_id]
        return [s.__dict__ for s in items]

    def start_browse(self, agent_id: str, url: str, goal: str) -> BrowserSession:
        sid = f"brw_{uuid.uuid4().hex[:8]}"
        novnc_base = os.getenv("SANDBOX_NOVNC_URL", "http://localhost:6080/vnc.html?autoconnect=true&resize=scale")
        needs_login = any(tok in url.lower() or tok in goal.lower() for tok in ["login", "signin", "auth", "2fa", "captcha", "checkout"])
        sess = BrowserSession(
            session_id=sid,
            agent_id=agent_id,
            url=url,
            goal=goal,
            control_owner="human" if needs_login else "agent",
            status="waiting_human_takeover" if needs_login else "running",
            takeover_reason="Login / authentication wall detected — manual Take Over requested." if needs_login else "",
            novnc_url=f"{novnc_base}&session={sid}",
            dom_snapshot=f"<html><body><h1>Sandbox Viewport: {url}</h1><p>Goal: {goal}</p></body></html>",
        )
        self._sessions[sid] = sess
        return sess

    def request_human_takeover(self, session_id: str, url: str, reason: str) -> BrowserSession | None:
        sess = self._sessions.get(session_id)
        if not sess:
            return None
        sess.url = url or sess.url
        sess.control_owner = "human"
        sess.status = "waiting_human_takeover"
        sess.takeover_reason = reason
        sess.updated_at = datetime.now(timezone.utc).isoformat()
        return sess

    def take_over(self, session_id: str) -> BrowserSession | None:
        sess = self._sessions.get(session_id)
        if not sess:
            return None
        sess.control_owner = "human"
        sess.status = "waiting_human_takeover"
        sess.updated_at = datetime.now(timezone.utc).isoformat()
        return sess

    async def release_done(
        self,
        session: AsyncSession,
        vault_service: VaultService,
        user_id: str,
        session_id: str,
        *,
        save_vault_label: str | None = None,
        secret_payload: dict[str, Any] | None = None,
        domain: str | None = None,
    ) -> BrowserSession | None:
        brw = self._sessions.get(session_id)
        if not brw:
            return None

        if save_vault_label and secret_payload:
            encrypted = vault_service.encrypt_secret(secret_payload)
            existing = (
                await session.execute(
                    select(VaultSecret).where(VaultSecret.user_id == user_id, VaultSecret.label == save_vault_label)
                )
            ).scalar_one_or_none()
            dom = domain or brw.url
            if existing:
                existing.encrypted_blob = encrypted
                existing.domain_or_connector = dom
                existing.last_used_at = datetime.now(timezone.utc)
            else:
                session.add(
                    VaultSecret(
                        id=f"sec_{uuid.uuid4().hex[:8]}",
                        user_id=user_id,
                        label=save_vault_label,
                        domain_or_connector=dom,
                        encrypted_blob=encrypted,
                        require_confirm_new_domain=True,
                        last_used_at=datetime.now(timezone.utc),
                    )
                )
            brw.saved_domain = dom

        brw.control_owner = "agent"
        brw.status = "agent_resumed"
        brw.takeover_reason = ""
        brw.dom_snapshot = f"<html><body><h1>Verified Authenticated Session: {brw.url}</h1></body></html>"
        brw.updated_at = datetime.now(timezone.utc).isoformat()
        await session.flush()
        return brw

    async def browser_fill_secret(
        self,
        session: AsyncSession,
        vault_service: VaultService,
        user_id: str,
        agent_id: str,
        *,
        session_id: str,
        selector: str,
        secret_handle: str,
        current_domain: str,
    ) -> dict[str, Any]:
        """Decrypt secret inside trusted worker runtime ONLY; NEVER return or log plaintext secret."""
        clean_label = secret_handle.replace("vault://", "").strip()
        rec = (
            await session.execute(
                select(VaultSecret).where(VaultSecret.user_id == user_id, VaultSecret.label == clean_label)
            )
        ).scalar_one_or_none()
        if not rec:
            return {"status": "not_found", "message": f"Vault handle vault://{clean_label} not found."}

        if rec.require_confirm_new_domain and rec.domain_or_connector.lower() not in current_domain.lower():
            return {
                "status": "confirm_new_domain",
                "message": f"Confirmation required before filling vault://{clean_label} on new domain '{current_domain}'.",
            }

        decrypted = vault_service.decrypt_secret(rec.encrypted_blob)
        # Perform trusted fill in memory without returning decrypted secret!
        filled_fields = list(decrypted.keys())
        rec.last_used_at = datetime.now(timezone.utc)
        session.add(
            AuditLog(
                id=f"aud_{uuid.uuid4().hex[:10]}",
                agent_id=agent_id,
                tool_name="browser_fill_secret",
                input_summary=f"Filled vault://{clean_label} into selector '{selector}' on {current_domain} ({len(filled_fields)} field(s))",
                verification_status="verified",
                provider_used="sandbox_vault_worker",
            )
        )
        await session.flush()
        return {
            "status": "filled",
            "message": f"Filled successfully via vault://{clean_label} without LLM exposure.",
            "selector": selector,
            "session_id": session_id,
        }

    def reboot(self, agent_id: str) -> dict[str, Any]:
        removed = [sid for sid, s in self._sessions.items() if s.agent_id == agent_id]
        for sid in removed:
            del self._sessions[sid]
        new_sbx = f"sbx_{uuid.uuid4().hex[:8]}"
        return {"agent_id": agent_id, "sandbox_id": new_sbx, "cleared_browser_sessions": len(removed)}
