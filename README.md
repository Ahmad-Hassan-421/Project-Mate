# Mate Agent 2.1

Mate Agent `2.1.0` (build `32`, Android API `26+`, target API `34`) is an offline-first Android assistant. Pulse handles chat and voice, Missions manages scheduled work, and Mind manages memory, Quiet Guard, tools and privacy.

## Core Capabilities

- **Auton hybrid reasoner (`:engine:tools`)** uses deterministic shortcuts and a bounded reasoning loop for local actions. English, Urdu and Roman Urdu command phrases use the same routing as typed commands.
- **Gemini Brain** is opt-in through Mind → Tools & Privacy. When local interpretation needs help, Gemini can suggest a structured command for local review. Privacy Mode and Offline Mode block provider requests. See the [Gemini architecture](docs/GEMINI_BRAIN_ARCHITECTURE.md).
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
- **Resource management and backup** use optional quantized embedding tables and a hybrid fallback. Room schema v9 (`MateTasksStore`) adds durable dispatch, scheduling, restore state, command habits, finance, checklist and automation rules. Encrypted Brain Backup supports a preview and selective restore. Companion sync and remote compute are planned.

See the [build guide](BUILD_AND_RUN.md), [changelog](CHANGELOG_v2.0.md) and [verification report](docs/FINAL_VERIFICATION_REPORT.md).
