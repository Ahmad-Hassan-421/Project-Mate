# MATE 0.6.0 — Prompt 04 implementation report

## Scope and preserved behavior

This update extends the existing MATE application, package `dev.mate.assistant`, version code 12. It reuses the single accessibility service, local command engine, ActionOrchestrator, Room v2 history, voice foreground service, on-device recognition, Vosk wake listener and installed offline male TTS provider. No new application, cloud account, paid inference dependency or network permission was introduced.

Preserved: launcher artwork and launch theme, chat drawer and deletion, daily activities, battery/time/date, installed-app launching, close-to-Home, Back/Home, scrolling/swiping, literal append/replace dictation, confirmed generic submission, real Google/Gemini queries and reading, cancellation, request-ID deduplication and existing local history migration. Both Bro and Hey Mate wake the assistant. Go to sleep turns voice activation off.

**Settings commands remain blocked under the user's explicit preference.** Prompt 04 Settings examples are excluded. A fuzzy Settings match and numbered selection of a Settings-labelled control cannot bypass this restriction. Closing an app means returning Home, not force-stopping its process.

## What to say

| Request | Behavior |
|---|---|
| Bro / Hey Mate | Acknowledges “On your command sir”, then waits for speech |
| What can you see? / What is on my screen? / What can I click? | Reads up to six currently discovered controls and their roles |
| Read buttons / Tell me the options / Show available actions / What can I select? | Same live discovery |
| Read more options | Reads the next group from the current screen |
| Read all buttons | Reads all captured actionable controls, within the bounded inventory |
| What is at the bottom? | Describes the last five currently visible controls; does not invent off-screen items |
| What should I say? / What commands can I say? | Suggests real available actions / describes available controls |
| Show buttons / Refresh buttons | Shows current numbered badges |
| Hide buttons | Removes the badge surface |
| Read numbered buttons | Reads the first eight numbers from the valid current mapping |
| Tap 3 / Select number 4 / Tap number five | Selects a bound current element, after revalidation |
| Click Mune / Press profil / Click notification | Uses exact/alias/fuzzy matching against actual current controls |
| Press the magnifying glass | Uses the established generic Search alias when supported by the current metadata |
| First one / Number two / exact offered name | Resolves a pending clarification against the same current screen |
| Enable notifications / Disable notifications | Sets a supported checkable control only when its current state differs |
| Check this option / Uncheck this option | Uses the supported checkable control state |
| Expand menu / Collapse menu | Uses the exposed semantic expand/collapse action |
| Open Instagram, click search, then select the search box | Executes a bounded ordered plan, refreshing between steps |
| Type hello, open Chrome and click Search | Dictates the entire payload literally; embedded action words do not become commands |
| Screen Explorer / Open Screen Explorer | Opens the floating discovery panel over the target app |
| Stop / Stop reading / Go to sleep | Cancels execution / speech / voice activation respectively |

Available names depend on the actual app screen. The examples do not assert that a particular app version exposes every label. A partial contact-name command works only for a visible unique plausible candidate, not for an unseen contact elsewhere in the list.

## Live screen understanding

`ScreenUnderstandingEngine` obtains the current permitted application window through MateControls and AccessibilityEngine. It excludes the keyboard and accessibility overlays as target inventories, rejects locked/protected screens and active system panels, and chooses the highest relevant active/focused application window so dialogs take precedence over the screen behind them.

Snapshots contain package/app name, window, bounds, a content fingerprint, generation, capture time, visible readable text, detection status and structured elements. Element metadata includes text/description, resource/class, tree path and parent identity, aliases, semantic role, bounds, enabled/visible/clickable/focusable/editable/scrollable/selected/checked state and supported actions.

The scanner is bounded to 1,000 nodes, depth 30, 200 children per node and 120 relevant controls. It marks truncated scans instead of claiming all inaccessible content was found. Window, content, focus, text, selection, click and scroll events invalidate the cache; a 250 ms debounce avoids repeated scans during transitions. Unchanged metadata preserves the generation. Explicit selection re-scans and validates the current window and element identity.

