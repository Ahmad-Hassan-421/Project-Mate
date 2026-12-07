# Mate upgrade progress

## Phase 0 — Complete project audit and baseline

**Status** Completed.

**Issues resolved** Established what the current source and host builds verify and recorded the remaining implementation gaps in the [issue matrix](ISSUE_RESOLUTION_MATRIX.md).

**Implementation details** Reviewed the Android manifest and build, command registry and datasets, Auton tool and inference paths, DAG executor and Room adapter, mission scheduling and boot recovery, accessibility and notification handling, voice services, Quiet Guard, network and credential handling, memory providers, Brain Backup and the Pulse, Missions and Mind entry points.

**Files modified** The seven master upgrade documents under `docs/`. Application source was untouched during this phase.

**New functionality** Established reproducible baseline commands and a source rollback reference.

**Verification** The offline wrapper run executed all 71 tasks and succeeded. JVM results were 53 command, 33 tool and 5 app tests, with zero failures, errors or skips. Development examples passed 14/14 and held-out examples passed 55/55 for intent and full structured output. Android instrumentation Kotlin compiled. Debug lint reported 0 errors and 46 warnings.

The debug APK is version 2.0.1, code 31, at `app/build/outputs/apk/debug/app-debug.apk`. It was 180,767,178 bytes (172.39 MiB) with SHA-256 `0f6ee044433ff638b6c73cc59e65734b12a6c73e7ca68bdcb04294620a1b7f38`.

**Security and performance impact** No runtime change. The default sandbox denied access to the Gradle wrapper lock. The successful run used the existing user cache under approved escalation and stayed offline.

**Remaining limitations** The historical report lists 90 JVM tests. The fresh baseline has 91. Build, lint and language results agree with the other historical figures. The older 0.9.3 C51 evidence cannot verify 2.0.1. No device or emulator was accessed. SQLite and device tests were compiled where applicable, with on-device execution deferred.

**Next phase** Phase 1, execution states and evidence.

VERDICT: PASS

## Phase 1 — Execution states and false success reporting

**Status** Completed for device-independent verification.

**Issues resolved** Unverified dispatches, input waits and approval gates no longer become successful workflow nodes. Scheduled jobs, audit entries, screen review results and workflow responses carry the actual outcome.

**Implementation details** Shared execution outcomes replace separate DAG enums and provide compatibility accessors for existing tool callers. Workflow dependencies require verified results, a recorded schedule operation or a skipped branch. ReAct stops on unverified dispatch and uses the available tool evidence. Room reads prior ambiguous communication results conservatively without changing stored records.

**Files modified** `ExecutionOutcome.kt`, `Commands.kt`, `DagModels.kt`, `DagExecutionEngine.kt`, tool contracts and Auton execution, `ActionOrchestrator.kt`, `CommunicationActions.kt`, `AutonomyManager.kt`, `MateNotificationListener.kt`, `ReminderScheduler.kt`, `RoomDagStoreAdapter.kt`, `MateToolRegistrar.kt`, `DeviceControlExecutor.kt`, `TasksExecutor.kt`, `MissionsScreen.kt`, `MateControls.kt`, `MateModel.kt`, `MateStore.kt` and related tests.

**New functionality** WhatsApp distinguishes a prepared draft, a Send request and an observed outgoing bubble. Delivery and read evidence have distinct representations. The current adapter does not verify them. Android notification replies, media actions, alarm and timer intents and Accessibility review callbacks report dispatch evidence.

**Verification** Final offline build succeeded. All 98 JVM tests passed (53 command, 40 tools, 5 Android JVM) with zero failures, errors or skips. New cases cover paused and unresolved states, verified input continuation, expired approval, partial completion, scheduled workflow output, persisted outgoing-bubble evidence and ReAct termination after unverified dispatch. Language evaluation remained 14/14 and 55/55. Debug APK and instrumentation Kotlin compiled. Lint reported 0 errors and the same 46 warnings. The debug APK was 181,766,080 bytes with SHA-256 `982873d1e3330a5f8f1d079c3400cd6446c3c1375e7b542e2dd5ab3dbfe38f02`.

**Security and performance impact** The evidence path prevents continuation past unverified steps. Legacy workflow rows are retained. APK grew by 998,902 bytes in the incremental debug build. Asset and binary size attribution belongs to Phase 12.

