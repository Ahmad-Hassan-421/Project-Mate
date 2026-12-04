# Mate · Prompt 06 phase-by-phase re-verification

The corrected attachment matches the previously implemented Prompt 06. The baseline was Mate 0.8.0 on the Android 14 C51. The user's current navigation preference remains active. Left and Right move between pages and Up advances the feed. Android Settings remains protected.

| Phase | Result and evidence |
|---|---|
| 1 · Baseline | Existing package, source, accessibility grant, test fixtures, settings, and history inspected. Offline build and the original 29 JVM tests passed. |
| 2 · Vertical scrolling | Two C51 tests passed, covering horizontal pager and vertical list movement plus three Up and three Down movements in Instagram Reels. |
| 3 · Recognition | The user confirmed both battery and time answers through the C51 microphone. The device also passed the synthetic decoder benchmark. The revised parser can recover one unambiguous low-risk intent from recognition alternatives. The JVM tests cover disagreement and high-impact alternatives. |
| 4 · Voice delay | Device case passed for immediate, six-second, nine-second and timeout paths. Seven opening-to-ready intervals were 165–341 ms, with a 255 ms median. These intervals exclude spoken acknowledgement and are not first-attempt accuracy measurements. |
| 5 · Natural-speed voice | The existing offline male engine generated a valid audio file on the C51. The configured default is 1.0×. |
| 6 · Automatic reading | Google Search and the installed Gemini app both returned answers and started automatic speech. Cancellation passed. |
| 7 · Barge-in | Two device cases passed for recognized-transcript interruption, acknowledgement, ready-state handoff, and cancelling speech and scrolling. The final 0.8.2 live C51 trial also passed during real playback. |
| 8 · Listening feedback | The background listener passed. Mate's local PCM path defaults to silent feedback. Android-provider tones remain provider-controlled. |
| 9 · Background activation | A new 65-second C51 standby fixture passed with no transition into command listening. This is one quiet standby trial. |
| 10 · Sleep | Device test passed for persisted Off, service shutdown, a rejected wake after shutdown, and manual reactivation. |
| 11 · Communication authorization | Device consent and revocation plus JVM tests for ambiguous recipients and duplicate dispatch passed. All outgoing-action tests were simulated. |
| 12 · Show Names | Device test passed for rendering and hiding labels on accessible controls. |
| 13 · Show Buttons | Two C51 cases passed for numbered selection, stale-number rejection, rotation, and unlabeled-action confirmation. |
| 14 · Settings | C51 gear navigation and preference consent passed. |
| 15 · Catalog | Every catalog example resolved to a parser action. The C51 filtered for Undo and returned to Settings. |
| 16 · UI | Reviewed current C51 screenshots and passed the Quick Controls and long-transcript fixture. |
| 17 · Splash | Removed the static artwork from Android's starting window. The C51 showed the plain launch handoff, the native animation, then Home. Warm return skipped the animation. [Animation](mate06-recheck-motion.png) · [Android handoff](mate06-recheck-system.png) |
| 18 · Utility commands | Three C51 cases passed for preview, diagnostics, pause, resume, privacy, bookmarks and Undo. |
| 19 · Security | Audited the APK's permissions, component declarations, protected-window checks and backup policy. Android Lint passed with zero errors. No complete vulnerability scan was run. |
| 20 · Architecture | Gradle projects and runtime dependencies resolved. Command recognition, Android actions, and UI remain separate responsibilities within the existing modules. |
| 21 · Regression | All 30 JVM tests and 12 C51 regression cases passed. Device coverage included selection, rotation, forms, continuous reading, and confirmed and query-specific submission. |
| 22 · End-to-end | Three C51 cases passed for app launch, Spotify search and WhatsApp self-chat navigation. Earlier device results cover Reels, automatic reading, sleep, overlays and the splash. The final live C51 trial stopped reading and launched WhatsApp. |
| 23 · Acceptance | Recorded all 38 criteria below with the available evidence and remaining live checks. |
| 24 · Ordered verification | Cross-checked the sequential device, JVM, and build logs. The splash uses the retained screen captures as evidence. |
| 25 · Handover | Updated acceptance, testing instructions, practical limitations, and architecture references are recorded in this report. |

## Acceptance criteria