Non-clickable child labels are collected into their appropriate actionable row. Text-selection actions alone do not create duplicate navigation targets. Large non-scrollable containers occupying at least 70% of the application window are excluded from ordinary click discovery. No blind coordinate fallback is introduced. Existing optional reviewed screenshot/OCR fallback remains available for unsupported semantic matches.

## Matching algorithm and thresholds

`FuzzyMatchEngine` is pure Kotlin with no additional dependency. It normalizes Unicode, case, punctuation, whitespace, harmless articles and UI words. A deliberately small vocabulary handles established Search/Find/magnifying-glass, Notifications/Alerts, Messages/Inbox/DMs, Reels, Menu/Options and Back/Return concepts. Actual accessibility labels remain the source of truth. No contact-name exception or assumed Instagram Direct-to-Send mapping is hardcoded.

Exact normalized labels receive score 1. Other candidates use a bounded composite:

| Component | Weight |
|---|---:|
| Jaro-Winkler character similarity | 25% |
| Symmetric best-token similarity | 20% |
| Normalized Levenshtein similarity | 15% |
| Prefix similarity | 15% |
| English phonetic similarity | 10% |
| Action/role context | 15% |

Scores stay within 0–1. The default minimum is **0.75** and the default winner margin is **0.10**. Settings allow a threshold of 75–100%, margin of 5–30%, fuzzy on/off, clarification on/off and selected-control announcements. Turning clarification off refuses an ambiguous target; it does not enable arbitrary selection. Exact matches outrank approximate alternatives. Multiple exact controls still require clarification. Very short approximate requests and unrelated character matches are rejected.

The actual default computed score for `Mune` against `Muneeb` is **0.8125 (81.25%)**. Against both `Muneeb` and `Muneer`, the same truncated request ties, so Mate asks which one. `Muneeb` spoken exactly takes precedence over approximate alternatives. The tests also cover notification/Notifications, settin/Settings at matcher level, profil/Profile, reel/Reels, mesage/Messages, searc/Search and Jon/John. Execution still enforces the Settings block independently of matcher plausibility.

Only relevant visible enabled actionable candidates are ranked. Input-role requests prioritize editable controls. Sensitive or unlabeled controls require confirmation; uncertain fuzzy matches cannot automatically authorize consequential actions. State commands inspect current checked state before acting, and already-correct switches are left alone.

## Explorer, numbered overlay and aliases

The chat drawer includes **Screen Explorer**. It shows the last captured external application, count/status, names, roles, aliases, action examples, position, recent actions and heard/matched/confidence feedback. It clearly labels the inventory as a last external capture because opening Mate itself changes the foreground app.

For live interaction over another app, use the optional floating **Explore** button, say “Screen Explorer”, or press Mate's existing accessibility shortcut when no reviewed screenshot task is pending. The floating panel provides Refresh, Read, Numbers, Hide numbers, Close, current controls, recent results, fuzzy toggle and threshold adjustment. The floating entry is optional in Agent settings and can be hidden by a long press.

Numbered badges are a lightweight non-focusable, non-touchable accessibility overlay. They use actual control bounds and current display coordinates, account for overlay origin/insets, have high contrast and do not intercept normal taps. They are excluded from the target inventory. Numbers include unlabeled controls without inventing names. Rotation removes old mappings and closes the floating panel; a new Show/Refresh recreates the inventory in the new orientation.

Every number binds to one snapshot fingerprint, package, window, tree path and element identity. Changes hide/invalidate the mapping rather than silently reassigning an old number to a different item. Say “Refresh buttons” after navigation or scrolling. Immediately before dispatch, Mate revalidates the current element. Meaningful accessible changes or focused/checked state are checked after dispatch, with stable samples. If completion is not observable, the action is recorded as unverified and is not repeated automatically.

