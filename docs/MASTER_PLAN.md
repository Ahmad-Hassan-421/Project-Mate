# MATE | Android implementation plan

## First release decision

Build a private, English-first Android assistant for a user holding an unlocked phone. The first installable slice should let someone decline every optional permission, type “What time is it?”, read the local time, close MATE, and reopen that exchange from History. The next slice should launch an installed app by name in airplane mode. These two journeys exercise the product before microphone or accessibility access enters the design.

The workspace started empty. This plan defines engineering work and release gates. The worksheet records what has actually been verified.

## Architecture and ownership

Start with one Android application module and one pure Kotlin command module. Inside the app, group code by feature and Android adapter. Split additional Gradle modules when independent build or ownership needs justify it. Use Kotlin DSL, Compose Material 3, ViewModels with StateFlow, coroutines, Room, DataStore and Hilt. Choose minSdk 26 for adaptive icons, notification channels and java.time. At foundation time pin the supported stable Android Studio, JDK, Gradle wrapper, AGP, Kotlin, Compose and KSP combination and record the tested compile/target SDK.

| Boundary | Owns | Contract |
|---|---|---|
| app/ui | Home, Chat, History, Activity, Routines, Settings and onboarding | Collect immutable view state. Submit user intents with a stable request ID. |
| engine/commands | Normalization, alias tables, argument parsing, command definitions | Return a typed command, a clarification or an unsupported response. Preserve case and spacing inside dictated text. No Android or network dependency. |
| app/execution | Capability checks, confirmation, dispatch, cancellation and result recording | A command declares arguments, device needs, permissions, risk and verification rule. Serialize device mutations. |
| app/platform | Package manager, accessibility, voice, battery, clock, volume and scheduling | Translate framework results into observable outcomes, including refused, unavailable and dispatched but unverified. |
| app/data | Room entities, DAOs, migrations and repositories | Save user input and pending execution atomically. Save terminal result and assistant reply together. |
| app/preferences | Theme, language, retention, speech and permission explanations | DataStore stores preferences. Read live permission state from Android on resume. |
| future ai | Optional provider-neutral backend | Only unknown requests explicitly submitted online may leave the device. Validate proposed tools against the same local registry. Keep provider keys server-side. |

## Execution and recovery

Typed and final speech transcripts use the same parser. Strip a leading “Hey Mate” and normalize command words. Resolve app aliases against launchable activities. If two apps match “Camera”, show both labels before launching. If none match, explain which target is missing. For a launch request, report “Launch requested” unless independent evidence confirms the foreground transition.

Persist Pending → Running → Completed, Failed or Cancelled, with Awaiting Confirmation before sensitive actions. Record dispatch evidence separately from outcome confidence. A repeated request ID returns its stored result. A new deliberate repeat receives a new ID. After process death, mark interrupted runs with unknown outcome and require a fresh user action before retrying an external effect. Cancel between routine steps and on service loss. A timeout after dispatch must preserve uncertainty.

## Local data

Conversation (id, title, updatedAt) owns Message (id, conversationId, role, body, createdAt). TaskExecution has a unique requestId, originating messageId, command type, redacted summary, mode, status, start/end, result and failure reason. TaskStep stores order, action and evidence. Index messages by conversation/time and runs by status/time. Page both histories. Rename and search locally. Confirm destructive history actions and define cascading deletion for messages and linked runs.

Reminder stores local time intent, zone, resolved instant, schedule revision, delivery state and completion. Note stores user-authored content. Routine owns ordered RoutineActions with typed arguments. Reminders and notes remain independently editable when a conversation is deleted. Use Room transactions and schema migration tests. DataStore holds retention and appearance. Export only the selected records through the system document picker.

## Android capabilities and constraints

