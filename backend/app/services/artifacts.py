from __future__ import annotations

import uuid
from datetime import datetime, timezone
from typing import Any

from sqlalchemy import desc, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Artifact


class ArtifactService:
    """Versioned Make Studio with citation grounding and human-edit preservation."""

    async def list_artifacts(self, session: AsyncSession, channel_id: str | None = None) -> list[Artifact]:
        stmt = select(Artifact).order_by(desc(Artifact.updated_at))
        if channel_id:
            stmt = stmt.where(Artifact.channel_id == channel_id)
        return list((await session.execute(stmt)).scalars().all())

    async def create_or_update(
        self,
        session: AsyncSession,
        *,
        task_id: str | None,
        channel_id: str | None,
        title: str,
        artifact_type: str,
        content: str,
        citations: list[dict[str, Any]] | None = None,
        actor: str = "agent",
        artifact_id: str | None = None,
    ) -> Artifact:
        validated_citations = self._normalize_citations(citations or [])
        now = datetime.now(timezone.utc)

        if artifact_id:
            existing = await session.get(Artifact, artifact_id)
            if existing:
                return await self._update_existing(
                    session,
                    existing,
                    title=title,
                    content=content,
                    citations=validated_citations,
                    actor=actor,
                    now=now,
                )

        art = Artifact(
            id=f"art_{uuid.uuid4().hex[:8]}",
            task_id=task_id,
            channel_id=channel_id or "chn_general",
            title=title,
            type=artifact_type,
            content_md_or_json=content,
            citations_json=validated_citations,
            version=1,
            versions_history_json=[
                {
                    "version": 1,
                    "actor": actor,
                    "title": title,
                    "content": content,
                    "citations": validated_citations,
                    "updated_at": now.isoformat(),
                }
            ],
            last_edited_by=actor,
            updated_at=now,
        )
        session.add(art)
        await session.flush()
        return art

    async def user_edit(
        self,
        session: AsyncSession,
        artifact_id: str,
        *,
        content: str,
        title: str | None = None,
    ) -> Artifact | None:
        art = await session.get(Artifact, artifact_id)
        if not art:
            return None
        citations = list(art.citations_json or [])
        return await self._update_existing(
            session,
            art,
            title=title or art.title,
            content=content,
            citations=citations,
            actor="user",
            now=datetime.now(timezone.utc),
        )

    async def _update_existing(
        self,
        session: AsyncSession,
        art: Artifact,
        *,
        title: str,
        content: str,
        citations: list[dict[str, Any]],
        actor: str,
        now: datetime,
    ) -> Artifact:
        history: list[dict[str, Any]] = list(art.versions_history_json or [])
        merged_content = content
        if actor == "agent" and art.last_edited_by == "user":
            merged_content = self._merge_preserving_user_edits(art.content_md_or_json, content)

        new_version = art.version + 1
        history.append(
            {
                "version": new_version,
                "actor": actor,
                "title": title,
                "content": merged_content,
                "citations": citations,
                "updated_at": now.isoformat(),
            }
        )
        art.title = title
        art.content_md_or_json = merged_content
        art.citations_json = citations
        art.version = new_version
        art.versions_history_json = history
        art.last_edited_by = actor
        art.updated_at = now
        await session.flush()
        return art

    @staticmethod
    def _merge_preserving_user_edits(user_content: str, agent_content: str) -> str:
        user_lines = [line for line in user_content.splitlines() if line.strip()]
        agent_set = {line.strip() for line in agent_content.splitlines() if line.strip()}
        preserved_user_notes = [line for line in user_lines if line.strip() not in agent_set]
        if not preserved_user_notes:
            return agent_content
        preserved_block = "\n".join(preserved_user_notes)
        return f"{agent_content.rstrip()}\n\n### Preserved User Edits\n{preserved_block}"

    @staticmethod
    def _normalize_citations(citations: list[dict[str, Any]]) -> list[dict[str, str]]:
        normalized: list[dict[str, str]] = []
        for idx, item in enumerate(citations, start=1):
            normalized.append(
                {
                    "ref": f"[{idx}]",
                    "source": str(item.get("source") or "source"),
                    "id": str(item.get("id") or f"src_{idx}"),
                    "excerpt": str(item.get("excerpt") or ""),
                    "url": str(item.get("url") or ""),
                }
            )
        return normalized
