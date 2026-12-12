from __future__ import annotations

import json
from datetime import datetime, timezone

import pytest
import pytest_asyncio
from httpx import ASGITransport, AsyncClient
from sqlalchemy import select

from app.config import Settings, get_settings
from app.database import get_session_factory, init_db, reset_engine
from app.llm.router import LlmResponse, ModelRouter
from app.models import Agent, Approval, AuditLog, Channel, Memory, Task, User
from app.services.artifacts import ArtifactService
from app.services.connectors import ConnectorHubService
from app.services.memory import MemoryService
from app.services.orchestrator import AgentOrchestrator
from app.services.policy import PolicyEngine
from app.services.proactive import ProactiveSchedulerService
from app.services.sandbox import SandboxManager
from app.services.slash_commands import SlashCommandHandler, autocomplete_commands
from app.services.vault import SecretLeakageError, VaultService


@pytest_asyncio.fixture
async def db_session(tmp_path, monkeypatch):
    db_path = tmp_path / "test_mate.db"
    monkeypatch.setenv("DATABASE_URL", f"sqlite+aiosqlite:///{db_path}")
    monkeypatch.setenv("VAULT_MASTER_KEY", "0123456789abcdef" * 4)
    monkeypatch.setenv("OWNER_EMAIL", "owner@mate.local")
    get_settings.cache_clear()
    reset_engine()
    await init_db()
    factory = get_session_factory()
    async with factory() as session:
        yield session
    reset_engine()


@pytest.mark.asyncio
async def test_gemini_primary_groq_failover_and_auto_restore(monkeypatch):
    monkeypatch.setenv("GEMINI_API_KEY", "fake-gem-key")
    monkeypatch.setenv("GROQ_API_KEY", "fake-groq-key")
    router = ModelRouter(
        Settings(
            gemini_api_key="fake-gem-key",
            groq_api_key="fake-groq-key",
        )
    )

    state = {"gemini_down": True}

    async def mock_gemini(model, system_prompt, prompt, temperature, max_tokens):
        if state["gemini_down"]:
            raise RuntimeError("429 quota exceeded")
        return LlmResponse(text="Gemini recovered response", provider="gemini", model=model, input_tokens=15, output_tokens=25, cost_usd=0.0001)

    async def mock_groq(system_prompt, prompt, temperature, max_tokens):
        return LlmResponse(text="Groq failover response", provider="groq", model="llama-3.3-70b-versatile", input_tokens=12, output_tokens=20, cost_usd=0.0001)

    monkeypatch.setattr(router, "_call_gemini", mock_gemini)
    monkeypatch.setattr(router, "_call_groq", mock_groq)

    # 1. Gemini fails -> seamlessly switches to Groq
    resp1 = await router.generate("Hello")
    assert resp1.provider == "groq"
    assert resp1.failover_used is True
    assert resp1.text == "Groq failover response"
    assert router.status_snapshot()["active_provider"] == "groq"

    # 2. Simulate cooldown elapsed & Gemini recovered -> auto-restores Gemini
    state["gemini_down"] = False
    router.gemini_cooldown_until = 0.0
    resp2 = await router.generate("Hello again")
    assert resp2.provider == "gemini"
    assert resp2.failover_used is False
    assert router.status_snapshot()["active_provider"] == "gemini"


@pytest.mark.asyncio
async def test_3tier_memory_and_search_chats_isolation(db_session):
    mem_svc = MemoryService()
    user = await db_session.get(User, "usr_owner")
    agent = await db_session.get(Agent, "agt_primary")
    finance = Channel(id="chn_fin", agent_id=agent.id, name="finance", topic_instructions="Finance")
    coding = Channel(id="chn_code", agent_id=agent.id, name="coding", topic_instructions="Coding")
    db_session.add_all([finance, coding])
    await db_session.flush()

    await mem_svc.remember_fact(db_session, user.id, "Prefer Python FastAPI over Flask", source_ref="channel:finance", scope="global_fact")
    await mem_svc.remember_fact(db_session, user.id, "Quiet sprint milestone note", source_ref="agent_notes", agent_id=agent.id, scope="agent_note")

    # Add a chat message in finance channel
    from app.models import Message
    db_session.add(Message(id="m_fin1", channel_id=finance.id, role="user", content="Monthly invoice budget is 900 dollars"))
    await db_session.flush()

    # Toggle ON cross-chat search
    user.search_chats_enabled = True
    ctx_on = await mem_svc.assemble_context(db_session, user, agent.id, coding.id, "FastAPI invoice budget")
    assert len(ctx_on["global_memories"]) >= 1
    assert any("FastAPI" in m for m in ctx_on["global_memories"])
    assert len(ctx_on["past_chat_hits"]) >= 1

    # Toggle OFF cross-chat search -> isolated cleanly!
    user.search_chats_enabled = False
    ctx_off = await mem_svc.assemble_context(db_session, user, agent.id, coding.id, "FastAPI invoice budget")
    assert ctx_off["past_chat_hits"] == []