| ID | Status | Evidence |
|---|---|---|
| AC-01 | VERIFIED PASS | Fixture, Instagram feed, and three Up plus three Down actions in Instagram Reels passed. |
| AC-02 | VERIFIED PASS | Axis coordinates were tested and the horizontal pager and vertical fixture checks passed. |
| AC-03 | IMPLEMENTED — DEVICE TEST PENDING | The user confirmed two live fact replies and, after the recognition update, a first-attempt WhatsApp launch during live interruption. Earlier attempts through the bundled recognizer failed to resolve the spoken app name. A controlled accuracy benchmark across environments remains open. |
| AC-04 | IMPLEMENTED — DEVICE TEST PENDING | The C51 measured seven opening-to-ready intervals of 165–341 ms, median 255 ms. A like-for-like before and after benchmark remains open. |
| AC-05 | VERIFIED PASS | Default configured rate is 1.0×. Offline synthesis produced audio on the C51. |
| AC-06 | IMPLEMENTED — DEVICE TEST PENDING | Engine and installed voices can be selected and previewed. Listening comparisons across voices remain open. |
| AC-07 | VERIFIED PASS | Google’s readable result triggered speech on the C51. |
| AC-08 | VERIFIED PASS | Gemini’s completed answer triggered speech on the C51. |
| AC-09 | VERIFIED PASS | Recognized-transcript interruption and cancellation passed. On the final build, the user spoke Bro during playback, heard Yes sir, and opened WhatsApp on the first attempt. Instrumentation independently confirmed the foreground app. |
| AC-10 | VERIFIED PASS | The local PCM path uses silent feedback by default. Android speech-provider audio cues are managed by the selected provider. |
| AC-11 | IMPLEMENTED — DEVICE TEST PENDING | The C51 stayed in wake-only standby for 65 seconds in a quiet trial. Extended noisy standby remains open. |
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
| AC-37 | VERIFIED PASS | Open live audio, accessibility compatibility, layout, and communication checks are recorded here and in the engineering report. |
| AC-38 | VERIFIED PASS | Device, security, live communication, and audio limits are documented. |

## Technical handover

- The JVM command module owns parsing, the feature catalog, matching, and policy logic. The Android app owns recognition, speech output, data, UI, and accessibility workflows. Start with the existing command registry and route a new action through the corresponding Android handler.
- Accessibility is user-enabled. Voice activation starts from Mate while the app is visible, and the microphone notification exposes Off. Real communication requires separate consent and a verified recipient. External page contents are read as data.
- Run the unit suite with .\gradlew.bat --offline :engine:commands:test. Build and run the APK and instrumentation using [BUILD_AND_RUN.md](../BUILD_AND_RUN.md) and scripts/run-phone-tests.ps1.
- Device results describe the realme C51 on Android 14 and its installed app versions. Check new app versions against accessibility changes. Comparative accuracy across environments, real outgoing communication and broader display testing remain outstanding.
- See the [original engineering report](PROMPT06_ENGINEERING_REPORT.md) for retained architecture, screenshots, earlier test details, and baseline release notes. The acceptance table above supersedes older observations where re-verification produced newer evidence.

## Mate 0.8.1 device update

- The C51 identifies NayaPay as `com.nayapay.app`. The package and common spoken spellings are protected by the same launch and screen-control policy as Android Settings. Two C51 tests checked the refusal text, unchanged foreground during denied commands, the protected-window boundary, and successful unrelated launches. See `prompt06-nayapay.log`.
- Mate bundles the previously used British English male model and native runtime on arm64. It preserves voice previews, speech speed, pitch, cancellation and the Android speech-engine option. The packaged notices record the component sources and attribution.
- The first integrated APK was `Mate-0.8.1.apk`, version code 15. Its installed base APK on the C51 matched SHA-256 `3c6b55b1769dba9524f2103091a1614f40e513f44d1a018852b5230f0f555cc2`. Its lint run reported zero errors and 42 warnings.
- The embedded voice passed playback and cancellation before the standalone TTS Engine was removed from the C51. Android's package manager confirmed its removal. See `prompt06-embedded-final-pre-removal.log`.
- Five tests passed with the old engine absent. They covered embedded playback at normal and adjusted speed and pitch, cancellation and replacement speech, wake and follow-up replies, recognized-transcript interruption, Google and Gemini automatic reading, and NayaPay denial. See `prompt06-embedded-post-removal.log`.
- The user confirmed that live “Bro” stopped speech on 0.8.1. The follow-up was recognized as an app-opening command, but the app name did not resolve. See `prompt06-embedded-live-barge.log`.

## Mate 0.8.2 recognition update

- The device support probe reported one installed Android on-device model, `en-US`. Automatic command recognition now uses an installed matching language, falls back to another installed English locale when needed, and uses Mate's own recognizer if Android is unavailable. Wake and interruption still use Mate's local listener.
- An early C51 no-match callback could end the command window after about five seconds. Mate now transfers the remaining time to its quiet local capture after an early provider failure. The same deadline applies when using the Speak button.
- Known WhatsApp pronunciations are matched only against the installed WhatsApp package when no actual installed app name already matches. Alternatives are grouped by their verified package so equivalent transcripts do not create a false ambiguity.
- The final `Mate-0.8.2.apk` uses version code 16. The signed, aligned APK matched the installed base APK SHA-256 `43b148577ca14412473889f54daa69e1a485bfc155db7c279a4fdd4054d84106`. The final build passed the JVM suite and Android Lint reported zero errors and 42 warnings.
- The C51 passed both the Android recognition support check and direct microphone readiness check. The live trial subsequently confirmed that Mate heard Bro during playback, stopped reading, said Yes sir, and opened WhatsApp on the first spoken follow-up. Android logs confirmed the `en-US` on-device provider handled the command, and instrumentation confirmed WhatsApp in the foreground. See `prompt06-082-provider-fixed-readiness.log` and `prompt06-recheck-082-provider-live.log`.
- On the final APK, the C51 passed the six- and nine-second command-start checks, timeout-to-standby, embedded playback and cancellation, microphone readiness, and NayaPay denial. An unrelated app launch was blocked when the device locked during that batch. See `prompt06-082-window-fix-regression.log`.