| Capability | Implementation decision | When unavailable |
|---|---|---|
| Apps and settings | Query launcher activities with scoped manifest visibility. Resolve aliases, Settings actions and return-to-MATE intent from a user interaction. | Offer an app choice, general Settings, or an explicit unavailable result. |
| Home, Back, Recents, notifications, quick settings | User enables the accessibility service in system Settings. Inspect available global actions where supported. | Keep typed local commands available. |
| Click, long press, scroll, swipe and field editing | Resolve fresh nodes by action, label, description and field type. Prefer semantic actions. Bound gesture fallback to current window and observe callback/event. | Refuse ambiguous, secure, password and unsupported targets. Never automate system consent. |
| Cross-app invocation | Prototype an explicit accessibility shortcut or service button that selects an approved command while the target app is foreground. Capture target identity and revalidate after the chooser closes. | A command typed in MATE cannot assume the previous app is still active. Block if the target changes. |
| Time, date, battery, volume, torch | Use local clock/zone, battery status, AudioManager and CameraManager. Check hardware availability and access. | Explain restricted or busy devices and preserve actual result. |
| Reminders | Persist before scheduling, use inexact alarms by default, request notification permission when needed, reconcile after reboot/time changes. Use stable identity and revision to suppress stale delivery. | Show saved reminder plus delivery limitation. Never promise minute-exact delivery. [Android alarms](https://developer.android.com/develop/background-work/services/alarms) |
| Push-to-talk | On API 31+ check on-device recognition availability and use the on-device factory. Check locale/model support where available. Use an installed offline TTS voice. Destroy recognizer on exit. | Missing model, older OS or microphone denial returns to typing. [SpeechRecognizer](https://developer.android.com/reference/android/speech/SpeechRecognizer) |
| “Hey Mate” | Evaluate a licensed local keyword engine during a visible, user-started session. Compare battery drain, false triggers, lock-screen behavior and OEM process killing. Evaluate VoiceInteractionService and the user-selected assistant role separately. | Ship push-to-talk until a bounded activation mode is verified. Background microphone access requires its own feasibility review. |

## Interface and privacy

Use the supplied cyan and silver ribbon as MATE’s visual anchor. Keep the launcher mark centered across masks, and use MATE as the Android label. Use navy surfaces in dark mode, pale neutral surfaces in light mode, and reserve emerald for verified completion. Pair color with text and an icon. Verify large fonts, TalkBack order and touch targets.

Home exposes typed input first, a microphone button with availability text, service status and recent local activity. Chat shows timestamps, clarifications, confirmations and result cards. History supports search, reopen, rename, deletion and confirmed clearing. Activity shows attempts, duration, mode, status and details. Keep scheduled reminders in their own view. Routines preview ordered actions and stop on failure. Settings controls retention, export, deletion, speech, theme and permissions. Onboarding can be skipped and explains each permission at its point of use.

Treat screen text as untrusted data. Never persist node trees, clipboard values, password/OTP field contents or raw audio. Redact text-operation payloads before writing messages, task summaries, logs or exports. Store private files in the app sandbox, exclude assistant data from backup by default, and review Keystore-backed encryption against the chosen threat model. The offline build should omit INTERNET. Require fresh confirmation for destructive actions and sharing. Exclude payments and autonomous messaging from the prototype. Review accessibility distribution policy separately before public release.

## Delivery gates

1. **Foundation and interface.** Install a debug build, inspect launcher masks, complete optional onboarding and navigate seven screens with real empty states.
2. **Persistence.** Create a conversation, restart the process, reopen it and verify deletion and migrations.
3. **Offline core.** Pass deterministic parser tests and the airplane-mode text and launch journeys.
4. **Device interaction.** Qualify accessibility commands against a controlled fixture app. Repeat with service disabled, target changed and device locked.
5. **Voice.** Qualify a physical device with an English model in airplane mode. Record OS, locale and recognition engine. Repeat without the model.
6. **Personal tasks.** Verify reminder delivery, edits, reboot reconciliation, notes and a cancellable approved routine.
7. **Private pilot.** Attach build logs, permission-denied results and device evidence to the worksheet. Keep blocked hardware tests visible. Defer cloud providers, multilingual recognition and persistent wake word pending separate gates.
