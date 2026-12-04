# MATE Prompt 03 implementation report

## Release and scope

Installed release 0.5.0 (version code 11) extends the existing native Kotlin and Compose application. It retains the launcher artwork, dark launch screen, chat drawer, local conversation and activity history, history deletion, installed-app launching, close-to-Home, quiet voice activation, five-second follow-up and offline male speech provider.

The user explicitly chose to keep Android Settings commands blocked on 2026-11-04. Settings-opening and Settings-navigation examples in Prompt 03 are therefore excluded. The denial remains “I dont have access to open this app”. Both **Bro** and **Hey Mate** are accepted wake phrases. English is the implemented command language.

The application uses a local deterministic parser and typed action plans. Optional cloud interpretation of unknown instructions remains unavailable because no provider backend or credentials are configured. Complex questions are routed to the installed Gemini application through explicit query commands.

## Commands and resulting behavior

| Say | What Mate does |
|---|---|
| Bro or Hey Mate | Acknowledges with “On your command sir”, then listens for an instruction |
| Go to sleep | Speaks the acknowledgement and turns voice activation off |
| Check battery, tell me the time, today's date | Returns local device facts without a cloud request |
| Open WhatsApp, open Chrome, launch Calculator | Resolves an installed launcher label or package and opens it directly through the authorized service |
| Close app, close Calculator | Checks the foreground target and returns to Home |
| Left, right, Mate go right | Performs a proportional horizontal swipe |
| Up, down, scroll down a little | Uses semantic scrolling first, then a proportional gesture if no semantic action is available |
| Back, home | Uses supported Android global navigation |
| Select notifications, click on the search icon, choose privacy | Ranks fresh accessible labels, descriptions, word matches and resource names, then activates a unique actionable target |
| Select | Waits for the element name in the next turn |
| Open profile | Opens an installed app with that name, or resolves the common in-app Profile role when no such launcher exists |
| Select the first result | Works when accessible heading and result-container metadata identifies the first result. Otherwise it reports no safe match |
| Type hello world | Appends the supplied literal text to the selected editable field |
| Replace with fresh text | Explicitly replaces the editable field's contents |
| Type | Focuses a unique/focused editable field and waits for dictation |
| Enter | Uses the supported editor action or a unique submit control. Generic submission requires confirmation |
| Search | Opens Google search and prepares its input for a later question |
| Search for what is wood | Enters the finalized query, submits once and reads available Google result text |
| Google what is a computer | Uses the same Google adapter |
| Look up what is a computer on Google | Uses the same Google adapter |
| Tell me what is a computer | Opens the installed Gemini app, enters and submits the question, waits for answer completion and reads available answer text |
| Check what is AI, see how a computer works, view information about AI, look for advantages of AI | Routes to Gemini while local facts such as check battery retain priority |
| Tell me | Opens Gemini and waits for the actual question |
| Read screen | Reads accessible text already exposed by the foreground app |
| Read more | Reads the next cached group of available lines from the same source application |
| Repeat | Repeats the last reading segment |
| Stop, cancel task | Cancels pending Mate steps and speech |
| Stop reading | Stops speech. The background voice service also listens for this restricted interruption phrase during output |
| Go back and scroll down | Executes an ordered, bounded compound plan, stopping if a step fails or cannot be verified |

Text payloads preserve case, punctuation, Unicode and line breaks. Command words inside a Type payload remain text. During a pending dictation/query turn, ordinary words are interpreted as the requested payload. Empty questions are not submitted.

## Cross-application control

The previous production service already operated on the current foreground window. It did not contain a test-application package filter. This phase removes the normal shortcut staging requirement for supported semantic operations and adds an AccessibilityEngine using the active application window. Keyboard and accessibility-overlay windows are distinguished from application windows.

Gestures use current window bounds, with horizontal endpoints around 80 and 20 percent of available width. Scrolling prefers a visible scrollable container. Actions re-query nodes after navigation. Clicks prefer a clickable element or its nearest enabled clickable ancestor. Ties ask for a more specific label. Generic actions record dispatched-but-unverified outcomes separately from confirmed completion and do not automatically retry uncertain external effects.

