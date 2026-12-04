# Mate 0.7.0 · Phase 05 engineering report

Phase 05 extends the existing Android package and Room history. The unchanged baseline completed the offline Gradle build, unit suite and instrumentation build before feature edits. Its output is in `prompt05-baseline.log`. The C51 reported Android 14 and the installed WhatsApp, Instagram, Spotify, Chrome, Google and Gemini packages. The first device check found the phone locked.

## Issue register

| ID | Reproduction and expected result | Cause or baseline behavior | Correction and verification target |
|---|---|---|---|
| 01 | Say “Open what's app” or “Launch Insta”. The intended installed app should become foreground. | InstalledApps matched compact exact launcher labels after stripping “app”. VoiceSession discarded secondary hypotheses. The original user’s microphone failure could also involve the provider. | Rank launchable packages with the shared matcher, preserve exact aliases, use a unique exact secondary app hypothesis when the primary app cannot be resolved, verify foreground and skip duplicate launches. Exercise typed transcripts and microphone separately. |
| 02 | Say a sleep variant while listening, reading or executing. | The fact parser accepted only one sleep phrase. The old sleep path stopped the entire foreground service, including wake detection. | Recognize sleep variants, cancel actions and TTS, clear temporary state and enter wake-only sleep while activation is enabled. The switch still provides complete microphone shutdown. |
| 03 | Give a shortened or slightly misheard command. | Fuzzy matching applied mainly to visible screen names. App resolution and action heads followed separate exact rules. | Reuse the same 75% floor, ranking and ambiguity margin for app names, low-risk action heads, fields and reading targets. Preserve literal dictation and keep consequential confirmation. |
| 04 | Select, tap, click or open “Myself” in WhatsApp. | Open treated most names as app launches. Generic normalization retained the separator and “You” suffix. The C51’s Chats list did not initially show its self-chat, and global search returned message and filter controls. | Resolve launchable packages first, then screen controls. Normalize self-label variants. If the self-chat is offscreen, use WhatsApp’s New chat contact picker and activate its exact self-chat row. Verify that the composer appears. |
| 05 | Speak a long command and inspect the transcript. | Partial recognition was disabled and no floating transcript existed. | Render provider partials and the final raw transcript independently of interpreted action. The transcript wraps, has a bounded scrolling region and follows newly spoken text while the viewer is at the bottom. |
| 06 | Say “Right” from a pager and expect its right-hand page. | Phase 04 directly mapped the requested direction to finger motion. The old default gesture covered 60% of its measured window. | Prefer eligible tab or directional actions. Otherwise invert physical motion for content navigation and use 90% of the inset-safe horizontal area. Verify a content change after one dispatch. |
| 07 | Say “Up” in a vertical feed to reveal the following content. | The first scroll container could be horizontal or secondary. The old mapping treated down as forward. | Prefer directional semantics and the largest or focused eligible scroll container. Up advances and down returns. Verify visible content and bounds. |
| 08 | Say “Enter 505” in an editor and expect literal text. | Bare “Enter” had submit semantics but “Enter” with a payload was unsupported. The old text path required focus even for an explicitly identified field. | Parse a payload as dictation. Revalidate the editable node, write with ACTION_SET_TEXT and verify its value. |
| 09 | Say “Type 39” on a form with several eligible editors. | The single-field resolver rejected the ambiguity. | Show a touch and voice field picker. Bind numbers to a snapshot and keep pending text in memory. Support explicit numbered and named field syntax. |
| 10 | Search Google or ask Gemini and listen past the preview. | The query adapter capped the reply at the configured preview line count and exposed only manual “Read more”. | Queue a continuous reading cursor when speech starts, retain the preview for the conversation, scroll when the current accessible content is exhausted and deduplicate passages. |
| 11 | Say “Read from hello” on a page with two occurrences. | Read worked on an extracted preview without text offsets or an occurrence picker. | Find exact and approximate phrases, present numbered excerpts for duplicate occurrences and start at the chosen character offset. |
| 12 | Say “Bro” or “Stop” during reading. | The former speech monitor listened only for “Stop reading” because earlier single-word detection self-interrupted. | Use local keyword detection with Android acoustic echo cancellation where available, confidence and spoken-keyword checks. Cancel speech and reading together, acknowledge once and open a new command window. Retain touch Stop and restricted voice fallback. |
| 13 | Show buttons on a dense screen. | Badges could move down across neighboring rows and disappear on every content event. | Use compact, inset-aware placement near control edges, prefer alternate anchors on collisions and keep stable badges during refresh. |
| 14 | Say “Open 1” or a short numbered command. | “Open 1” went to the launcher. Numeric parsing lived in a screen-only method. | Share numeric parsing and route current field, reading, app and screen choices separately. Revalidate the screen binding before action. |
| 15 | Tap the Android accessibility shortcut. | The OS owns the accessibility icon and chooser. Mate used its long Screen Explorer panel as the default callback. | Route the callback to Mate Quick Controls, with the existing explicitly staged review taking priority. |
| 16 | Say “Open Spotify and search for 505.” | Spotify exposes separate Search tab and search box controls. Its editable search field has no label of its own. The original selection could also confuse the tab with a scrollable search list. | Resolve the exact search affordances and the unique editable descendant of Spotify’s search container. Bind the operation to Spotify’s package and window and verify the text value. |
| Splash | Cold launch on a dense display. | Android 12+ received a 200 × 200 launcher asset inside an adaptive icon. | Supply a dedicated 1152 × 1152 density-tagged PNG sampled directly from the original 2048 × 2048 art. The Android 12+ drawable fits the icon mask and older Android receives a centered launch drawable. |

