# Changelog — Mate Agent `v2.0.0` (Build 30)

## Highlights (Upgraded from `v0.9.6` Build 23)

- **Audit Fix #1 — Opt-In Zero-Trust Network Layer & MCP Bridge (Phase 6):**
  - Added `INTERNET` permission gated exclusively through `NetworkPolicyGate` (`OFFLINE_ONLY` by default, `LOCAL_LAN_ONLY`, `ALLOWLISTED_CONNECTORS`), Privacy Mode kill-switch, `OutboundPayloadSanitizer`, `RemoteLlmProvider`, and `McpConnectorClient`.
  - Removed obsolete `OptionalCloudGateway.kt`.
- **Audit Fix #2 — Auton 2.0 Hybrid Reasoner (Phase 1):**
  - Added `:engine:tools` module with `AutonReasonerV2` (Tier-1 Reflex fast-path + Tier-2 `AutonReActEngine` with `maxSteps = 8`, duplicate-call guard, JSON self-repair), `LocalLlmEngine`, `HeuristicFallbackProvider`, and `OnDeviceSlmProvider`.
- **Audit Fix #3 — Capability-First Unified Tool Registry (Phase 1):**
  - Wrapped all Mate capabilities into `AgentTool` contracts in `ToolRegistry` ordered by `ExecutionLayer` (`NATIVE_API` -> `INTENT_OR_PROVIDER` -> `NOTIFICATION_ACTION` -> `ACCESSIBILITY_UI_FALLBACK`).
- **Audit Fix #4 — Dot-Class 3-Destination Mobile UX (Phase 7):**
  - Replaced legacy 4-tab layout (`Chat / Schedule / Banned / More`) and `TasksScreen.kt` with Dark-Theme-First **Pulse**, **Missions**, and **Mind** destinations, animated `MatePresenceOrb`, inline approval cards, and `DotExperienceUiTest`.
- **Audit Fix #5 — Persistent DAG Workflow Engine & Subagents (Phase 3):**
  - Replaced hardcoded 10-step linear `runCompoundSteps` with `DagExecutionEngine` (`maxNodes = 40`, topological cycle detection, `IF/ELSE` branching, parallel sibling execution, `ForegroundUiMutex`, crash/unlock recovery) and `CommSubagent`, `ScreenSubagent`, `KnowledgeSubagent` (`MateTasksStore` `v3`).
- **Audit Fix #6 — 4-Tier Autonomy Policy, Approval Queue & Audit Trail (Phase 4):**
  - Replaced coarse `fastCommunication` toggle & binary confirmation with `AutonomyPolicyEngine` (`T0`–`T3`), granular `TrustRuleEntity` rules (auto-migrating legacy `fastCommunication`), non-blocking `ApprovalRequestEntity` + `ApprovalActionReceiver`, and reversible `AuditEventEntity` undo (`MateTasksStore` `v4`).
- **Audit Fix #7 — 3-Layer Vectorized Memory & Commitment Engine (Phase 2):**
  - Added `WorkingContextStore`, `HybridTfIdfEmbeddingProvider`, `LocalVectorIndex`, `MemoryChunkEntity`, `EntityNodeEntity`, `CommitmentEntity`, `CommitmentExtractor`, and `MemoryConsolidator` (`MateTasksStore` `v2`).
- **Proactive Missions, Triggers & Briefings (Phase 5):**
  - Added `MissionEntity`, `PulseBriefingEntity`, unified `ContextTriggerBus`, `AttentionBudgetManager`, and `ProactiveSuggestionEngine` (`MateTasksStore` `v5`), consolidating redundant unlock receivers.
- **Low-RAM Hardening & v3.0 Seams (Phase 8):**
  - Added `ResourceGovernor` for RAM/battery/thermal discipline, `onDestroy` coroutine scope cleanup on background services, and no-op `V3ExpansionBindings` (`DeviceSyncTransport`, `RemoteComputeDelegate`, `CrossDeviceToolProxy`).