Long-press a labelled item in the floating panel to save a custom spoken alias when the app exposes a stable resource identity. Aliases are scoped to app version, resource, role and exact current label using a hashed identity, not coordinates. Unknown/unstable controls refuse persistent aliases. Remove one control's aliases from its alias dialog, or clear custom aliases in Agent settings. This is explicit user-authored configuration; normal snapshots and contact-name match feedback stay in memory.

## Voice-session changes

The command-start default is **10,000 ms**, configurable from 5 to 20 seconds. It begins with microphone readiness, not at acknowledgement start or before the recognizer opens. Once speech begins, the start deadline is cancelled and the utterance can finish beyond ten seconds. A separate 120-second recognition watchdog bounds a stalled utterance.

Provider silence timing remains the independent existing preference (default 1,200 ms). Query preparation/finalization and Google/Gemini response waits remain separate. A no-speech recognizer result/error can trigger a bounded restart only after that recognition session finishes, preserving the original readiness deadline. Stale callbacks are ignored through client/session identity checks. Normal timeout returns to quiet Vosk wake waiting without switching activation off.

During execution, Mate listens for Stop and Go to sleep. During spoken output it uses the more specific “Stop reading” phrase, preserving the existing restriction rather than listening for single-word Stop or Sleep that can be misheard from its own voice. If its output itself contains “stop reading”, voice interruption is not armed for that output; the visible Stop control and notification remain available. This restriction was retained after a broader interruption vocabulary caused self-interruption during regression tests. OEM recognizer, microphone and power-management behavior still applies.

## Execution, privacy and history

Multi-step parsing accepts supported comma, and, then and and-then boundaries, with at most five actions. Literal Type/Search/Gemini payloads retain their existing meaning. After app launching, Mate waits for three stable screen samples within a bounded four-second preparation interval. Already-selected or already-focused controls report that state without unnecessary activation. Each step completes or reports uncertainty before the next; failures, ambiguity and unverified outcomes stop the plan. Remaining steps are not guessed while awaiting clarification.

The shared ActionOrchestrator handles panel actions, typed commands and voice commands. Clarification is package/screen-bound and expires, with corresponding task history. New unrelated commands can supersede pending selection. Request IDs and recognizer generations prevent replay from duplicate callbacks. Stop cancels remaining work; an already-dispatched external action cannot be rolled back.

Screen inventories, contact labels, matching feedback and recent Explorer actions are memory-only. Persistent screen-task history records generic status, action type, time, target package and steps rather than copying discovered contact names or inventories. Existing intentional Google/Gemini query history behavior is unchanged. No real message, payment, purchase or security change is needed for validation.

## Source changes

| Area | Added or extended files |
|---|---|
| Pure matching and timing | `engine/commands/src/main/kotlin/dev/mate/commands/FuzzyMatchEngine.kt` |
| Parser and typed commands | `engine/commands/src/main/kotlin/dev/mate/commands/AgentCommand.kt` |
| Discovery and aliases | `app/src/main/java/dev/mate/assistant/ScreenUnderstandingEngine.kt`, `ScreenElementAliasResolver.kt` |
| Explorer and display | `ScreenExplorerController.kt`, `NumberedActionOverlay.kt`, `ScreenExplorerPanel.kt` in the same app Kotlin directory |
| Existing execution/service | `ActionOrchestrator.kt`, `AccessibilityEngine.kt`, `MateControls.kt` |
| Existing voice | `VoiceInput.kt`, `BroVoiceService.kt`, `QuietWakeListener.kt` |
| Preferences/UI | `AgentPreferences.kt`, `AgentSettings.kt`, `MainActivity.kt` |
| Service events/version | `app/src/main/res/xml/mate_controls.xml`, `app/build.gradle.kts` |
| Tests | `ScreenIntelligenceTest.kt`, `Prompt04DeviceTest.kt`, `ScreenAppDeviceTest.kt`, `ExplorerFixtureActivity.java`, extended `VoiceDeviceTest.kt`, test manifest |
| Documentation | This report, Prompt 04 baseline, README, build guide and voice guide |