## Architecture and files

- `AgentCommand.kt`, `Commands.kt`, `FuzzyMatchEngine.kt`, `InstalledApps.kt` and `ActionOrchestrator.kt` cover parsing, candidate ranking, contextual choices, execution and status.
- `ContextualTasks.kt`, `AccessibilityEngine.kt`, `ScreenUnderstandingEngine.kt` and `ScreenExplorerController.kt` handle field resolution, typed text, gestures, scrolling and snapshot verification.
- `ContinuousScreenReader.kt` and `QueryControllers.kt` handle reading preparation, document/window identity, selected offsets, synthesis, cancellation and end detection.
- `VoiceInput.kt`, `BroVoiceService.kt`, `QuietWakeListener.kt` and `MateSpeaker.kt` handle recognition, echo-aware barge-in, wake-only sleep and audio cancellation.
- `AssistantPanel.kt`, `NumberedActionOverlay.kt`, `MateControls.kt`, `MainActivity.kt`, `AgentSettings.kt`, `AgentPreferences.kt` and `VoiceToggle.kt` connect the shared floating sheet and UI state.
- `drawable-xxxhdpi/mate_splash_hd.png`, the launch drawables and theme resources supply the HD splash. [Asset preview](mate-splash-preview.png)
- The unit cases are in `StabilizationTest.kt`. New device scenarios are in `Prompt05DeviceTest.kt` and the form fixture. Existing regression cases were updated for the new navigation and sleep semantics.

## Commands and setup

Enable **Mate screen controls** under Android Accessibility and assign the native shortcut. Enable **Voice activation** inside Mate and grant microphone permission to use background voice. Voice diagnostics is available in Mate preferences on the debug build. It keeps a short list of stage names in memory. The visible transcript separately shows raw recognition and the interpreted action.

| Area | Examples |
|---|---|
| Voice | “Hey Mate”, “Bro”, “Go to sleep”, “Sleep now”, “Stop listening” |
| App and screen | “Open WhatsApp”, “Launch Insta”, “Open Myself”, “Select Myself”, “Tap Myself”, “Click Myself” |
| Navigation | “Right”, “Left”, “Up”, “Down”, “Back”, “Home” |
| Forms | “Type 39”, “In 2 enter 39”, “Enter 39 in Roll Number”, “Select 2 and type 39”, “Replace 51 in Roll Number” |
| Search | “Search for 505” opens Google. “Open Spotify and search for 505” fills the current app’s accessible search field. “Search here for Myself” uses the active app. |
| Reading | “Read it”, “Read from hello”, “From two”, “Stop reading”, “Bro” during speech |
| Overlays | “Show buttons”, “Open 1”, “Press 1”, “Hide buttons”, “Screen Explorer” |

The earlier Settings access restriction still applies to Android system Settings. The Quick Controls preferences entry opens Mate’s own settings. Sleep now leaves the already authorized wake listener armed. Turn the activation switch off to release that microphone.

## Test evidence and acceptance

The offline Gradle build and all 24 JVM tests passed. The C51 used Android 14, the offline speech provider and enabled Mate screen controls. The 17-case regression and the two cold-launch app cases passed before the final alternate-transcript change. Five additional history and query tests and four voice lifecycle tests passed during the stabilization cycle. This gives 28 distinct passing C51 cases across the recorded runs. Two voice regressions passed again on the final APK after the alternate-transcript change. Device automation distinguishes recognized-transcript injection from a physical microphone trial.