@pytest.mark.asyncio
async def test_non_blocking_dag_human_done_lock_and_hard_blocklist(db_session):
    orch = AgentOrchestrator()
    user = await db_session.get(User, "usr_owner")
    agent = await db_session.get(Agent, "agt_primary")
    channel = await db_session.get(Channel, "chn_general")

    # Two independent parts: send email (requires approval) AND prepare a brief (runs immediately)
    task = await orch.create_and_execute_task(
        db_session,
        user,
        agent,
        channel,
        "Send email to boss@company.com: Weekly update and Prepare a brief on Q3 milestones",
    )
    subtasks = list(task.subtasks_json or [])
    assert task.status == "waiting_on_user"
    assert subtasks[0]["status"] == "waiting_on_user"  # blocked waiting on approval
    assert subtasks[1]["status"] == "completed"        # independent brief finished without blocking!

    # Pending approval exists with exact preview
    approval = await db_session.get(Approval, subtasks[0]["approval_id"])
    assert approval is not None and approval.status == "pending"

    # Approve -> resumes DAG -> moves to suggested_done (NEVER auto-done!)
    await orch.resolve_approval(db_session, user, approval.id, "approved")
    await db_session.refresh(task)
    assert task.status == "suggested_done"
    assert task.completed_by_user_at is None

    # Only human completion marks it done!
    await orch.complete_task_by_human(db_session, task.id)
    await db_session.refresh(task)
    assert task.status == "done"
    assert task.completed_by_user_at is not None

    # Hard Off-Limits Blocklist rejects wire/bank transfers unconditionally
    blocked_task = await orch.create_and_execute_task(
        db_session, user, agent, channel, "Execute wire transfer of 5000 USD to account 9981"
    )
    blocked_subs = list(blocked_task.subtasks_json or [])
    assert blocked_subs[0]["status"] == "failed"
    assert "Hard Off-Limits" in blocked_subs[0]["result"]


@pytest.mark.asyncio
async def test_zero_exposure_vault_and_live_takeover(db_session):
    vault = VaultService(Settings(vault_master_key="0123456789abcdef" * 4))
    sandbox = SandboxManager()
    user = await db_session.get(User, "usr_owner")
    agent = await db_session.get(Agent, "agt_primary")

    raw_pw = "SuperSecretPassword#987"
    brw = sandbox.start_browse(agent.id, "https://github.com/login", "Login to dashboard")
    assert brw.status == "waiting_human_takeover"

    sandbox.take_over(brw.session_id)
    assert brw.control_owner == "human"

    await sandbox.release_done(
        db_session,
        vault,
        user.id,
        brw.session_id,
        save_vault_label="github_login",
        secret_payload={"username": "ali", "password": raw_pw},
        domain="github.com",
    )
    assert brw.status == "agent_resumed"

    fill_res = await sandbox.browser_fill_secret(
        db_session,
        vault,
        user.id,
        agent.id,
        session_id=brw.session_id,
        selector="input[type=password]",
        secret_handle="vault://github_login",
        current_domain="github.com",
    )
    assert fill_res["status"] == "filled"
    assert raw_pw not in json.dumps(fill_res)

    # Leakage guard catches any attempt to surface encrypted/decrypted secret text
    from app.models import VaultSecret
    sec = (await db_session.execute(select(VaultSecret))).scalar_one()
    with pytest.raises(SecretLeakageError):
        vault.assert_no_secret_leakage(f"Leaked: {raw_pw}", [sec.encrypted_blob])

    # Domain mismatch requires new-domain confirmation
    new_dom = await sandbox.browser_fill_secret(
        db_session,
        vault,
        user.id,
        agent.id,
        session_id=brw.session_id,
        selector="input[type=password]",
        secret_handle="vault://github_login",
        current_domain="evil-phish.example",
    )
    assert new_dom["status"] == "confirm_new_domain"


