from __future__ import annotations

import base64
import hashlib
import json
import os
from typing import Any

from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from ..config import Settings, get_settings


class SecretLeakageError(RuntimeError):
    pass


class VaultService:
    """
    AES-256-GCM zero-exposure credential vault.
    - Stores secrets encrypted at rest using VAULT_MASTER_KEY.
    - LLMs only see opaque handles (`vault://<label>`), never plaintext values.
    - Trusted runtime workers decrypt in memory and run leak audits before any LLM call.
    """

    def __init__(self, settings: Settings | None = None) -> None:
        self.settings = settings or get_settings()
        self._key = self._derive_key(self.settings.vault_master_key)

    @staticmethod
    def _derive_key(raw: str) -> bytes:
        clean = (raw or "").strip()
        if len(clean) == 64:
            try:
                return bytes.fromhex(clean)
            except ValueError:
                pass
        if not clean:
            clean = "mate-dev-ephemeral-key-do-not-use-in-prod"
        return hashlib.sha256(clean.encode("utf-8")).digest()

    def encrypt_secret(self, payload: dict[str, Any]) -> str:
        iv = os.urandom(12)
        plaintext = json.dumps(payload, separators=(",", ":"), sort_keys=True).encode("utf-8")
        cipher = AESGCM(self._key).encrypt(iv, plaintext, None)
        return base64.b64encode(iv + cipher).decode("ascii")

    def decrypt_secret(self, encrypted_blob: str) -> dict[str, Any]:
        raw = base64.b64decode(encrypted_blob.encode("ascii"))
        iv, ct = raw[:12], raw[12:]
        plaintext = AESGCM(self._key).decrypt(iv, ct, None)
        return json.loads(plaintext.decode("utf-8"))

    @staticmethod
    def handle_for(label: str) -> str:
        safe = "".join(ch for ch in label.strip() if ch.isalnum() or ch in ("_", "-", "."))
        return f"vault://{safe or 'secret'}"

    def assert_no_secret_leakage(self, text: str, encrypted_blobs: list[str]) -> None:
        if not text or not encrypted_blobs:
            return
        for blob in encrypted_blobs:
            try:
                data = self.decrypt_secret(blob)
            except Exception:
                continue
            for v in data.values():
                val = str(v).strip()
                if len(val) >= 4 and val in text:
                    raise SecretLeakageError("Blocked attempt to include a decrypted Vault secret in LLM context or logs.")