| Area | Observed result | Evidence |
|---|---|---|
| Installed apps, close and protected Settings | Calculator and other installed apps opened directly, the already-open path worked, and Close returned to Home. Settings remained blocked. | `prompt05-phone-regression.log`, `prompt05-phone-final.log` |
| WhatsApp and Spotify | The cold launch retest passed both apps. Five tested self-chat phrases opened the WhatsApp composer without sending a message. Spotify displayed the exact search value `505` in its focused editor. | `prompt05-phone-cold-apps.log` |
| Instagram | Three forward and three backward feed commands each reported a verified change. | `prompt05-phone-final.log` |
| Forms and submission | The field picker appeared, explicit named and numbered entry worked, and ordinary dictation did not submit. A prior regression in generic Enter was traced to an unfocused input. Restoring the focus step passed the confirmation retest. | `prompt05-phone-targeted.log` |
| Fuzzy matching and safety | Unique match, ambiguous match, and execution privacy passed with the test’s default 75% threshold. The device’s saved 86% threshold was restored after testing. The existing suite also exercised stale numbered mappings, unlabeled confirmation, custom aliases, and checkbox and expandable controls. | `prompt05-phone-release-regression.log` |
| Google and Gemini | The installed Google and Gemini flows returned readable output. Query context, explicit submit, repeated request ID and history checks passed. | `prompt05-phone-final.log` |
| Continuous reading | The long fixture scrolled to offscreen passage 17 and stopped. The duplicate “hello” picker started speech at the second match. Stop cancelled the reading job and speech. A Bro transcript stopped playback, selected “Yes sir” and reopened the microphone. | `prompt05-phone-final.log`, `prompt05-phone-reading.log`, `prompt05-phone-search-and-barge.log` |
| Quick Controls and transcript | The accessibility callback opened the sheet. A long transcript wrapped and scrolled within the overlay. | `prompt05-phone-core-final.log`, `prompt05-phone-final.log` |
| Voice service | All four instrumentation tests passed. They covered microphone readiness, follow-up and timeout, background activation, wake-only sleep, Off and offline male TTS. Battery, time and date were exercised through the same handler that receives recognized speech. The final APK passed the follow-up and reading interruption retests. | `prompt05-phone-voice.log`, `prompt05-phone-voice-release.log` |
| Physical microphone | The laptop-speaker trial registered the wake word and produced no verified fact replies. In the live check, the first time request was rejected and the repeat was answered without another wake word. The live run recorded one of two expected successful fact results. The final build accepts a unique, exactly recognized read-only fact from the recognizer’s alternatives when the top transcript is unknown. A JVM test covers that decision. The full live sequence still needs verification on the final build. | `prompt05-phone-acoustic.log`, `prompt05-phone-spoken-retry.log` |
| Splash | A cold launch on the C51 displayed the centered icon with the navy background. The supplied artwork was processed locally from the original high-resolution file. | [C51 splash capture](mate05-splash.png) |

The installed package is **Mate 0.7.0**, version code **13**. The private debug-signed APK is **88,696,217 bytes**. The signing check and ZIP alignment passed. The SHA-256 of the C51’s installed base APK matched the packaged download.

```text
F00B5839F6EDCD1C504EBA67F61E8FBB01E09BB208B09774B4A352432AD2C471
```

The C51 overlay screenshots were captured over a synthetic form and article. [Field picker](mate05-field-picker.png) · [Reading picker](mate05-read-from.png) · [Quick Controls](mate05-quick.png) · [Voice transcript](mate05-transcript.png)

## Remaining validation

These results cover accessible native controls and the installed app versions exercised on the C51. Long-duration standby, background microphone behavior after OEM process management, accent variation, and spoken interruptions across device audio modes require separate physical trials. Mate reports inaccessible, protected, ambiguous, or unchanged screens instead of claiming an action succeeded. The existing screenshot review fallback remains optional.

## Acceptance coverage

| Criteria | Coverage |
|---|---|
| AC-01–04 | Typed or injected app launches, real foreground verification, voice pipeline diagnostics, wake-only sleep and the shared default 75% matcher. The complete microphone workflow is tracked separately. |
| AC-05–08 | Screen activation synonyms, WhatsApp self-chat identification and the transcript’s wrapping and scrolling. |
| AC-09–11 | Horizontal pager movement in both directions, verified swipe fallback and vertical scrolling on the fixture and Instagram. The fallback calculates 90% of the safe horizontal width. Additional real-app tab and launcher layouts were outside the verified matrix. |
| AC-12–14 | Literal insertion, no implicit submission, named and numbered fields and the multiple-field overlay. |
| AC-15–18 | Google and Gemini output adapters, continuous scrolling and end detection, exact and fuzzy read-from resolution and a duplicate occurrence selection. The long continuous-reading trial used the controlled fixture. |
| AC-19–20 | Stop cancelled reader and speech. A Bro transcript triggered one acknowledgement and a new command window. Real-microphone barge-in remains a physical validation item. |
| AC-21–24 | Compact badges, stale mapping and alias regressions, Quick Controls callback and visual review of the form, reader and transcript overlays. Additional OEM shortcut gestures and device sizes were outside the verified matrix. |
| AC-25–26 | JVM and C51 regressions across history, query handling, dictation, app actions, overlays and voice lifecycle. Device-specific outcomes and the acoustic failure are recorded above. |