@pytest.mark.asyncio
async def test_inbound_mail_whitelist_quiet_hours_and_artifacts(db_session):
    orch = AgentOrchestrator()
    proactive = ProactiveSchedulerService()
    conn = ConnectorHubService()
    arts = ArtifactService()

    user = await db_session.get(User, "usr_owner")
    agent = await db_session.get(Agent, "agt_primary")
    ev = await db_session.get(Channel, "chn_everything")

    # Unknown sender rejected cleanly
    rejected = await conn.process_inbound_mail(
        db_session, user, agent, ev, orch, proactive,
        sender_email="stranger@spam.com",
        recipient_handle=agent.inbound_email_handle,
        subject="Invoice",
        body_text="Pay me",
        spf_pass=True,
        dkim_pass=True,
    )
    assert rejected["accepted"] is False

    # Whitelisted owner sender with valid SPF/DKIM accepted
    user.quiet_hours_json = {"enabled": True, "start": "00:00", "end": "23:59"}
    accepted = await conn.process_inbound_mail(
        db_session, user, agent, ev, orch, proactive,
        sender_email=user.email,
        recipient_handle=agent.inbound_email_handle,
        subject="Forwarded Airline Receipt",
        body_text="Total 420 USD flight confirmation",
        spf_pass=True,
        dkim_pass=True,
    )
    assert accepted["accepted"] is True
    assert accepted["quiet_hours_deferred"] is True

    # Morning brief suppressed when automated during quiet hours, allowed when manual
    suppressed = await proactive.generate_morning_brief(db_session, user, agent, ev, manual=False)
    assert suppressed["status"] == "suppressed_quiet_hours"
    manual_brief = await proactive.generate_morning_brief(db_session, user, agent, ev, manual=True)
    assert manual_brief["status"] == "sent"

    # Artifact citation grounding & preserving user edits on agent revision
    art = await arts.create_or_update(
        db_session,
        task_id=None,
        channel_id=ev.id,
        title="Weekly Expenses",
        artifact_type="brief",
        content="# Expenses\n- Flight: $420 [1]",
        citations=[{"source": "inbound_mail", "id": accepted["email_id"], "excerpt": "Total 420 USD"}],
        actor="agent",
    )
    await arts.user_edit(db_session, art.id, content="# Expenses\n- Flight: $420 [1]\n- Human Note: Approved by Manager")
    revised = await arts.create_or_update(
        db_session,
        task_id=None,
        channel_id=ev.id,
        title="Weekly Expenses",
        artifact_type="brief",
        content="# Expenses\n- Flight: $420 [1]\n- Hotel: $180",
        citations=[{"source": "inbound_mail", "id": accepted["email_id"], "excerpt": "Total 420 USD"}],
        actor="agent",
        artifact_id=art.id,
    )
    assert "Human Note: Approved by Manager" in revised.content_md_or_json
    assert revised.version == 3


@pytest.mark.asyncio
async def test_slash_commands_and_fastapi_endpoints(db_session):
    assert len(autocomplete_commands("/tas")) >= 2
    handler = SlashCommandHandler()
    user = await db_session.get(User, "usr_owner")
    agent = await db_session.get(Agent, "agt_primary")
    channel = await db_session.get(Channel, "chn_general")

    res = await handler.try_execute(db_session, user, agent, channel, "/status")
    assert res.handled is True
    assert "Active tasks" in res.reply

    # Also test FastAPI HTTP endpoints via ASGITransport
    from app.main import app
    async with AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as client:
        h = await client.get("/healthz")
        assert h.status_code == 200
        assert h.json()["status"] == "ok"
        assert (await client.head("/healthz")).status_code == 200
        assert (await client.get("/")).status_code == 200
        assert (await client.head("/")).status_code == 200

        ws = await client.get("/api/workspace")
        assert ws.status_code == 200
        assert len(ws.json()["agents"]) >= 1


def test_cli_and_sandbox_worker_smoke():
    import importlib.util
    from pathlib import Path

    root = Path(__file__).resolve().parents[2]
    cli_spec = importlib.util.spec_from_file_location("agent_cli", str(root / "cli" / "agent_cli.py"))
    assert cli_spec and cli_spec.loader
    cli_mod = importlib.util.module_from_spec(cli_spec)
    cli_spec.loader.exec_module(cli_mod)
    assert hasattr(cli_mod, "MateTuiApp")
    assert hasattr(cli_mod, "run_local_bridge")

    sbx_spec = importlib.util.spec_from_file_location("sandbox_worker", str(root / "sandbox" / "worker.py"))
    assert sbx_spec and sbx_spec.loader
    sbx_mod = importlib.util.module_from_spec(sbx_spec)
    sbx_spec.loader.exec_module(sbx_mod)
    assert sbx_mod.healthz()["status"] == "ok"


def test_supabase_pooler_url_normalization():
    from app.config import normalize_database_url
    raw = "postgresql://postgres.abc:secret@aws-0-ap-south-1.pooler.supabase.com:6543/postgres?pgbouncer=true&sslmode=require&channel_binding=require"
    norm = normalize_database_url(raw)
    assert norm.startswith("postgresql+asyncpg://")
    assert "pgbouncer" not in norm
    assert "channel_binding" not in norm
    assert "ssl=require" in norm


def test_config_shallow_container_path_and_fcm_json(monkeypatch):
    from pathlib import Path
    from app import config as cfg_mod

    # Simulate Docker container depth (/app/app/config.py -> only 3 parents) without IndexError
    monkeypatch.setattr(cfg_mod, "__file__", "/app/app/config.py")
    _ = cfg_mod._find_env_file()
    s = cfg_mod.Settings(fcm_service_account_json='{"type":"service_account","project_id":"demo-fcm"}')
    parsed = s.load_fcm_service_account()
    assert parsed is not None and parsed["project_id"] == "demo-fcm"
