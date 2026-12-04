# Mate 0.8.0 · Phase 06 engineering report

## Release scope and baseline

Mate retains package `dev.mate.assistant`, the existing Room schema, launcher artwork, and prior app data. Version code advances from 13 to 14. The workspace did not contain Git metadata, so the rollback point is the source archive `prompt06-source-baseline.tar.gz` and the existing `Mate-0.7.0.apk`. The offline baseline build passed. Two baseline C51 cases passed for Instagram feed movement and injected voice follow-up. See `prompt06-baseline.log` and `prompt06-phone-baseline.log`.

## Bugs and corrections

| Reported behavior | Finding from inspection or baseline | Phase 06 change |
|---|---|---|
| Up and Down can move horizontally | Phase 05 coordinates already moved on the correct axis. Its generic accessibility forward and backward branch could select containers without a proven vertical orientation. The baseline Instagram Home test passed, so the reported misrouting was not reproduced there. | `GestureDirection` separates axes. `AccessibilityEngine` prefers a direction-specific action or a known vertical container, then dispatches a 60% vertical fallback with constant X. It checks visible change and rejects contradictory scroll-delta evidence when Android supplies it. |
| First instruction is missed or delayed | Phase 05 used different microphone providers for wake and command, a fixed 650 ms delay after TTS, and up to four Android recognition restarts. In the previous live test the first time question was rejected and its repeat succeeded. | `BroVoiceService` and `QuietWakeListener` use the preloaded bundled Vosk model and one serialized PCM capture path by default. Readiness follows actual recording startup. A full decoder keeps the complete command, and a restricted decoder helps with short commands and wake words. Android on-device recognition remains selectable. Automatic mode can use it after the next explicit wake when the local engine rejects a multiword transcript. Rejected audio does not start speech or extend the current command window. |
| Repeated listening cue and unexpected wakes | Mate had no separate ready-beep asset, but Android's provider could play a cue when it reopened. Phase 05 also accepted a partial limited-grammar wake match. | Default local capture uses visual feedback with no app-generated sound. Haptic feedback, sound and floating transcript text are opt-in. Wake decisions use finalized, confidence-filtered recognition with one command window at a time. A timed-out command session returns to standby when activation remains on. |
| Sleep leaves the toggle on | Phase 05 deliberately restarted a wake-only listener after sleep. | Sleep disables the runtime and persisted activation state, stops speech and capture, releases the microphone foreground service, and requires a manual restart. Pause is separate and exposes Resume in Mate. |
| Voice sounds too fast | The previous stored speed could be above 1.0×. The APK had an adjustable TTS rate and a single explicitly bound voice engine. | `MateSpeaker` starts the new speech-rate preference at 1.0×. Settings offers available installed speech engines, voice selection, preview, language, pitch and offline filtering. The C51 exposes Google TTS and the installed sherpa-onnx voice pack. Android voice metadata does not encode gender reliably. |
| Google/Gemini output sometimes needs a separate Read | Phase 05 already prepared a reader from the reply. Completion remained dependent on app state and the generic reader switched to generic screen text after scrolling. | `QueryController` supplies its result adapter to `ContinuousScreenReader` for subsequent pages, uses an explicit validated-network permission, and retains completion gating. Typed and spoken results share prepared playback and cancellation. |
| Interruption can drop the new instruction | Previous barge-in used a small grammar limited to standalone keywords and could not retain a prefixed instruction. | Where echo cancellation is available, barge-in accepts finalized standalone keywords or a complete wake-prefixed instruction and cancels the old reader, TTS and task before acting. Restricted Stop reading remains available as a fallback. |
| Labels can obscure a nearby row | The original badge system considered collision but positioned only numbered labels. The initial Phase 06 screenshot exposed a row-association issue with centered labels. | Number and name layers share `OverlayAnchorResolver`. Name labels omit editable fields. Wide rows use a side anchor inside the row. Names refresh in the same window and clear when it changes. Numbers preserve snapshot-bound activation and expire after a screen change. Dense layouts offer the complete list through Screen Explorer. |

## Communication and security

**Send Messages & Calls** defaults off and requires touch consent to enable. With it off, an exact WhatsApp request requires Mate's review dialog. With it on, an explicit request can proceed after Android, foreground package, verified contact picker, exact unique recipient, window, composer or call control, revocation, and duplicate checks. Recognizer alternatives and fuzzy matching do not authorize communication. WhatsApp message text is entered literally, an existing draft prevents replacement, and a stale or uncertain action is never retried automatically. Dispatch cooldown retains salted digests in memory for 30 seconds. Delivery and call connection depend on what WhatsApp exposes. A direct number opens the Android dialer for user confirmation. Mate does not request direct phone-call permission. [Android phone intents](https://developer.android.com/guide/components/intents-common#Phone)