**Remaining limitations** Real WhatsApp and Android callback behavior remain in the C51 test campaign. Durable dispatch and crash recovery, atomic approval resolution and deadline policies are the next phases.

**Next phase** Phase 2, workflow persistence and duplicate prevention.

VERDICT: PASS

## Phase 2 — Workflow persistence, recovery, and duplicate prevention

**Status** Completed for device-independent verification.

**Issues resolved** Scheduled chains create and reuse a single saved DAG. Competing alarm callbacks and approval decisions have one database winner. An interrupted WhatsApp message, WhatsApp call, or notification reply with a persisted dispatch claim is never sent again by recovery.

**Implementation details** The Room v5 → v6 migration adds an external dispatch ledger without changing the definitions of existing tables. The ledger links the request, workflow, node, scheduled chain, approval and attempt. It records an intent before the external action and the available evidence afterward. Android's WhatsApp and notification interfaces do not supply a third-party delivery ID. Migration quarantines legacy actions interrupted before recording evidence. Recovery runs once per app process, retains completed steps, preserves approvals and resumes eligible saved workflows. Database compare-and-set queries and per-workflow locks protect approval and execution.

**Files modified** `MateTasksStore.kt`, Room schema `6.json`, `RoomDagStoreAdapter.kt`, `ExternalDispatchLedger.kt`, `ActionOrchestrator.kt`, `AutonomyManager.kt`, `TasksExecutor.kt`, `ReminderScheduler.kt`, `MateModel.kt`, `MateBootReceiver.kt`, communication adapters, DAG and tool contracts, and recovery and migration tests.

**New functionality** In-flight dispatch claims reopen as outcome unknown. A new irreversible attempt requires a fresh user request. Recorded outgoing-message evidence survives a crash between dispatch confirmation and the workflow update.

**Verification** All 100 JVM tests passed (53 command, 42 tools, 5 Android JVM). New tests covered concurrent workflow submission and interruptions before, during and after dispatch. The real SQLite migration test checked preserved records, quarantine and the ledger's unique key. Eight simultaneous SQLite callers executing generated Room statements produced one winner for both approval and alarm claims. Reopening the isolated database preserved idempotent recovery. Android instrumentation compiled after correcting its Room fixture cleanup. Debug APK build succeeded. Lint reported 0 errors and 46 baseline warnings. The debug APK SHA-256 was `176753434ad85192c511b3ba09c6fafd386e7d88813d5adce525a4edb54d2b4f`.

**Security and performance impact** The durable claim is established before communicating with the target app. The ledger stores metadata and outcomes without message text or recipient names. SQLite adds a short local write before dispatch. Device latency remains to be measured.

**Remaining limitations** Third-party delivery lacks an exactly-once guarantee. Real process termination, Android's SQLite runtime, reboot and WhatsApp UI observations remain on the C51 test plan.

**Next phase** Phase 3, background capabilities and scheduling modes.

VERDICT: PASS

## Phase 3 — Intelligent background execution and scheduling

**Status** Completed for device-independent verification.

**Issues resolved** Scheduled screen actions wait for foreground authorization, unlock or available permissions. Late outgoing messages expire before execution or dispatch. Notification taps open the Missions screen, where the user can choose Run now.

**Implementation details** Tools and DAG nodes expose foreground, screen-control, notification-access, network and approval requirements. The scheduling gate checks each step, so eligible local work can run before a workflow pauses at a screen action. Room v6 → v7 stores each mission's mode and deadline. Existing missions default to Run quietly. Outgoing messages default to a 15-minute deadline, with per-mission choices in the scheduling form. Reboot and clock changes rearm saved alarms and waiting deadlines.

**Files modified** `ScheduledExecutionPolicy.kt`, `DagExecutionEngine.kt`, tool context and registrar, `ScheduledPayload.kt`, `TasksExecutor.kt`, `ReminderScheduler.kt`, `ActionOrchestrator.kt`, `MateControls.kt`, `MissionsScreen.kt`, `MainActivity.kt`, boot and sweep integration, Room schema `7.json`, and related tests.

**New functionality** Run quietly uses a low-priority notification channel and suppresses the volume panel for scheduled volume changes. With foreground interaction enabled, Mate checks for a safe screen and attempts to restore a verified previous app when it can establish the foreground context. Scheduling feedback distinguishes an exact alarm request, inexact registration and registration failure.