The engine refuses locked or inaccessible windows, Android permission/security surfaces, password fields and inputs labelled as OTP, passcode, card number or CVV. Android secure-window screenshot restrictions continue to apply. Sensitive action labels, sensitive screen context and generic submission require a fresh user confirmation. Existing user content is appended by default, while replacement is explicit. Google search-field replacement is scoped to the user's new search request. Gemini draft content is preserved when it differs from the requested question.

An optional reviewed screenshot fallback reuses the existing local ML Kit implementation. Enable it in Agent settings. If no semantic label is available, Mate stages the action for its accessibility shortcut and review dialog. Images remain in memory and are discarded. This fallback does not establish compatibility with protected or unlabelled controls in every app.

## Google integration

GoogleSearchController prefers the installed Google application and supported global-search intent. It waits for the correct input, verifies text entry and dispatches submission once. The browser fallback is optional and defaults off. Google search requires a validated network connection before submission.

After submission, the controller reads filtered text exposed by the actual Google result interface, waits for stability and returns up to the configured number of lines. The default is three. Navigation labels, account headers and email-bearing header text are excluded. Repeated searches can read the currently displayed real result rather than requiring all text to differ from the prior page.

Result extraction depends on the accessibility ordering supplied by Google. Different layouts can expose a title, snippet, AI overview or other result card first. Exact publisher ranking and universal “primary result” identification are not guaranteed across app versions. Mate does not generate a replacement answer when readable result text is unavailable.

## Gemini integration

GeminiAppController launches com.google.android.apps.bard. On this C51, that package opens a Gemini interface hosted by com.google.android.googlequicksearchbox. The controller validates Gemini branding/composer metadata before typing. It uses the visible Send action or known semantic Send-container descendants and does not use undocumented Gemini deep links.

Completion detection checks visible generation controls, Copy/feedback controls and response stability. A compatibility fallback recognizes the ready hosted composer only after a longer stable interval. It excludes earlier screen text and the submitted question from the new answer. A changed foreground package or unrecognized composer stops execution. Rendering delays are retried with limits. Missing UI, unresolved completion, unavailable connectivity or login/onboarding requirements produce an error.

This is integration with the installed Gemini app. It uses the account and service availability configured in that app. Test questions sent during validation may remain in Google/Gemini history. Mate neither collects their credentials nor configures a Gemini API account.

## Voice, silence and multi-turn context

Quiet waiting uses the bundled local Vosk model. The microphone foreground service retains the explicit activation switch, notification and Off action. It starts off after a process restart. Bro remains supported and Hey Mate is an alias. The existing separately installed offline male TTS engine remains the voice provider.

The Android on-device recognizer produces final transcripts. Partial transcripts are not executed. Silence preferences start at 1.2 seconds, with an additional incomplete-speech allowance. Android's recognizer can apply its own timing. A command that has begun speaking receives a bounded longer capture period. Normal follow-up remains five seconds. Query/dictation prompts retain a separate context for up to thirty seconds and expire with an accurate history status.

Google/Gemini queries can submit automatically after a final transcript. This preference can be disabled, in which case Enter submits the prepared query. Generic dictation does not automatically send a message. Duplicate recognition callbacks are rejected by the recognizer-session identity, and repeated request IDs return the stored result without executing again.

During long tasks, the voice service accepts explicit stop controls. During speech playback it restricts the interruption listener to Stop reading. Outputs containing that phrase disable the spoken interruption listener for that output to avoid self-triggering. UI and notification Stop controls remain available. Acoustic interruption accuracy, false wakes, noisy rooms and extended screen-off reliability remain physical user trials.

## Orchestration, cancellation and persistence

ActionOrchestrator serializes command execution and provides typed execution states, pending-input context, rendering timeouts, bounded plans, cancellation and source-aware reading memory. A failed or uncertain compound step prevents later dependent steps. Manual app changes abort package-bound work.

The existing Room database is upgraded from version 1 to 2 without destructive migration. Existing exchange rows remain. New fields store terminal status and target package. ExecutionStep rows record attempted phases and action outcomes and cascade when their owning exchange is deleted. Process-interrupted Running records recover as Interrupted. Pending input can complete, expire or be cancelled.