## Validation — completed 2026-11-04

**19 JVM tests and 20 device tests passed across the final functional checks.** The connected C51 runs Android 14. Builds used the installed Gradle wrapper, Android SDK 34 and Android Studio JBR. Earlier failures were corrected and are not counted as passes. The work reused short test batches because this USB connection previously failed during long streamed installations.

| Check | Result | Evidence |
|---|---|---|
| Unchanged baseline | Build and command tests passed | `prompt04-baseline.log` |
| Final application and test builds | Passed | `prompt04-build.log`, `prompt04-tests-build.log` |
| Pure command/matching/timing tests | 19 passed, zero failures/errors | `engine/commands/build/test-results/test/TEST-*.xml`: AgentParserTest 3, CommandsTest 6, PhoneActionsTest 4, ScreenIntelligenceTest 6 |
| Snapshot, fuzzy selection, ambiguity, privacy, numbered mappings, dialog, rotation, confirmation, custom aliases and both Explorer interfaces | 7 passed, 41.342 s | `prompt04-core-final.log` |
| Check/uncheck, idempotent checked state, radio selection, expand/collapse | 1 passed, 6.934 s | `prompt04-state-final.log` |
| Installed-app opening/closing, Settings denial, gestures, staged query, deduplication and generic submission confirmation | 4 passed, 33.640 s | `prompt04-actions-final.log` |
| Voice service outside Mate, Off, multiple commands, renewed wake and Go to sleep | 2 passed, 55.106 s | `prompt04-voice-final.log` |
| Ready window at zero/six/nine seconds, inactivity expiry and offline male synthesis | 2 passed, 65.892 s | `prompt04-timing-final.log` |
| Real WhatsApp, Instagram, Chrome and Google discovery, with safe conditional navigation | 1 passed, 27.695 s | `prompt04-apps-final.log` |
| History/text regression and actual Google/Gemini questions/answers | 3 passed, 47.829 s | `prompt04-query-final.log` |
| APK signature and ZIP alignment | Passed | Android Build Tools 34.0.0: `apksigner verify`, `zipalign -c -p 4` |

Device test counts are cases, not a count of every assertion or spoken phrase. Accepted transcripts were supplied to the real voice-service handler for repeatability; timing checks also waited against the actual microphone-ready lifecycle. They do not establish human acoustic recognition accuracy. The pure timing model verifies that an utterance already started is not cut off by the command-start deadline.

The final app-discovery batch found 36 WhatsApp controls, 36 Instagram controls, 28 Chrome controls and 23 Google controls on the observed screens. Those counts are observations, not fixed UI definitions. WhatsApp exact and partial self-chat selections were additionally verified by the message composer appearing. No message text was entered or sent there.

An earlier real-app run with Instagram's 29-control layout verified selection of Search by name, `open Instagram, then click Search`, and numbered Search selection. A later layout exposed no unique generic Search candidate, so the last repeat validated discovery and deliberately did not guess that navigation. Google likewise had no unique generic Search label in that last discovery view; the dedicated Google query adapter separately passed its real search test. Dynamic layout differences and ambiguity are reported rather than counted as successful clicks.

Google/Gemini tests submitted harmless questions such as “what is wood” and “what is a computer”; they may remain in those apps' histories. Purchases, transfers, permission/security changes and real message sending were not exercised. Generic submission and consequential confirmation checks used local fixtures.

Visual QA inspected fixture-only captures of the numbered overlay, floating panel and in-app Explorer. Screenshots were captured synchronously before closing the interface. The floating panel was also asserted to be attached to a real accessibility window. See [numbered badges](prompt04-overlay.png), [floating Explorer](prompt04-floating-panel.png) and [in-app Explorer](prompt04-inapp-panel.png).

## Acceptance mapping

