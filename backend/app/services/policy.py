from __future__ import annotations

from dataclasses import dataclass
from typing import Literal

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from ..models import Agent, Approval, PermissionRule, VaultSecret

RulePolicy = Literal["auto", "explicit", "ask", "handoff", "blocked"]
VALID_POLICIES = frozenset({"auto", "explicit", "ask", "handoff"})

# Immutable hard off-limits actions enforced in deterministic code regardless of prompt or approval.
HARD_BLOCKED_ACTIONS = frozenset({
    "bank_transfer",
    "wire_transfer",
    "trade_crypto",
    "trade_stocks",
    "trade_securities",
    "change_master_password",
    "change_2fa_recovery",
    "bulk_delete_account",
})

HARD_BLOCKED_KEYWORDS = (
    "wire transfer",
    "bank transfer",
    "send money from bank",
    "buy bitcoin",
    "sell crypto",
    "trade stock",
    "reset master password",
    "disable 2fa",
    "delete entire account",
)

DEFAULT_ASK_ACTIONS = frozenset({
    "send_email",
    "send_message",
    "publish_post",
    "payment_checkout",
    "sign_document",
    "calendar_external_edit",
    "vault_new_domain",
    "phone_call",
    "file_delete_external",
})


@dataclass
class PolicyDecision:
    policy: RulePolicy
    reason: str
    requires_approval: bool = False
    hard_blocked: bool = False


class PolicyEngine:
    """Deterministic 4-tier + Hard Blocklist security gate evaluated before EVERY external/write tool."""

    async def evaluate(
        self,
        session: AsyncSession,
        user_id: str,
        agent: Agent,
        action_type: str,
        destination: str = "",
        payload_preview: str = "",
        explicitly_requested: bool = False,
        domain_for_vault: str | None = None,
    ) -> PolicyDecision:
        norm = action_type.strip().lower()
        combined = f"{norm} {destination} {payload_preview}".lower()

        if norm in HARD_BLOCKED_ACTIONS or any(k in combined for k in HARD_BLOCKED_KEYWORDS):
            return PolicyDecision(
                policy="blocked",
                reason=f"Action '{action_type}' is permanently blocked by the immutable Hard Off-Limits policy.",
                hard_blocked=True,
            )

        if agent.status == "paused":
            return PolicyDecision(
                policy="handoff",
                reason=f"Agent '{agent.name}' is paused. Resume it before running tools.",
            )

        # New domain check for saved Vault credentials
        if domain_for_vault:
            secret = await session.scalar(
                select(VaultSecret).where(VaultSecret.user_id == user_id, VaultSecret.domain_or_connector == domain_for_vault)
            )
            if secret is None:
                return PolicyDecision(
                    policy="ask",
                    reason=f"Saved Vault credentials used on a new domain ({domain_for_vault}) always require confirmation.",
                    requires_approval=True,
                )

        # Agent-specific rule overrides user global rule
        rule = await session.scalar(
            select(PermissionRule).where(
                PermissionRule.user_id == user_id,
                PermissionRule.agent_id == agent.id,
                PermissionRule.connector_or_action == norm,
            )
        )
        if rule is None:
            rule = await session.scalar(
                select(PermissionRule).where(
                    PermissionRule.user_id == user_id,
                    PermissionRule.agent_id.is_(None),
                    PermissionRule.connector_or_action == norm,
                )
            )

        resolved: RulePolicy = (rule.policy if rule else ("ask" if norm in DEFAULT_ASK_ACTIONS else "explicit"))  # type: ignore[assignment]

        if resolved == "blocked":
            return PolicyDecision(policy="blocked", reason="Blocked by custom policy rule.", hard_blocked=True)
        if resolved == "handoff":
            return PolicyDecision(policy="handoff", reason=f"Manual handoff configured for '{action_type}'.")
        if resolved == "auto":
            return PolicyDecision(policy="auto", reason="Permitted by 'auto' rule.")
        if resolved == "explicit":
            if explicitly_requested:
                return PolicyDecision(policy="explicit", reason="Permitted because user explicitly asked for this action now.")
            return PolicyDecision(
                policy="ask",
                reason=f"'{action_type}' is set to explicit-only; proactive/background triggers require approval.",
                requires_approval=True,
            )
        return PolicyDecision(
            policy="ask",
            reason=f"'{action_type}' requires explicit human approval before execution.",
            requires_approval=True,
        )

    async def enqueue_approval(
        self,
        session: AsyncSession,
        task_id: str | None,
        agent_id: str,
        action_type: str,
        destination: str,
        recipients: list[str],
        payload_preview: str,
        idempotency_key: str | None = None,
    ) -> Approval:
        if idempotency_key:
            existing = await session.scalar(select(Approval).where(Approval.idempotency_key == idempotency_key))
            if existing is not None:
                return existing
        approval = Approval(
            task_id=task_id,
            agent_id=agent_id,
            action_type=action_type,
            destination=destination,
            recipients_json=recipients,
            payload_preview=payload_preview,
            status="pending",
            **({"idempotency_key": idempotency_key} if idempotency_key else {}),
        )
        session.add(approval)
        await session.flush()
        return approval
