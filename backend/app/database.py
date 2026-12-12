from __future__ import annotations

from collections.abc import AsyncIterator
from typing import Optional

from sqlalchemy import select, text
from sqlalchemy.ext.asyncio import AsyncEngine, AsyncSession, async_sessionmaker, create_async_engine

from .config import get_settings
from .models import (
    Agent,
    Base,
    Channel,
    ChannelGroup,
    PermissionRule,
    User,
)

_engine: Optional[AsyncEngine] = None
_session_factory: Optional[async_sessionmaker[AsyncSession]] = None


def build_engine(database_url: str | None = None) -> AsyncEngine:
    url = database_url or get_settings().async_database_url
    kwargs: dict = {"echo": False, "future": True}
    if url.startswith("postgresql+asyncpg://"):
        kwargs["pool_pre_ping"] = True
        kwargs["pool_size"] = 5
        kwargs["max_overflow"] = 10
        if "pooler.supabase.com" in url or ":6543" in url:
            kwargs["connect_args"] = {"statement_cache_size": 0}
    return create_async_engine(url, **kwargs)


def get_engine() -> AsyncEngine:
    global _engine, _session_factory
    if _engine is None:
        _engine = build_engine()
        _session_factory = async_sessionmaker(_engine, expire_on_commit=False, class_=AsyncSession)
    return _engine


def get_session_factory() -> async_sessionmaker[AsyncSession]:
    get_engine()
    assert _session_factory is not None
    return _session_factory


def reset_engine() -> None:
    global _engine, _session_factory
    _engine = None
    _session_factory = None


async def get_db() -> AsyncIterator[AsyncSession]:
    factory = get_session_factory()
    async with factory() as session:
        yield session


async def init_db(engine: AsyncEngine | None = None) -> None:
    target = engine or get_engine()
    if target.dialect.name == "postgresql":
        try:
            async with target.begin() as conn:
                await conn.execute(text("CREATE EXTENSION IF NOT EXISTS vector"))
        except Exception:
            # Managed DB may restrict CREATE EXTENSION; JSON embedding column remains operational.
            pass
    async with target.begin() as conn:
        await conn.run_sync(Base.metadata.create_all)
    await ensure_seed_data(target)


async def ensure_seed_data(engine: AsyncEngine | None = None) -> None:
    settings = get_settings()
    target = engine or get_engine()
    factory = async_sessionmaker(target, expire_on_commit=False, class_=AsyncSession)
    async with factory() as session:
        user = await session.scalar(select(User).limit(1))
        if user is None:
            user = User(
                id="usr_owner",
                email=settings.owner_email or "owner@localhost",
                timezone="Asia/Karachi",
                token_budget_daily=settings.daily_usd_budget_cap,
                search_chats_enabled=True,
                poll_cadence_minutes=120,
            )
            session.add(user)
            await session.flush()

        agent = await session.scalar(select(Agent).where(Agent.owner_id == user.id).limit(1))
        if agent is None:
            handle = (user.email.split("@")[0] if "@" in user.email else "mate")[:24].lower()
            agent = Agent(
                id="agt_primary",
                owner_id=user.id,
                name="Mate Primary",
                system_prompt="You are Mate, an always-on proactive personal AI agent. Be concise, accurate, verify external writes, and cite sources.",
                inbound_email_handle=f"{handle}@{settings.agent_mail_domain}",
                status="active",
            )
            session.add(agent)
            await session.flush()

        group = await session.scalar(select(ChannelGroup).where(ChannelGroup.user_id == user.id).limit(1))
        if group is None:
            group = ChannelGroup(id="grp_work", user_id=user.id, name="Workspace", sort_order=0)
            session.add(group)
            await session.flush()

        everything = await session.scalar(select(Channel).where(Channel.agent_id == agent.id, Channel.is_everything_feed.is_(True)))
        if everything is None:
            session.add(Channel(id="chn_everything", agent_id=agent.id, group_id=None, name="Everything", is_everything_feed=True))

        general = await session.scalar(select(Channel).where(Channel.agent_id == agent.id, Channel.name == "general"))
        if general is None:
            session.add(Channel(id="chn_general", agent_id=agent.id, group_id=group.id, name="general", topic_instructions="Main workspace channel."))

        existing_rules = await session.scalar(select(PermissionRule).where(PermissionRule.user_id == user.id).limit(1))
        if existing_rules is None:
            defaults = [
                ("read_mail", "auto", "Read emails, summaries, and triage"),
                ("read_calendar", "auto", "Inspect calendar events and availability"),
                ("memory_write", "auto", "Store preferences and agent scratchpad notes"),
                ("send_email", "ask", "Always preview recipients and body before sending"),
                ("send_message", "ask", "Preview message target before sending"),
                ("publish_post", "ask", "Confirm public posts"),
                ("payment_checkout", "ask", "Confirm payments or purchases"),
                ("calendar_external_edit", "ask", "Confirm modifying events with external attendees"),
                ("vault_new_domain", "ask", "Confirm before injecting vault credentials on a new domain"),
                ("phone_call", "ask", "Always approve AI-disclosed phone calls"),
                ("local_exec", "explicit", "Run local bridge commands only when explicitly requested"),
                ("bank_transfer", "blocked", "Immutable hard off-limits block"),
            ]
            for action, policy, cond in defaults:
                session.add(PermissionRule(user_id=user.id, agent_id=None, connector_or_action=action, policy=policy, condition_text=cond))

        await session.commit()
