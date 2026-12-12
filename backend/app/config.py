from __future__ import annotations

import json
import os
from functools import lru_cache
from pathlib import Path
from typing import Any
from urllib.parse import parse_qsl, urlencode, urlparse, urlunparse

from dotenv import dotenv_values
from pydantic import Field
from pydantic_settings import BaseSettings, SettingsConfigDict


def _find_env_file() -> str | None:
    resolved = Path(__file__).resolve()
    candidates = [Path.cwd() / ".env", *(parent / ".env" for parent in resolved.parents)]
    for candidate in candidates:
        if candidate.is_file():
            return str(candidate)
    return None


def _clean_secret(val: str | None) -> str:
    if not val:
        return ""
    s = val.strip()
    if len(s) >= 2 and s[0] == s[-1] and s[0] in ('"', "'"):
        s = s[1:-1].strip()
    if s.startswith("your_") or "placeholder" in s.lower():
        return ""
    return s


def normalize_database_url(raw: str) -> str:
    url = _clean_secret(raw)
    if not url:
        return "sqlite+aiosqlite:///./mate_agent.db"
    if url.startswith("postgres://"):
        url = "postgresql+asyncpg://" + url[len("postgres://"):]
    elif url.startswith("postgresql://"):
        url = "postgresql+asyncpg://" + url[len("postgresql://"):]
    elif url.startswith("sqlite:///"):
        return "sqlite+aiosqlite://" + url[len("sqlite://"):]

    if url.startswith("postgresql+asyncpg://"):
        parsed = urlparse(url)
        query = dict(parse_qsl(parsed.query, keep_blank_values=True))
        # asyncpg uses ssl=require rather than libpq's sslmode / pgbouncer flags
        ssl_val = query.pop("ssl", None)
        sslmode = query.pop("sslmode", None)
        if ssl_val:
            clean_query = {"ssl": ssl_val}
        elif sslmode and sslmode != "disable":
            clean_query = {"ssl": "require"}
        else:
            clean_query = {}
        url = urlunparse(parsed._replace(query=urlencode(clean_query)))
    return url


class Settings(BaseSettings):
    model_config = SettingsConfigDict(extra="ignore")

    gemini_api_key: str = ""
    gemini_primary_model: str = "gemini-2.5-flash"
    gemini_pro_model: str = "gemini-2.5-pro"

    groq_api_key: str = ""
    groq_base_url: str = "https://api.groq.com/openai/v1"
    groq_model: str = "llama-3.3-70b-versatile"

    database_url: str = ""
    redis_url: str = ""
    upstash_redis_rest_token: str = ""

    vault_master_key: str = ""
    jwt_secret: str = "dev-only-jwt-secret-change-me"
    owner_email: str = "owner@localhost"
    daily_usd_budget_cap: float = 5.0

    s3_endpoint: str = ""
    s3_bucket: str = ""
    s3_access_key_id: str = ""
    s3_secret_access_key: str = ""

    google_client_id: str = ""
    google_client_secret: str = ""
    google_redirect_uri: str = ""
    inbound_mail_webhook_secret: str = ""
    github_token: str = ""

    sandbox_mode: str = "e2b"
    e2b_api_key: str = ""
    novnc_shared_secret: str = ""

    fcm_service_account_json: str = ""
    cors_origins: str = "*"
    bridge_token: str = ""
    agent_mail_domain: str = "agent.yourdomain.com"

    @property
    def async_database_url(self) -> str:
        return normalize_database_url(self.database_url)

    def load_fcm_service_account(self) -> dict[str, Any] | None:
        raw = _clean_secret(self.fcm_service_account_json)
        if not raw:
            return None
        if raw.startswith("{"):
            try:
                return json.loads(raw)
            except Exception:
                return None
        path = Path(raw)
        if not path.is_absolute():
            parents = Path(__file__).resolve().parents
            root = parents[2] if len(parents) > 2 else parents[-1]
            path = root / raw
        if path.is_file():
            try:
                return json.loads(path.read_text(encoding="utf-8"))
            except Exception:
                return None
        return None


@lru_cache(maxsize=1)
def get_settings() -> Settings:
    env_file = _find_env_file()
    raw_map: dict[str, Any] = {}
    if env_file:
        for k, v in dotenv_values(env_file).items():
            if k and v is not None:
                raw_map[k.lower()] = _clean_secret(v)
    for k, v in os.environ.items():
        raw_map[k.lower()] = _clean_secret(v)

    valid_fields = set(Settings.model_fields.keys())
    filtered = {k: v for k, v in raw_map.items() if k in valid_fields and v != ""}
    return Settings(**filtered)
