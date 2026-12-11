from __future__ import annotations

import hashlib
import math
import re
from typing import Iterable

from sqlalchemy import delete, desc, select
from sqlalchemy.ext.asyncio import AsyncSession

from ..models import Channel, Memory, Message, User

EMBEDDING_DIM = 64
_TOKEN_RE = re.compile(r"[a-z0-9_]+")


def compute_embedding(text: str) -> list[float]:
    """
    Lightweight deterministic 64-dim hybrid word + trigram hashed unit vector.
    Works with zero network latency in pgvector/SQLite without external model downloads.
    """
    vec = [0.0] * EMBEDDING_DIM
    tokens = _TOKEN_RE.findall(text.lower())
    for tok in tokens:
        idx = int.from_bytes(hashlib.blake2b(tok.encode("utf-8"), digest_size=4).digest(), "little") % EMBEDDING_DIM
        vec[idx] += 1.0
        if len(tok) >= 4:
            for i in range(len(tok) - 2):
                tri = tok[i : i + 3]
                t_idx = int.from_bytes(hashlib.blake2b(tri.encode("utf-8"), digest_size=4).digest(), "little") % EMBEDDING_DIM
                vec[t_idx] += 0.45
    norm = math.sqrt(sum(v * v for v in vec)) or 1.0
    return [round(v / norm, 5) for v in vec]


def cosine_similarity(a: Iterable[float] | None, b: Iterable[float] | None) -> float:
    if not a or not b:
        return 0.0
    va = list(a)
    vb = list(b)
    if len(va) != len(vb):
        return 0.0
    dot = sum(x * y for x, y in zip(va, vb))
    na = math.sqrt(sum(x * x for x in va)) or 1.0
    nb = math.sqrt(sum(y * y for y in vb)) or 1.0
    return dot / (na * nb)


class MemoryService:
    """
    3-Tier Memory Pipeline:
      Tier 1: Working Context (windowed recent messages of active channel)
      Tier 2: Global Shared Memory (`memories` global_fact + gated past-chat semantic search)
      Tier 3: Per-Agent Private Notes (`memories` agent_note scratchpad)
    """

    async def remember_fact(
        self,
        session: AsyncSession,
        user_id: str,
        content: str,
        source_ref: str = "explicit",
        agent_id: str | None = None,
        scope: str = "global_fact",
    ) -> Memory:
        clean = content.strip()
        emb = compute_embedding(clean)
        row = Memory(
            user_id=user_id,
            agent_id=agent_id if scope == "agent_note" else None,
            scope=scope,
            content=clean,
            source_ref=source_ref,
            embedding=emb,
        )
        session.add(row)
        await session.flush()
        return row

    async def forget(self, session: AsyncSession, user_id: str, query_or_id: str) -> int:
        q = query_or_id.strip()
        if not q:
            return 0
        exact = await session.scalar(select(Memory).where(Memory.user_id == user_id, Memory.id == q))
        if exact is not None:
            await session.delete(exact)
            return 1
        rows = (await session.scalars(select(Memory).where(Memory.user_id == user_id))).all()
        deleted = 0
        ql = q.lower()
        for r in rows:
            if ql in r.content.lower():
                await session.delete(r)
                deleted += 1
        return deleted

    async def reset_memory(self, session: AsyncSession, user_id: str, scope: str, agent_id: str | None = None) -> int:
        if scope == "agent" and agent_id:
            res = await session.execute(delete(Memory).where(Memory.user_id == user_id, Memory.agent_id == agent_id))
            return res.rowcount or 0
        res = await session.execute(delete(Memory).where(Memory.user_id == user_id, Memory.scope == "global_fact"))
        return res.rowcount or 0

    async def assemble_context(
        self,
        session: AsyncSession,
        user: User,
        agent_id: str,
        channel_id: str,
        query: str,
        top_k: int = 5,
    ) -> dict[str, list[str]]:
        q_emb = compute_embedding(query)

        # Tier 1: Working context (last 12 messages in current channel)
        recent_msgs = (
            await session.scalars(
                select(Message).where(Message.channel_id == channel_id).order_by(desc(Message.created_at)).limit(12)
            )
        ).all()
        working = [f"{m.role}: {m.content[:350]}" for m in reversed(recent_msgs)]

        # Tier 2a: Global shared memories (shared across all channels of the user)
        global_rows = (
            await session.scalars(select(Memory).where(Memory.user_id == user.id, Memory.scope == "global_fact"))
        ).all()
        scored_global = sorted(
            global_rows,
            key=lambda m: cosine_similarity(q_emb, m.embedding) + (0.25 if any(w in m.content.lower() for w in query.lower().split() if len(w) > 3) else 0.0),
            reverse=True,
        )
        global_facts = [m.content for m in scored_global[:top_k]]

        # Tier 2b: Optional searchable past chats across other channels (strictly gated by user.search_chats_enabled!)
        cross_chat_hits: list[str] = []
        if user.search_chats_enabled and query.strip():
            other_msgs = (
                await session.scalars(
                    select(Message)
                    .join(Channel, Message.channel_id == Channel.id)
                    .where(Channel.id != channel_id)
                    .order_by(desc(Message.created_at))
                    .limit(120)
                )
            ).all()
            ranked_chats = sorted(
                other_msgs,
                key=lambda m: cosine_similarity(q_emb, m.embedding or compute_embedding(m.content)),
                reverse=True,
            )
            for msg in ranked_chats[:3]:
                if cosine_similarity(q_emb, msg.embedding or compute_embedding(msg.content)) >= 0.15:
                    cross_chat_hits.append(f"[past chat] {msg.content[:240]}")

        # Tier 3: Per-agent private scratchpad notes
        notes_rows = (
            await session.scalars(
                select(Memory).where(Memory.user_id == user.id, Memory.agent_id == agent_id, Memory.scope == "agent_note")
            )
        ).all()
        agent_notes = [n.content for n in notes_rows[:6]]

        return {
            "working_context": working,
            "global_memories": global_facts,
            "past_chat_hits": cross_chat_hits,
            "agent_notes": agent_notes,
        }