| Criterion | Implemented and verified coverage |
|---|---|
| AC-01 | Permitted current-screen inspection; fixture and real-app discovery |
| AC-02 | Visible metadata/actions extraction, labelled and unlabeled controls |
| AC-03 | Exact named selection, parent-row activation and real self-chat composer verification |
| AC-04 | 75% composite threshold with 10% default margin; boundary/disabled/invalid tests |
| AC-05 | Unique Mune → Muneeb fixture activation; actual score 81.25% |
| AC-06 | Prefix, spelling, singular/plural and phonetic examples; Profile typo on device |
| AC-07 | Ordered launch/selection parser cases and actual Instagram compound flow; real WhatsApp exact/partial self-chat checks |
| AC-08 | Concise discovered-name response through the existing shared speech pipeline |
| AC-09 | Drawer and floating Explorer, custom aliases and matching settings |
| AC-10 | Real window-bound numbered overlay, visually inspected |
| AC-11 | Current mapped selection; old mappings rejected after changes and app switching |
| AC-12 | Configurable ten-second start window; zero/six/nine-second and expiry checks |
| AC-13 | Real Google/Gemini query regression; separate silence and response timing preserved |
| AC-14 | Event invalidation, refresh, scrolling, dialogs and rotation checks |
| AC-15 | Equal/near candidate clarification and numbered follow-up |
| AC-16 | Uncertain sensitive fuzzy target refusal and local confirmation checks |
| AC-17 | Original commands, voice, Room history, gestures, launch and query regression |
| AC-18 | Build/test records, actual device evidence and qualifications in this report |

Settings-navigation examples remain excluded by the user's instruction, including the example after an eight-second pause. The delay is supported; opening Settings is denied.

## Installed release and cleanup

`A:\Projects\Mate Agent\Mate-0.6.0.apk` is **86,917,517 bytes** (about 82.89 MiB), version name **0.6.0**, code **12**. This is a private debug-signed APK. SHA-256:

```text
A990690425B38A9C9DF4876A0F6EFB506990208F31E70A1737464F6C3B8F8A28
```

The installed `base.apk` on the C51 was independently hashed and matched this file exactly. Android's package manager confirmed version 0.6.0/code 12. The accessibility service was bound with an empty crashed-service list after cleanup.

The separate instrumentation APK was uninstalled. Mate was reopened, its previously granted screen-control selection was reconnected while preserving other selected accessibility services, and the original USB stay-awake value was restored to 0. The final rotation test restored the rotation preferences it captured. Voice activation remains controlled by the user's top-center toggle; enable it to begin a fresh Bro/Hey Mate session.

## Platform limits and remaining qualification

- Controls must be accessible and currently visible. Custom canvas content, protected windows, inaccessible WebViews and unknown icons can prevent discovery or activation. Mate reports a limitation instead of inventing UI controls.
- Snapshots are bounded, so “all buttons” means all captured relevant visible controls, not every hidden/off-screen action in an application. Dynamic app layouts can invalidate mappings frequently; refresh them.
- Fuzzy scores are similarity measures, not a statistical probability that an action is correct. Unique matches and confirmation gates remain necessary.
- Third-party app behavior varies by version/account/layout. Test evidence applies to the connected C51 and observed installed versions, not every device or screen.
- Accepted-transcript service tests verify lifecycle and timing, not a person's acoustic recognition accuracy. Long utterance protection is covered by timing-model tests; additional real spoken long-form and noisy-room trials remain appropriate.
- Long-duration battery/OEM screen-off behavior, TalkBack, other Android versions, provider model/language changes and broad custom-alias compatibility need further device qualification. English commands are supported; Urdu/Roman Urdu are not newly implemented.
- The APK remains a private debug-signed build. Production signing and public-store accessibility-policy review are separate distribution work.

## Android references

Public APIs and recognition lifecycle constraints were checked against the primary Android references: [AccessibilityWindowInfo](https://developer.android.com/reference/android/view/accessibility/AccessibilityWindowInfo), [RecognitionListener](https://developer.android.com/reference/android/speech/RecognitionListener), and [SpeechRecognizer](https://developer.android.com/reference/android/speech/SpeechRecognizer).
