# Mate Agent changelog

## Unreleased (post 2.1.0 review pass)

Full findings list: [docs/REVIEW_FINDINGS_2026-12.md](docs/REVIEW_FINDINGS_2026-12.md).

- **Fixed:** timed Do Not Disturb and Focus Mode now switch back automatically (precise alarm, app start, boot, unlock and the 15-minute sweep). Previously the restore time was stored but never used. The saved prior filter is no longer overwritten by a second enable, and a filter the user changed meanwhile is left alone.
- **Fixed:** start-up recovery steps are isolated, so one failing step can no longer crash the app on every launch or skip the remaining recovery.
- **Fixed:** Quiet Hours and the hourly nudge cap now take effect immediately instead of after a process restart.
- **Fixed:** photo search and screenshot clean-up could never obtain their media permission because it was not declared in the manifest.
- **Fixed:** a failed accessibility screenshot now returns an error reply instead of silently cancelling the command; empty MediaStore rows are removed.
- **Fixed:** "clear background apps" enumerates launcher apps (visible on Android 11+) instead of an almost empty package list.
- **Fixed:** morning and evening briefings are no longer duplicated after a restart; the voice service cancels its coroutines on destroy; the welcome screen shows the real version.
- **Security:** `PhoneCallReceiver` requires the sender to hold `READ_PHONE_STATE`; the boot receiver is no longer exported; system-broadcast receivers are `RECEIVER_NOT_EXPORTED`.
- **Privacy:** approval and reminder notifications use private lock-screen visibility with a generic public version, and Privacy Mode hides their text in the shade. Approve and Reject buttons no longer appear on a secure lock screen.
- **Added:** GitHub Actions CI (unit tests and lint), regression tests for the budget re-configuration and DND policy, and a repaired `scripts/test-offline.ps1`.
- **Docs:** README now states Room schema v9.

## 2.1.0 (build 32)

- Workflow and schedule results distinguish verified completion, dispatch, review, permission waits, expiry and uncertainty. Durable claims and stable workflow IDs prevent replay after interruptions.
- Scheduled missions support execution modes, deadlines, foreground consent, safe editing and recovery after unlock.
- Quiet Guard uses verified contact identities and records observed call outcomes. Optional audio changes and automated notices have independent settings.
- English, Urdu and Roman Urdu commands share a local-first interpreter. Opt-in Gemini Brain can propose structured commands for local confirmation. Provider controls include encrypted key storage, model selection, usage limits and request cancellation.
- Voice adds a five-second command start default, adjustable clarification and wake acknowledgment. Pulse and Mind share searchable history with scoped data controls.
- Brain Backup adds an authenticated, bounded v2 format, selective restore previews and disabled restore defaults for trust and Quiet Guard. Room migrates to v8.
- Optional embedding checks defer memory probes until a table is available. Background consolidation waits for adequate battery and storage. Bundled offline voice assets remain available.

See the [verification report](docs/FINAL_VERIFICATION_REPORT.md) for the debug APK and device test status.

## 2.0.1 (build 31)

## Stabilization, Real-Device Hardening & Intelligence Upgrades (from `v2.0.0` Build 30)

- **Gap #1 & #6 — Unified `:app` DAG/Approval Wiring & Passive Notification Proactivity (Phase 1):**
  - Unified `DagExecutionEngine.approvalGate` + `enqueueApprovalIfNeeded` across compound workflows, routines, and scheduled chains; ensured unified `AuditEventEntity` recording in `ActionOrchestrator`; enabled multi-word natural queries in `BroVoiceService` to reach `AutonReasonerV2`.
  - Wired `MateNotificationListener` non-banned messaging alerts (deduped) through `ContextTriggerBus` -> `CommitmentExtractor.extractFromNotification` -> `MemoryEngine` -> `AttentionBudgetManager.evaluatePassiveNudge` (honoring Quiet Hours & Privacy Mode kill-switch while keeping Quiet Guard isolated).
- **Gap #2 & Improvement #2 — SQLite `v1 -> v5` Migration Verification & Encrypted Brain Backup (Phase 2):**
  - Added instrumented `RoomMigrationAndBackupTest` using `MigrationTestHelper` proving real Android SQLite `v1 -> v5` (`MateTasksStore`) and `v1 -> v2` (`MateStore`) zero-data-loss upgrades.
  - Added `BrainCrypto` (`PBKDF2WithHmacSHA256` + `AES-256-GCM`) and transactional SAF `.matebackup` export/restore via `BrainBackupManager` in `Mind -> Tools & Privacy` (excluding `privacyRedacted = true` records by default).
- **Gap #4 & Improvement #1 — LAN Cleartext Hardening, Resolved-IP Gate & One-Tap LAN LLM UI (Phase 3):**
  - Hardened `NetworkPolicyGate` with anti-DNS-rebinding private-IP validation, HTTPS enforcement on public connectors, zero-DNS guarantees under `OFFLINE_ONLY` / Privacy Mode, and a bounded RFC1918 HTTP socket path pairing with strict `base-config cleartextTrafficPermitted="false"` in `network_security_config.xml`.
  - Neutralized transitive ML Kit `datatransport` background telemetry services/receivers in `AndroidManifest.xml`.
  - Added Keystore-backed `ApiKeyVault` in `AgentPreferences`, URL/health checks (`RemoteLlmProvider.testConnection()`), and presets (`Ollama :11434`, `OmniRoute :20128`, `Custom`) + live health test UI in `Mind -> Tools & Privacy`.
- **Gap #3 & Improvement #3 — Entity-Aware Semantic Recall & Pluggable Neural Embedder Slot (Phase 4):**
  - Added `SemanticQueryExpander` + `EntityExpandedHybridEmbeddingProvider` expanding queries across `EntityNodeEntity` relations, `AppNicknameStore` aliases, and offline domain synonyms (`0.75x` vector expansion + dedicated entity boost).
  - Added `OnDeviceNeuralEmbeddingProvider` lazy loader for `models/embedder/` (`MQEV1`/`.onnx`) with RAM headroom gating, idle auto-unload, `onTrimMemory()` eviction, and automatic hybrid fallback.
- **Gap #5 & Improvement #4 — Android OS Lifecycle Hardening & System Guard Health (Phase 5):**
  - Hardened `ApprovalActionReceiver` (`goAsync()` awaiting DB + DAG resume) and `AutonomyManager` unique URI `PendingIntent`s.
  - Registered lifecycle-safe `ACTION_USER_PRESENT` unlock monitoring inside `MateControls`, added `MateBootReceiver` + `BootRecoveryCoordinator` (`BOOT_COMPLETED`, `LOCKED_BOOT_COMPLETED`, `USER_UNLOCKED`, `MY_PACKAGE_REPLACED`), and hardened `MateCallScreeningService` IO/unlock safety.
  - Added `SystemGuardHealth` check card with one-tap repair actions in `Mind -> Tools & Privacy` and a status indicator badge on the `Mind` tab.

---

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
