# Mate Agent v2.0 (Dot-Class Mobile Release)

Mate Agent `v2.0.0` (`versionCode = 30`, `minSdk 26`, `targetSdk 34`) evolves Mate into an offline-first, Dot-class mobile AI assistant powered by **Auton 2.0**, **3-Layer Vectorized Memory**, **Resumable DAG Workflows**, **4-Tier Autonomy & Audit**, **Proactive Missions**, and an **Opt-In Zero-Trust Network & MCP Bridge**.

## Core Capabilities

- **Auton 2.0 Hybrid Reasoner (`:engine:tools`):** Fast deterministic Tier-1 Reflex routing (<100ms) paired with a bounded Tier-2 ReAct deliberative loop (`maxSteps = 8`, duplicate-call detection, malformed-JSON self-repair) and pluggable local SLM / heuristic fallback (`OnDeviceSlmProvider`).
- **Capability-First Unified Tool Registry:** Prefers native Android APIs (`DeviceControlExecutor`, `CallScreeningService`, `AlarmManager`, `NotificationListener` `RemoteInput`, `Intent`) before Accessibility / ML Kit OCR screen automation (`MateControls`).
- **3-Layer On-Device Memory & Commitments (`MateTasksStore` v2+):**
  - Layer 1: `WorkingContextStore` (thread context, last 5 observations, pronoun/coreference resolution).
  - Layer 2: `MemoryChunkEntity` + `LocalVectorIndex` (hybrid Cosine + Recency + Importance scoring with zero-binary TF-IDF/char n-gram embeddings) + `MemoryConsolidator`.
  - Layer 3: `EntityNodeEntity` + `CommitmentEntity` + `CommitmentExtractor`.
- **Resumable DAG Workflow Engine & Subagents (`MateTasksStore` v3+):** Persistent `TaskGraphEntity` / `TaskNodeEntity` graphs (`maxNodes = 40`, topological cycle detection, `IF/ELSE` branching, parallel non-UI siblings, `ForegroundUiMutex`, crash/unlock resume) with `CommSubagent`, `ScreenSubagent`, and `KnowledgeSubagent`.
- **4-Tier Autonomy Policy & Audit Trail (`MateTasksStore` v4+):** Enforces `T0`–`T3` risk tiers, granular scoped `TrustRuleEntity` grants, non-blocking `ApprovalRequestEntity` queue + actionable notifications, and reversible `AuditEventEntity` undo.
- **Proactive Missions & Briefings (`MateTasksStore` v5+):** Standing `MissionEntity` goals, unified `ContextTriggerBus`, `AttentionBudgetManager` (Quiet Hours + cooldowns + hourly caps), Morning/Evening/Quiet-Hours `PulseBriefingEntity` digests, and `ProactiveSuggestionEngine`.
- **Opt-In Zero-Trust Network & MCP Bridge:** `NetworkPolicyGate` defaults to `OFFLINE_ONLY`, enforces Privacy Mode as an unconditional kill-switch, scrubs PII (`OutboundPayloadSanitizer`), supports `LOCAL_LAN_ONLY` and `ALLOWLISTED_CONNECTORS`, OpenAI-compatible `RemoteLlmProvider`, and dynamic `McpConnectorClient` tools.
- **Dot-Class 3-Destination Mobile UX:** Dark-theme-first Compose shell with **Pulse** (animated `MatePresenceOrb`, pinned briefings, inline approvals, multimodal composer), **Missions** (standing missions, schedules, routines, commitments), and **Mind** (Memory, Quiet Guard, Tools & Privacy).
- **Low-RAM Discipline & v3.0 Seams:** `ResourceGovernor` evicts heavy weights under low-RAM/thermal pressure, and `V3ExpansionBindings` provides no-op `v3.0` sync/compute interfaces on `uuid`/`updatedAt`/`originDeviceId`-ready Room schemas.

See [BUILD_AND_RUN.md](BUILD_AND_RUN.md) and [CHANGELOG_v2.0.md](CHANGELOG_v2.0.md).