History preserves useful summaries while redacting dictated payloads, query payloads and screen-reading content. Full screenshots, raw recordings and complete third-party answers are not stored. Reading memory is bounded to fifty exposed text lines and guarded by the source package. History deletion cancels active work and preserves database consistency.

Cancellation stops Mate's pending steps and reading. An already-dispatched tap, search or Gemini message may have taken effect, and the external application's own processing can continue. History does not claim that cancellation reversed an external action.

## Interface and preferences

Existing navigation and appearance are retained. The drawer adds Agent settings. A compact authorized accessibility overlay shows progress and Stop while Mate operates elsewhere. The app exposes execution progress and a Stop control, including during speech. Activity records show statuses, target packages and expandable execution steps.

Agent settings provide automatic query submission, a silence preference, reading-line count, speech speed, installed offline voice selection, optional Google browser fallback, optional reviewed screenshot fallback and Disable screen controls. The settings panel scrolls on small screens. Sensitive confirmation remains mandatory. System Settings commands remain blocked under the user's explicit preference.

## Files and reused components

| Component | Files |
|---|---|
| Typed commands and language rules | engine/commands/.../AgentCommand.kt, Commands.kt, PhoneActions.kt |
| Central execution and context | app/.../ActionOrchestrator.kt, CommandRunner.kt |
| Semantic control and matching | app/.../AccessibilityEngine.kt, ScreenElementResolver.kt, MateControls.kt |
| Google and Gemini adapters | app/.../QueryControllers.kt |
| Voice integration | app/.../BroVoiceService.kt, QuietWakeListener.kt, VoiceInput.kt, MateSpeaker.kt |
| Preferences and app UI | app/.../AgentPreferences.kt, AgentSettings.kt, MainActivity.kt, MateModel.kt |
| History and migration | app/.../MateStore.kt and exported Room version-2 schema |
| Permissions and package visibility | AndroidManifest.xml, res/xml/mate_controls.xml |
| Pure logic tests | AgentParserTest.kt and existing command tests |
| Device tests | Prompt03DeviceTest.kt, AppControlDeviceTest.kt, VoiceDeviceTest.kt and the isolated fixture |
| Reproducible device runner | scripts/run-phone-tests.ps1 |

The existing Kotlin/Compose, Room, coroutines, Vosk, Android speech APIs, male TTS engine, package launcher and ML Kit dependencies were reused. Prompt 03 introduces logical components rather than a duplicate application or an unrelated module rewrite.

In the table, app Kotlin files are under `app/src/main/java/dev/mate/assistant/`; command Kotlin files are under `engine/commands/src/main/kotlin/dev/mate/commands/`. Device tests are under `app/src/androidTest/` and command tests are under `engine/commands/src/test/`.

## Acceptance and compatibility

| Acceptance group | Implemented coverage | Validation boundary |
|---|---|---|
| AC-01–04 | Left/right swipes and up/down semantic scrolling | Device fixture checks and the same foreground engine used by real app adapters |
| AC-05–06 | Google open, input preparation, one-turn search and automatic submission | Actual Google app with harmless test questions |
| AC-07–08 | Gemini app question and all requested trigger families | Real Gemini complete-query test and parameterized parser cases |
| AC-09–11 | Dictation, explicit Enter and semantic element selection | Literal payloads, replacement and generic-submit confirmation on a controlled editor |
| AC-12–13 | Filtered reading from Google/Gemini, three-line default | Real accessible response text, dependent on provider UI metadata |
| AC-14 | Common conversational variations and ordered compounds | Parser tables and literal-payload/ambiguity tests |
| AC-15 | Local parsing, facts, launching, navigation, text and gestures | Local execution path preserved. A fresh full airplane-mode campaign remains manual |
| AC-16–17 | Serialization, request deduplication, cancellation and uncertainty states | Duplicate IDs, cancellation before submission and confirmation checks |
| AC-18 | Existing UI, voice and local history | Room migration and regression checks |
| AC-19 | Missing, protected, ambiguous and timed-out states report errors | Device failures observed and corrected during development, explicit error paths retained |
| AC-20 | Unit and device tests, evidence and limitations | Final run records below, with unexecuted scenarios listed separately |

