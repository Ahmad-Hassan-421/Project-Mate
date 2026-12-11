from __future__ import annotations

import logging
import time
from dataclasses import dataclass
from typing import Any, Callable

import httpx

from ..config import Settings, get_settings

logger = logging.getLogger("mate.router")


@dataclass
class LlmResponse:
    text: str
    provider: str  # gemini | groq | local_fallback
    model: str
    input_tokens: int = 0
    output_tokens: int = 0
    cost_usd: float = 0.0
    failover_used: bool = False
    failover_reason: str | None = None


class BudgetExceededError(RuntimeError):
    pass


class ModelRouter:
    """
    Primary: Google Gemini (fast triage -> gemini-2.5-flash, frontier planning -> gemini-2.5-pro).
    Failover: Groq OpenAI-compatible API automatically activates on Gemini 429/5xx/timeout/key error,
    then restores Gemini automatically when cooldown expires or health checks succeed.
    """

    def __init__(
        self,
        settings: Settings | None = None,
        transport: httpx.AsyncBaseTransport | None = None,
        clock: Callable[[], float] = time.monotonic,
    ) -> None:
        self.settings = settings or get_settings()
        self.transport = transport
        self.clock = clock
        self.gemini_cooldown_until: float = 0.0
        self.last_failover_reason: str | None = None
        self.gemini_calls: int = 0
        self.groq_calls: int = 0
        self.failover_switches: int = 0

    @property
    def active_primary(self) -> str:
        if not self.settings.gemini_api_key:
            return "groq" if self.settings.groq_api_key else "local_fallback"
        if self.clock() < self.gemini_cooldown_until:
            return "groq" if self.settings.groq_api_key else "local_fallback"
        return "gemini"

    def status_snapshot(self) -> dict[str, Any]:
        now = self.clock()
        cooldown_left = max(0, int(self.gemini_cooldown_until - now))
        return {
            "primary": "gemini",
            "fallback": "groq",
            "active_provider": self.active_primary,
            "gemini_configured": bool(self.settings.gemini_api_key),
            "groq_configured": bool(self.settings.groq_api_key),
            "groq_model": self.settings.groq_model,
            "gemini_cooldown_remaining_sec": cooldown_left,
            "last_failover_reason": self.last_failover_reason,
            "gemini_calls": self.gemini_calls,
            "groq_calls": self.groq_calls,
            "failover_switches": self.failover_switches,
        }

    async def generate(
        self,
        prompt: str,
        system_prompt: str = "You are Mate, an accurate proactive assistant.",
        complexity: str = "normal",
        temperature: float = 0.2,
        max_tokens: int = 1024,
        daily_spent_usd: float = 0.0,
        secret_guard: Callable[[str], None] | None = None,
    ) -> LlmResponse:
        if secret_guard is not None:
            secret_guard(system_prompt)
            secret_guard(prompt)

        cap = self.settings.daily_usd_budget_cap
        if cap > 0 and daily_spent_usd >= cap:
            raise BudgetExceededError(f"Daily spend cap (${cap:.2f}) reached; background LLM paused.")

        now = self.clock()
        gemini_ready = bool(self.settings.gemini_api_key) and now >= self.gemini_cooldown_until
        if gemini_ready:
            gemini_model = self.settings.gemini_pro_model if complexity == "high" else self.settings.gemini_primary_model
            try:
                res = await self._call_gemini(gemini_model, system_prompt, prompt, temperature, max_tokens)
                self.gemini_calls += 1
                # Gemini restored cleanly! Clear stale failover flag
                self.gemini_cooldown_until = 0.0
                self.last_failover_reason = None
                return res
            except Exception as exc:
                reason = str(exc)[:180]
                self.last_failover_reason = reason
                self.failover_switches += 1
                # Restore back to Gemini after 90s unless Retry-After specifies otherwise
                self.gemini_cooldown_until = self.clock() + self._extract_cooldown(exc)
                logger.warning("Gemini request failed (%s); switching to Groq fallback.", reason)

        if self.settings.groq_api_key:
            try:
                res = await self._call_groq(system_prompt, prompt, temperature, max_tokens)
                self.groq_calls += 1
                res.failover_used = bool(self.settings.gemini_api_key)
                res.failover_reason = self.last_failover_reason
                return res
            except Exception as groq_exc:
                logger.warning("Groq fallback failed (%s); returning deterministic fallback.", groq_exc)
                return LlmResponse(
                    text=self._deterministic_fallback(prompt),
                    provider="local_fallback",
                    model="heuristic",
                    failover_used=True,
                    failover_reason=f"gemini={self.last_failover_reason}; groq={groq_exc}",
                )

        return LlmResponse(
            text=self._deterministic_fallback(prompt),
            provider="local_fallback",
            model="heuristic",
            failover_used=bool(self.last_failover_reason),
            failover_reason=self.last_failover_reason,
        )

    def _extract_cooldown(self, exc: Exception) -> float:
        if isinstance(exc, httpx.HTTPStatusError):
            ra = exc.response.headers.get("retry-after")
            if ra and ra.isdigit():
                return float(max(15, min(600, int(ra))))
            if exc.response.status_code == 429:
                return 90.0
            if exc.response.status_code in (401, 403):
                return 300.0
        return 60.0

    async def _call_gemini(
        self,
        model: str,
        system_prompt: str,
        prompt: str,
        temperature: float,
        max_tokens: int,
    ) -> LlmResponse:
        url = f"https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent"
        payload = {
            "system_instruction": {"parts": [{"text": system_prompt}]},
            "contents": [{"role": "user", "parts": [{"text": prompt}]}],
            "generationConfig": {"temperature": temperature, "maxOutputTokens": max_tokens},
        }
        async with httpx.AsyncClient(timeout=30.0, transport=self.transport) as client:
            resp = await client.post(
                url,
                headers={"x-goog-api-key": self.settings.gemini_api_key, "content-type": "application/json"},
                json=payload,
            )
            resp.raise_for_status()
            data = resp.json()

        candidates = data.get("candidates") or []
        parts = (((candidates[0] if candidates else {}).get("content") or {}).get("parts")) or []
        text = "\n".join(p.get("text", "") for p in parts if p.get("text")).strip()
        if not text:
            raise ValueError("Empty Gemini response")
        usage = data.get("usageMetadata") or {}
        in_tok = int(usage.get("promptTokenCount") or max(1, len(prompt) // 4))
        out_tok = int(usage.get("candidatesTokenCount") or max(1, len(text) // 4))
        rate_in, rate_out = (1.25e-6, 5.0e-6) if "pro" in model else (0.15e-6, 0.60e-6)
        cost = in_tok * rate_in + out_tok * rate_out
        return LlmResponse(text=text, provider="gemini", model=model, input_tokens=in_tok, output_tokens=out_tok, cost_usd=round(cost, 6))

    async def _call_groq(
        self,
        system_prompt: str,
        prompt: str,
        temperature: float,
        max_tokens: int,
    ) -> LlmResponse:
        base = self.settings.groq_base_url.rstrip("/")
        url = f"{base}/chat/completions"
        payload = {
            "model": self.settings.groq_model,
            "messages": [
                {"role": "system", "content": system_prompt},
                {"role": "user", "content": prompt},
            ],
            "temperature": temperature,
            "max_tokens": max_tokens,
        }
        async with httpx.AsyncClient(timeout=30.0, transport=self.transport) as client:
            resp = await client.post(
                url,
                headers={"authorization": f"Bearer {self.settings.groq_api_key}", "content-type": "application/json"},
                json=payload,
            )
            resp.raise_for_status()
            data = resp.json()

        choices = data.get("choices") or []
        text = (((choices[0] if choices else {}).get("message") or {}).get("content") or "").strip()
        if not text:
            raise ValueError("Empty Groq response")
        usage = data.get("usage") or {}
        in_tok = int(usage.get("prompt_tokens") or max(1, len(prompt) // 4))
        out_tok = int(usage.get("completion_tokens") or max(1, len(text) // 4))
        cost = in_tok * 0.59e-6 + out_tok * 0.79e-6
        return LlmResponse(
            text=text,
            provider="groq",
            model=self.settings.groq_model,
            input_tokens=in_tok,
            output_tokens=out_tok,
            cost_usd=round(cost, 6),
        )

    @staticmethod
    def _deterministic_fallback(prompt: str) -> str:
        snippet = prompt.strip().splitlines()[-1][:140] if prompt.strip() else "request"
        return f"Processed locally while cloud models are temporarily unreachable: “{snippet}”."


_router: ModelRouter | None = None


def get_model_router() -> ModelRouter:
    global _router
    if _router is None:
        _router = ModelRouter()
    return _router