**Verification** All 105 JVM tests passed (53 command, 47 tools, 5 Android JVM). Tests covered capability classification, expiry boundaries, unlock, permissions, network, and preserving a completed local step when resuming a quiet workflow. The SQLite migration preserved the existing schema outside the two new scheduled-chain columns. APK build and instrumentation compilation succeeded. Lint reported 0 errors and 46 existing warnings. Incremental Room processing initially had stale schema information. Regenerating with incremental KAPT and Kotlin compilation disabled passed. Debug APK SHA-256 was `f15c8ee320af10837a50c129679ed1eee50f60dbc4d1494c29e20a227e5a2206`.

**Security and performance impact** The dispatch ledger rechecks communication deadlines at the last execution boundary. Scheduled approvals expire with their mission. Schedule payloads remain in credential-protected storage. Mate resumes after first unlock following reboot. [Android Direct Boot](https://developer.android.com/privacy-and-security/direct-boot)

**Remaining limitations** Android controls alarm timing and background activity launch. A powered-off phone cannot run on-device missions. C51 testing will measure actual alarm delays, app restoration, quiet notifications and reboot behavior. [Android alarms](https://developer.android.com/develop/background-work/services/alarms) · [Android 14 behavior changes](https://developer.android.com/about/versions/14/behavior-changes-14)

**Next phase** Phase 4, network security and credential protection.

VERDICT: PASS

## Phase 4 — Network security and credential protection

**Status** Completed for device-independent verification.

**Issues resolved** Connector traffic uses exact public HTTPS origins or configured LAN destinations. DNS answers are checked and bound to the connection. Redirects, unexpected ports, credentials in URLs and cleartext credential headers are rejected. Credential encryption failures disable the connector.

**Implementation details** The HTTP transport uses the platform trust store and HTTPS endpoint identification. Request and response sizes, header parsing, timeouts, concurrent requests, retry attempts and request rates are bounded. Privacy and policy changes cancel active requests. Audits store origin, method, byte counts and outcome. LAN keys use AES-GCM with Android Keystore, remain bound to their HTTPS origin and are excluded from Android backup and transfer. Legacy plaintext fallback values require re-entry. [Android TLS](https://developer.android.com/reference/javax/net/ssl/SSLParameters) · [Android Keystore](https://developer.android.com/privacy-and-security/keystore)

**Files modified** `NetworkPolicyGate.kt`, `BoundHttpTransport.kt`, `ConnectorBridge.kt`, `JsonCodec.kt`, `ApiKeyVault.kt`, `AgentPreferences.kt`, `NetworkManager.kt`, `AutonMemoryManager.kt`, the ReAct engine, LAN settings UI, manifest and backup rules, and relevant tests.

**New functionality** An explicit Ask cloud AI command sends its question to the configured LAN connector. Auton keeps ordinary inference inputs and tool observations local. ReAct requests that need a privileged action require an explicit command or approval.

**Verification** All 117 JVM tests passed (53 command, 56 tools, 8 Android JVM). Tests covered address binding with a loopback socket, exact origins, redirects, malformed destinations, cleartext credential rejection, oversized requests and responses, policy rechecks, rate and retry limits, credential storage failures and production socket cancellation. The debug APK and Android Keystore instrumentation compiled. Lint reported 0 errors and 46 baseline warnings. Debug APK SHA-256 was `0bcd990fcc30efb66ca3a8a98295ef61990e7f3b4c0c73885594b07a76b19e93`.

**Security and performance impact** Connector response reads are bounded. Cancellation stops further local processing and cannot recall transmitted data. Plain HTTP remains available for approved LAN endpoints without credentials. Legacy keys require a valid HTTPS origin.

**Remaining limitations** The Android Keystore, device backup behavior and a real authenticated connection remain in the C51 test campaign.

**Next phase** Phase 5, Quiet Guard 2.0.

VERDICT: PASS

## Phase 5 — Quiet Guard 2.0

**Status** Completed for device-independent verification.

**Issues resolved** Quiet Guard stopped matching number suffixes and name substrings. Records distinguish a caller match, a rejection or decline request, unavailable controls, observed device audio state and an unverified call outcome.

**Implementation details** SIM screening uses Android's Call Screening service. The phone-state fallback detects exact matches when permissions permit. WhatsApp uses the notification decline action first. Accessibility requires the same package, incoming call interface, caller identity and visible decline control. Optional audio changes store prior modes and only restore values that still match what Mate applied. [Android call screening](https://developer.android.com/reference/android/telecom/CallScreeningService)

**Files modified** `QuietGuardIdentity.kt`, `MateCallScreeningService.kt`, `MateNotificationListener.kt`, `BannedPeopleManager.kt`, `MateControls.kt`, `BannedPeopleScreen.kt`, preferences, startup audio recovery, backup exclusions and relevant tests.

**New functionality** Quiet Guard Controls separates SIM, WhatsApp, notification silencing, SMS and WhatsApp notices, device ringer, Do Not Disturb and activity recording. Device-wide changes and notices start disabled.

**Verification** All 120 JVM tests passed (56 command, 56 tools, 8 Android JVM). New tests exercised full numbers, similar labels, duplicate matches and preservation of independent audio changes. The debug APK and instrumentation compiled. Lint reported 0 errors and 46 existing warnings. Debug APK SHA-256 was `26b30a48a45cfa168eb7fe5a05aeb112487f16b9feb6f18a7b5dc78b35a69127`.

**Security and performance impact** The SIM lookup is bounded and allows the call when identity remains unresolved. Privacy Mode suppresses optional notices and new Quiet Guard records. Audio recovery state is excluded from backup.

**Remaining limitations** A reported decline request needs separate evidence to establish termination. The C51 campaign will test notifications, fallback behavior, caller experience and operating-system audio interactions.

**Next phase** Phase 6, Auton interpretation and provider reporting.

VERDICT: PASS

## Phase 6 — Auton interpretation and provider reporting

**Status** Completed for device-independent verification.

**Issues resolved** Auton now returns the recognized command, extracted parameters, ordered steps, missing information, ambiguity and the interpretation provider. Session references expire independently. An unresolved reference prompts for more detail.

**Implementation details** Anchored English, Urdu and Roman Urdu patterns reuse the existing parser and schedule engine. Multilingual sequences produce ordinary ordered workflow steps. Session replay is limited to the latest verified battery, time or date query and expires with its own timestamp. Rules, heuristics and learned phrase matches have distinct labels.

**Files modified** `AgentCommand.kt`, `SpokenCommandPatterns.kt`, `CommunicationPolicy.kt`, `SessionMemory.kt`, `AutonEngine.kt`, `CommandInterpretation.kt`, `AutonReasonerV2.kt`, local provider and embedding classes, the Android orchestrator and regression fixtures.

**New functionality** Mate understands the covered mixed-language torch, battery, navigation and reminder phrases, plus timed follow-ups for verified read-only facts. The Tools and Privacy panel reports model file discovery and runtime availability separately. It identifies initialized embedding tables and the last embedding method.

**Verification** All 124 JVM tests passed (59 command, 57 tools, 8 Android JVM). Structured matches were 14/14 for the original development set, 20/20 for the new examples and 55/55 for the unchanged held-out set. The debug APK and Android instrumentation compiled. Lint reported 0 errors and 46 existing warnings. Debug APK SHA-256 was `eb717b1e5c5e9f2506abe81792579f2453caefc1013a86fd25cae8504f0474ae`.

**Security and performance impact** Model file discovery no longer marks local inference as active. The current Android build reports the missing SLM runtime and uses deterministic fallback. Pronoun resolution stays within the active session, and Privacy Mode skips session context when planning.

**Remaining limitations** Offline multilingual support covers the implemented patterns. Read-only replay is restricted to verified device facts. Voice recognition and local provider presentation remain in the C51 campaign.

**Next phase** Phase 7, native Gemini Brain integration.

VERDICT: PASS

## Phase 7 — Gemini Brain integration

**Status** Completed for device-independent verification.

**Issues resolved** Ambiguous and unrecognized commands can request structured Gemini assistance after local interpretation, informed-consent configuration and the connector policy gate. Gemini can propose an action for local review. Ordinary local commands still use Auton directly.

**Implementation details** Native REST uses the documented Hydrogen and Flash-Lite IDs, header authentication, JSON Schema and model-specific thinking levels. A strict validator checks proposal shape, types, command IDs, local references, graph dependencies and supported schedules. The existing orchestrator requires explicit confirmation of a live, session-bound proposal and applies the normal tool and approval policies. [REST reference](https://aistudio.google.com/api-reference/generate-content) [Hydrogen](https://aistudio.google.com/docs/models/gemini-4-hydrogen) [Flash-Lite](https://aistudio.google.com/docs/models/gemini-3.5-flash-lite)

**Files modified** Gemini REST client, command minimizer, proposal validator and router, network gate, JSON parser, Android preferences and orchestrator, Auton lesson handling, Mind’s lesson listing, and regression fixtures.

**New functionality** Mate can preserve quoted text and named arguments through local references, offer supported commands and ordered schedules for approval, and reuse eligible reviewed and verified phrase mappings locally. The optional fallback is limited to eligible failures.

**Verification** All 131 JVM tests passed (59 command, 64 tools, 8 Android JVM). Seven new cases cover local-first routing, consent and cancellation, exact native requests, literal isolation, fallback, malformed proposals and dependency validation, bounded schedules, clarification and phrase matching. The debug APK and instrumentation compiled. Lint reported 0 errors and 46 existing warnings. Debug APK SHA-256 was `965adecc88b0abc1d750ce770b4cc5fa1e4268702c5a51103fb04b792230822f`.

**Security and performance impact** Gemini receives bounded command vocabulary and opaque references through the allowlisted HTTPS transport. Its key uses a separate Keystore alias. Prompts, literal payloads, and credentials are excluded from connector audit records. Pending offers expire after 30 seconds and are revoked when policy changes.

**Remaining limitations** The validator stages the supported registered tool subset. Unrepresentable conditions and cross-time dependencies return clarification. The on-device controls are Phase 8. API entitlement, connection behavior and voice review on the C51 remain pending.

**Next phase** Phase 8, Gemini Brain settings and connection testing.

VERDICT: PASS

## Phase 8 — Gemini Brain settings

**Status** Completed for device-independent verification.

**Issues resolved** Gemini Brain now has a settings panel in Mind → Tools & Privacy. The panel distinguishes a stored credential, readiness, an active check, verified connection and actionable failures.

**Implementation details** The panel provides explicit consent, masked Keystore-backed key entry and replacement, removal, primary and optional fallback selection, local-first and offline modes, reasoning preferences, learned-phrase controls, the exact-host network status and targeted cancellation. The connection probe sends a synthetic request and requires an exact structured success response.

**Files modified** `GeminiBrainSettings.kt`, `GeminiBrainManager.kt`, `GeminiUsageLedger.kt`, Gemini REST and routing code, `AgentPreferences.kt`, `MindHubScreen.kt`, network cancellation, the lesson DAO and regression fixtures.

**New functionality** Usage shows local and assisted command counts, successful interpretations, clarification and failure counts, last observed model, elapsed time, and provider-reported tokens. The configurable daily limit defaults to 20 and includes test and fallback attempts. The last successful connection test time is recorded separately.

**Verification** All 135 JVM tests passed (59 command, 68 tools, 8 Android JVM). The new fixtures check the exact synthetic response, durable usage reservations and rollover, provider metadata and cancelling Gemini while an unrelated request continues. The debug APK assembled and instrumentation compiled. Lint reported 0 errors and 46 existing warnings. Debug APK SHA-256 was `9a83221b0f83693bfd85caa948b2d7a5720bc75531b1bf74f67a84c6c312e920`.

**Security and performance impact** Consent and the exact allowlisted host remain prerequisites. The API key and usage statistics stay in their designated local stores. The UI links Google’s data-handling terms and leaves billing to the provider account. [Google Gemini API terms](https://aistudio.google.com/docs/terms)

**Remaining limitations** The connection test used fixture responses. Key entry, real model access, first authenticated test and appearance on the C51 remain in the authorized device campaign.

**Next phase** Phase 9, voice and conversational lifecycle.

VERDICT: PASS

## Phase 9 — Voice and conversation

**Status** Completed for device-independent verification.

**Issues resolved** The ordinary command-start window defaults to five seconds and retains existing saved durations. Clarifications have a separate visible setting. Press-to-speak retains pending clarification, and a spoken follow-up to a text command uses the originating conversation.

**Implementation details** Wake acknowledgment uses a short response. The microphone waits briefly after playback before reopening. Playback interruptions recognize a limited vocabulary and cannot dispatch captured inline commands. Acoustic interruption during playback requires echo cancellation. Buttons and the notification can interrupt playback on all supported devices. Both input modes share the existing command router and show when a Gemini request starts.

**Files modified** `VoiceTurnPolicy.kt`, `BroVoiceService.kt`, `QuietWakeListener.kt`, `VoiceInput.kt`, `MateSpeaker.kt`, `EmbeddedMateVoice.kt`, voice preferences and settings, the orchestrator and chat entry points, Gemini request callbacks, and regression fixtures.

**New functionality** Voice clarification defaults to 30 seconds and can be set from 5 to 45 seconds. Gemini progress is emitted after the request passes initial consent and key checks. Ordinary reports and previews return the active service to wake listening rather than opening a command window.

**Verification** All 139 JVM tests passed (62 command, 69 tools, 8 Android JVM). New tests cover default and saved timing, playback echo guards, post-playback settling and when Gemini emits progress. The debug APK and instrumentation compiled. Lint reported 0 errors and 46 existing warnings. Debug APK SHA-256 was `ad9631af8e97e7b5b63e4cd5eb23de9cb3b9de6d7f4b8596ccda2ea57c3768a7`.

**Security and performance impact** Voice Activation uses the local standby listener. A rejected transcript no longer restarts the entire command window, and playback without echo cancellation does not trigger a second capture session. The built-in male voice is retained. No device battery, CPU or speech accuracy improvements have been measured.

**Remaining limitations** Wake response, acoustic interruption support, microphone handoff, battery use, and recognition accuracy require the authorized C51 campaign.

**Next phase** Phase 10, history, missions and memory controls.

VERDICT: PASS

## Phase 10 — History, missions and stored data

**Status** Completed for device-independent verification.

**Issues resolved** Pulse and Mind open the same closable history panel. It includes saved chats, New chat, day-grouped activity, commands, scheduled missions, search and scoped deletion. Activity shows recorded outcomes, interpretation source and optional execution steps.

**Implementation details** Eligible scheduled missions can change time, steps, execution mode and deadline. A Room transaction preserves the mission ID, supersedes its workflow, and expires pending approvals. Starting a scheduled or approved action uses the current workflow binding. A subsequent alarm update uses the committed schedule, which startup can recover. Running workflows, progressed edits, recorded approvals and dispatch evidence gate changes.

**Files modified** `HistoryPanel.kt`, `StoredDataScreen.kt`, `ScheduledMissionEditor.kt`, `ScheduledMissionDialogs.kt`, the Pulse and Mind entry points, Missions settings, Quiet Guard and alias controls, Room queries, scheduler, orchestrator and regression fixtures.

**New functionality** Users can run or cancel an eligible mission, inspect its steps, handle pending approvals and see verified or uncertain outcomes. Confirmation dialogs define the scope of removals for chats, indexed memory, learned phrases, scheduled records, audit events, aliases, trust rules and Quiet Guard data.

**Verification** All 141 JVM tests passed (62 command, 69 tools, 10 Android JVM). Host SQLite exercised stale workflow claims and scoped deletion using the DAO statements. The debug APK and isolated Room instrumentation compiled. Lint reported 0 errors and 46 existing warnings. Debug APK SHA-256 was `639a02655a5b68c19e7e1e0e3663e43fd317e4c80820cf7d826468f07cc20081`.

**Security and performance impact** Privacy Mode hides command bodies and sensitive labels in history, approvals and Missions. Deleting audit events retains external dispatch evidence. Edits keep old workflow records so stale approvals cannot apply to the new actions.

**Remaining limitations** An already progressed or previously dispatched workflow needs a separate new mission if the user wants to run a revised command. The isolated Room tests and on-device alarm behavior remain in the C51 campaign.

**Next phase** Phase 11, bounded encrypted backup and restore preview.

VERDICT: PASS

## Phase 11 — Brain Backup and restore

**Status** Completed for device-independent verification.

**Issues resolved** Backup parsing is bounded before decryption and before restore. Mate verifies the authenticated format and validates all supported sections before presenting a selectable, itemized restore preview.

**Implementation details** New exports use envelope v2, AES-256-GCM and a 600,000-iteration PBKDF2-HMAC-SHA256 key derivation. Version 1 exports remain readable within the bounded format. A Room v8 migration preserves existing Quiet Guard state and adds a durable app-nickname replacement journal. [OWASP work factor guidance](https://cheatsheetseries.owasp.org/cheatsheets/Password_Storage_Cheat_Sheet.html#pbkdf2)

**Files modified** `BrainCrypto.kt`, `BrainBackupFormat.kt`, `BrainBackupManager.kt`, `BrainBackupPreviewDialog.kt`, JSON bounds, Mind, Quiet Guard, role controls, app-nickname storage, Room v8 schema and migration fixtures.

**New functionality** Users see per-section additions and removals before restoring selected groups. Restricted groups require explicit confirmation. Trust rules and Quiet Guard entries restore disabled, and standing missions restore paused. Pending nickname replacement can recover after a restart or be discarded independently. The UI identifies companion sync and remote compute as planned.

**Verification** All 144 JVM tests passed (62 command, 72 tools, 10 Android JVM). Fixtures exercised legacy decryption, authenticated headers, bounded inputs, malformed fields and restricted groups. Host SQLite matched the generated Room v8 schema across all 19 tables and verified preserved rows and transaction rollback. The debug APK assembled and isolated Android migration and restore tests compiled. Lint reported 0 errors and 46 existing warnings. Debug APK SHA-256 was `bd38d70223db35b212545b978dfc887f1f14b9c453bdc25fdc5ca570400e537e`.

**Security and performance impact** Files are limited to 6 MiB of plaintext plus envelope overhead, with additional JSON and row bounds. The portable format excludes credentials, device permissions, scheduled communications and dispatch records. Restore verifies data before entering its write transaction.

**Remaining limitations** End-to-end file provider, performance and alias recovery behavior require the authorized device campaign. Legacy snapshots that exceed the new limits are rejected with an explanation.

**Next phase** Phase 12, release metadata and performance review.

VERDICT: PASS

## Phase 12 — Resource use and release preparation

**Status** Completed for device-independent verification.

**Implementation** Optional embedding without a compatible table avoids a system RAM probe. When a table is present, the check reads memory only and still unloads the table under pressure. Periodic memory consolidation preserves its 12-hour cadence and waits for adequate battery and storage. The voice foreground service now uses the microphone type from API 30. The transcript keeps native ScrollView handling, the accessibility service no longer holds a static strong view reference, and closing it does not initialize unused OCR. Overlay drawing reuses scratch geometry.

**Size** The audited 2.0.1 build was 172.39 MiB. The signed 2.1.0 (32) APK is 181,124,179 bytes (172.73 MiB). The largest stored ZIP entries total 68.09 MiB for Piper, 40.51 MiB for Vosk, 9.22 MiB for phonemizer data, 42.05 MiB for native libraries, 10.51 MiB for DEX and 1.22 MiB for bundled OCR models. Offline voice assets and native libraries are preserved. Gemini uses the bounded REST transport without an SDK or model weights.

**Review** Startup uses asynchronous scheduler and mission recovery. Wake and embedded playback stay local. The audit reviewed bounded history and suggestion queries, scheduled row claims, network timeouts, response size, cancellation and the eligible Gemini fallback. Device measurements for cold start, voice readiness, CPU, RAM, battery and provider latency remain in the C51 campaign.

**Compatibility** The sideload candidate keeps package `dev.mate.assistant`, min SDK 26, compile/target SDK 34 and the existing debug signing configuration. Google Play currently requires API 36 for phone app submissions and API 35 for continued availability to new users on newer Android versions. [Google Play target API requirements](https://developer.android.com/google/play/requirements/target-sdk)

**Verification** 144 JVM tests passed. The Android test Kotlin compiled, the APK signature and ZIP integrity verified, and lint reported 0 errors and 39 warnings, down from 46. Remaining warnings include older overlay localization, tooling and dependency updates, a draw allocation, and an intentional durable preference write. The README, changelog, build instructions and Settings version display now use 2.1.0 (32).

**Next phase** Phase 13, fresh offline regression run and instrumentation packaging.

VERDICT: PASS

## Phase 13 — Comprehensive offline verification

**Status** Completed for device-independent verification.

**Verification** A fresh run reported 144 passing tests with no errors, failures or skips. Gradle compiled Kotlin, assembled the app and instrumented-test APKs, and ran lint with 0 errors and 39 warnings. APK signatures and alignment verified. The AndroidX runner supports the existing JUnit 3 and JUnit 4 fixtures. The test APK is ready for the authorized device campaign. The [final verification report](FINAL_VERIFICATION_REPORT.md) lists all 25 categories, the exact candidate SHA-256 and the outstanding physical tests.

**Next phase** Phase 14 and the physical C51 connection check. The owner has requested starting the device checks and a clean reinstall once the device can be verified.

VERDICT: PASS