The simulated tests use invented recipients, policy checks and a counter for dispatch. The Settings test exercises consent and revocation without invoking the adapter on any real contact. Live outgoing messages and calls were deliberately excluded from testing.

The merged manifest is audited for microphone foreground access, notification display, optional haptics, and connection status for external query apps. Launcher app visibility is expressed through Android queries. The main launcher activity is exported and its optional Settings extra only changes navigation. The microphone service is private and non-sticky. The accessibility service is guarded by Android’s binding permission. Pending intents are immutable. Backup and cleartext traffic are disabled, and Mate requests no direct Internet, contact, SMS, phone-call or overlay permission.

Protected Android Settings, credential windows and locked screens remain outside screen automation. Privacy Mode suppresses transcript previews, name labels and screenshot review, clears temporary state when changed, and records task metadata for new exchanges. It does not erase older chat history. The user can delete existing history separately. Reading bookmarks retain only a session window identity and a passage hash. Screen text and AI responses flow to extraction and speech rather than to the command parser.

Mate uses deterministic command rules. The private APK does not claim the Android accessibility-tool designation. A future Play submission requires review of the listing, disclosure, consent and declaration requirements. [Google Play AccessibilityService policy](https://support.google.com/googleplay/android-developer/answer/10964491?hl=en)

## Interface and animation

The top-right gear opens Settings. Features is searchable and returns to Settings. It is generated from `CommandRegistry`; unit tests verify that catalog examples resolve through the real parser. Chats, history deletion, Activities and Screen Explorer remain accessible. Voice and app behavior options are grouped into Voice & listening, Automation & security, Accessibility & display and General.

The Android system launch artwork remains intact. The custom 3,500 ms cold-start presentation is a Compose Canvas drawing of the same blue and silver orbital motif with cubic paths, a squircle frame, cached brushes and path geometry, vertical sine-based levitation, changing specular intensity and exactly 30 deterministic orbit particles. It stylizes the original raster’s interwoven geometry. The custom animation does not load that image. A timer and one crossfade replace the drawing with Home in the same activity. The animation uses a static frame when the Android animator scale is zero. [Android system splash behavior](https://developer.android.com/develop/ui/views/launch/splash-screen/)

## Architecture and handover

| Area | Ownership |
|---|---|
| Pure commands | `:engine:commands` owns parsing, catalog, axis math, fuzzy matching, communication validation and duplicate authorization. |
| Voice | `BroVoiceService` owns activation and turns. `QuietWakeListener` owns Vosk and PCM lifecycles. `VoiceSession` wraps the optional Android recognizer. `MateSpeaker` owns installed-engine selection and TTS. |
| Execution and screen | `ActionOrchestrator` routes validated intents. `AccessibilityEngine` and `MateControls` own platform operations. `ScreenExplorerController` and `OverlayAnchorResolver` own snapshot selection and placement. |
| Reading | `QueryController` prepares completed results. `ContinuousScreenReader` consumes scoped results and handles bookmarks and cancellation. |
| Communication | `CommunicationActions` owns the live WhatsApp and dialer adapter. It reuses the same accessibility checks and pure authorization rules. |
| Presentation and state | `MainActivity` owns navigation, `AgentSettings` owns preferences and Features, and `MateAnimatedSplashScreen` has no service dependency. `AgentPreferences` is the settings store. |

The existing app and command Gradle modules were retained. To extend a feature, add the command contract and parser example, route it through the appropriate owner, and test the target or failure before adding it to the release. Build with `gradlew.bat --offline :engine:commands:test :app:assembleDebug :app:assembleDebugAndroidTest`. Run device tests using `scripts/run-phone-tests.ps1` with an unlocked authorized device. Communication scenarios must use simulated recipients and actions.

## Verification and acceptance

### Rendered device screens

The C51 displayed the custom logo during the cold launch and Home afterward. Android reported 1,901 ms to its first cold activity frame and 78 ms for the hot return. The cold-start render sample contained 282 frames, 20 flagged as janky by the current Android metric (7.09%), and a 95th-percentile frame duration of 42 ms. The sample includes the activity transition and Home frames. It does not establish a steady 60 fps. [Cold splash](mate06-splash.png) · [Reduced-motion render](mate06-reduced.png) · [Home](mate06-home.png) · [Settings](mate06-settings.png) · [Features](mate06-features.png) · [Show Names fixture](mate06-names.png)

### Evidence boundaries

The C51 is an Android 14 device with the offline sherpa voice provider installed. The final build uses the existing private debug signature. Device instrumentation that passes a transcript checks routing and lifecycle. A synthetic PCM test checks decoder output. A laptop playback test and a human test exercise the physical microphone. These are reported separately.

Earlier Phase 06 candidates passed seven C51 cases including voice follow-up, full sleep and manual reactivation, the Settings-to-Features route, Show Names, Undo, reading bookmarks, privacy, and speech interruption. The larger candidate run confirmed automatic Google and Gemini speech through the installed apps. It exposed test failures in consent-switch discovery and two control fixtures. The final checks below supersede earlier results when those scenarios were rerun.

The two laptop-speaker trials did not wake the device. The user’s live trial woke Mate, produced unknown commands, and was unreliable. Stage diagnostics recorded two unrecognized commands and a battery classification during that trial. These observations do not establish reliable first-attempt recognition. The final changes added exact time/battery phrases to the constrained grammar, an Android-provider retry on the next explicit wake in automatic mode, an explicit standby status, and opt-in floating transcripts. No noisy-room, accent, or long-duration false-wake rate is claimed. [Android on-device recognition](https://developer.android.com/reference/android/speech/SpeechRecognizer) · [Vosk Android](https://alphacephei.com/vosk/android)

### Release evidence

| Check | Result |
|---|---|
| Build and command tests | The app and instrumentation APKs compiled. The 29 JVM tests passed, including catalog parsing, axis isolation, exact communication recipients, and duplicate dispatch simulation. See `prompt06-build-final-package.log`. |
| Android Lint | Two Android API-level errors were corrected. Lint passed on the packaged source with zero errors and 42 warnings. See `prompt06-lint-package.log`. |
| Dependencies and manifest | Runtime classpath inventory completed in `prompt06-dependencies.log`. Packaged permissions were checked with Android build tools. This is a dependency inventory and upstream review, not a complete vulnerability database scan. [Vosk releases](https://github.com/alphacep/vosk-api/releases) |
| App and reading regression | The six-case C51 group passed for Instagram feed, Spotify search, WhatsApp self-chat, scrolling the reading fixture, automatic Google and Gemini speech, and Privacy Mode with reading bookmarks. The click and numbered mapping cases also passed when isolated. See `prompt06-phone-release-apps.log` and `prompt06-phone-release-focused.log`. |
| Synthetic decoding | The bundled recognizer decoded all three direct-input synthetic samples on the C51. The initial test fixture supplied too little leading and trailing audio context and failed its wake sample. The revised fixture feeds 30 ms PCM frames with padding and records the resulting commands. This measures decoder behavior, separate from the physical microphone. |
| Packaged build on C51 | All five final targeted cases passed in 128.237 seconds. These cover Settings consent and revocation, three Up and three Down actions in Instagram Reels, the bundled decoder fixture, the six- and nine-second command-start checks, timeout, follow-up, sleep and manual reactivation. See `prompt06-phone-package.log`. |
| Actual speech | The laptop-speaker and live user trials failed the complete spoken sequence. A prior live wake-to-ready sample took 2,758 ms including acknowledgement speech. No cross-version median or first-attempt improvement claim is supported. |
| Outgoing actions | Policy and duplicate handling were tested with fictitious recipients and a simulated counter. No messages were sent and no calls were placed. |

### Acceptance matrix

| ID | Status | Evidence or remaining check |
|---|---|---|
| AC-01 | VERIFIED PASS | Fixture, Instagram feed, and three Up plus three Down actions in Instagram Reels passed. |
| AC-02 | VERIFIED PASS | Axis coordinates were tested and the horizontal pager and vertical fixture checks passed. |
| AC-03 | FAILED — REQUIRES FIX | First-attempt speech was unreliable in the actual user trial. Synthetic decoder results do not establish microphone accuracy. |
| AC-04 | IMPLEMENTED — DEVICE TEST PENDING | Removed the fixed post-TTS delay and added stage measurements. A comparable latency benchmark remains open. |
| AC-05 | VERIFIED PASS | Default configured rate is 1.0×. Offline synthesis produced audio on the C51. |
| AC-06 | IMPLEMENTED — DEVICE TEST PENDING | Engine and installed voices can be selected and previewed. Listening comparisons across voices remain open. |
| AC-07 | VERIFIED PASS | Google’s readable result triggered speech on the C51. |
| AC-08 | VERIFIED PASS | Gemini’s completed answer triggered speech on the C51. |
| AC-09 | IMPLEMENTED — DEVICE TEST PENDING | Injected interruption stopped playback and reopened a command window. Spoken barge-in during actual playback remains unverified. |
| AC-10 | IMPLEMENTED — DEVICE TEST PENDING | Local path defaults to visual feedback. Android-provider cues are controlled by that provider. |
| AC-11 | IMPLEMENTED — DEVICE TEST PENDING | Finalized wake checks and silent rejection guard are in place. Extended noisy standby was outside the test matrix. |
| AC-12 | VERIFIED PASS | The final C51 timing fixture passed the six- and nine-second start cases and returned to standby after timeout. |
| AC-13 | VERIFIED PASS | Injected sleep turns activation off and persists Off. |
| AC-14 | VERIFIED PASS | Device lifecycle test observed service shutdown and rejection of a subsequent injected wake. |
| AC-15 | IMPLEMENTED — DEVICE TEST PENDING | Consent and revocation UI, shared policy and duplicate tests passed. The real WhatsApp dispatch adapter remains awaiting user verification. |
| AC-16 | VERIFIED PASS | No real outgoing communication test was performed. |
| AC-17 | VERIFIED PASS | Show and Hide Names executed on an Android fixture. |
| AC-18 | VERIFIED PASS | The corrected anchor screenshot shows labels alongside their own rows. |
| AC-19 | VERIFIED PASS | Named and numbered screen-selection cases activated real fixture controls from command text. Physical voice remains subject to AC-03. |
| AC-20 | VERIFIED PASS | Numbered show, activate, stale mapping rejection and hide passed. |
| AC-21 | VERIFIED PASS | Existing badge workflow and orientation fixture passed in the candidate regressions. |
| AC-22 | VERIFIED PASS | The Home gear was rendered and opened Settings. |
| AC-23 | VERIFIED PASS | The grouped Settings screen rendered on the C51. |
| AC-24 | VERIFIED PASS | Command catalog rendered and each registered example parsed successfully. |
| AC-25 | VERIFIED PASS | Features returned to Settings in the C51 fixture. |
| AC-26 | IMPLEMENTED — DEVICE TEST PENDING | Home and settings screenshots reviewed. Broader device sizes and font scales remain open. |
| AC-27 | VERIFIED PASS | Compose Canvas logo, particles, and animation were rendered on the C51. |
| AC-28 | VERIFIED PASS | Original launcher artwork remains and the procedural logo retains the blue and silver orbital motif. |
| AC-29 | VERIFIED PASS | Cold splash, transition to Home, hot return and a reduced-motion render were observed. Process-restoration edge cases remain open. |
| AC-30 | VERIFIED PASS | Manifest, component, permissions, storage, dependency inventory and outgoing policy reviewed. |
| AC-31 | VERIFIED PASS | API guards, permission scope, backup and cleartext settings, and transcript exposure were addressed. Limits are recorded here. |
| AC-32 | VERIFIED PASS | Undo, Where am I, bookmark and privacy were exercised in the C51 fixtures. Preview, pause, and diagnostic text also use the existing command router. |
| AC-33 | VERIFIED PASS | Build passed with the existing two Gradle modules and separated feature responsibilities. |
| AC-34 | VERIFIED PASS | Earlier Android-control and reader suites covered prior capabilities. Audio limitations are recorded separately. |
| AC-35 | VERIFIED PASS | JVM, lint, and device runs were executed and their logs retained. |
| AC-36 | VERIFIED PASS | Available C51 interactions were exercised across local fixtures and installed apps. |
| AC-37 | VERIFIED PASS | Failed physical speech and all remaining checks are reported explicitly. |
| AC-38 | VERIFIED PASS | Device, security, live communication, and audio limits are documented. |

### APK

`Mate-0.8.0.apk` is an 88,553,196-byte private debug-signed APK. Version code is 14 and the package is `dev.mate.assistant`. The APK signature and alignment passed. The installed C51 base APK matched this file and Mate screen controls was bound with no crashed service. SHA-256:

```text
2D014C95D2BE0D8C7D90322E532959410EAE3AB9F46F9B1CBB90DAD883313774
```