Settings-opening acceptance is excluded by user instruction. The implementation targets Android 8+ for the app, Android 12+ for native on-device recognition, and Android 14+ for the existing window screenshot fallback. The C51 validation device runs Android 14. Google 17.70.15.ve.arm64, Gemini 1.0.995038376 and Chrome 155.0.8059.86 were observed at audit time.

## Outstanding validation and limitations

- Broad third-party compatibility is conditional on accessible fields, labels and supported actions. The actual Google and Gemini apps were exercised. Chrome/Calculator launching and controlled gesture/text fixtures do not prove every messaging application or feed.
- Real message sending, purchases, transfers, account deletion, permission grants and security changes were not exercised. Generic submit uses confirmation and the test editor performs only a local state change.
- Real WhatsApp composer compatibility, rotation, additional devices, OEM power-saving behavior, noisy-room silence tuning and a fresh airplane-mode sweep need manual qualification.
- Browser fallback, screenshot-only labels, unlabelled icons and ordinal result selection need per-interface checks. Exact-label failure produces a limitation instead of a nearby-coordinate guess.
- Spoken English command accuracy and the new Hey Mate alias need user acoustic trials. Urdu and Roman Urdu recognition remain future work.
- This remains a private debug build. Public distribution and store accessibility-policy review are separate work.

## Final validation and installed artifact

Validation completed on 2026-11-04 against the connected C51 running Android 14. The final functional device campaign passed in three short batches because earlier long USB sessions disconnected. An interrupted batch is not counted as a pass.

| Check | Result | Evidence |
|---|---|---|
| Command/parser JVM tests | 13 passed, zero failures/errors | `engine/commands/build/test-results/test/TEST-*.xml`: AgentParserTest 3, CommandsTest 6, PhoneActionsTest 4 |
| Release and instrumentation builds | Passed | `prompt03-build.log`, BUILD SUCCESSFUL |
| Core device batch | 3 passed, 57.663 seconds | `prompt03-core-final.log`: history migration and text handling, real Google search, real Gemini answer |
| Actions device batch | 4 passed, 30.953 seconds | `prompt03-actions-final.log`: installed-app open/close, Settings blocking, gestures and selection, staged query/explicit submission, deduplication, cancellation and local submit confirmation |
| Voice device batch | 3 passed, 52.312 seconds | `prompt03-voice-final.log`: offline male speech output, background service lifecycle, repeated accepted commands and Go to sleep |
| APK signature and ZIP alignment | Passed | Android Build Tools 34.0.0: apksigner verify; zipalign -c -p 4 |
| Installed package | Confirmed version 0.5.0, code 11 | Device package manager |
| Screen-control service after tests | Bound, no crashed service | Device accessibility service dump |
| Test cleanup | Completed | Separate instrumentation package removed; Mate reopened; original USB stay-awake setting restored to 0 |

The voice tests exercise accepted transcripts through the actual service and repeated recognition/listening lifecycle. They do not establish microphone accuracy for a person speaking in a noisy room. That remains a user acoustic check. Likewise, the fixture verifies the control engine without claiming compatibility with every third-party screen.

Real Google and Gemini validation submitted harmless questions such as “what is wood” and “what is a computer” through the installed apps. Those questions may remain in their provider histories. No real message, purchase or financial action was submitted.

The installed APK is `A:\Projects\Mate Agent\Mate-0.5.0.apk`, 86,760,544 bytes (approximately 82.74 MiB). It is a debug-signed private build. Its SHA-256 is:

```text
68737CC829A6DD78749CFD21ABF521235FBEA74091430ECFA5D26A008C96DC68
```

For USB connections that drop during streamed installs, the tested successful update command is `adb -s C51000000021345 install --no-streaming -r Mate-0.5.0.apk`. Keep the existing app installed to preserve its local data and signing continuity.

## Android API references

The implementation uses public node/editor actions and package-bound foreground interactions. Background activity behavior remains subject to Android's rules and the user's granted accessibility service. Speech silence extras are preferences that the recognizer may honor. [Accessibility editor actions](https://developer.android.com/reference/android/view/accessibility/AccessibilityNodeInfo.AccessibilityAction), [background activity rules](https://developer.android.com/guide/components/activities/secure-bal), [recognizer silence preferences](https://developer.android.com/reference/android/speech/RecognizerIntent).
