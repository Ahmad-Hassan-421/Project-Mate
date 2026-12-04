# Mate command development and verification

The active on-device intent engine is AgentParser, SemanticIntentEngine and AutonReasoner. Auton stores correction and failure records in Room. The local language model interface has no runtime implementation or training pipeline. Vosk and Android speech recognition produce transcripts. The embedded speech model produces audio. This work changes command interpretation and execution without updating weights or adapters.

Planning policy is deep planning, dependency-level inspection, impact-level verification, and no delegation. The work spans the parser, Android messaging adapter, and existing Room and AlarmManager scheduler. The implementation keeps the database schema intact and tests without sending to real contacts.

## Data and execution map

The [feature inventory](../engine/commands/src/test/resources/mate-nlu/features.tsv) follows the 40 rows of the Features screen in registry order. Each row maps a catalog example and a natural paraphrase to its structured intent and arguments, implementation, contextual or chained use, failure recovery, and observable effect. The [development set](../engine/commands/src/test/resources/mate-nlu/training.tsv) is rule-development data. The [held-out set](../engine/commands/src/test/resources/mate-nlu/heldout.tsv) uses distinct utterances and synthetic test names. Both sets are executable through MateLanguageEvaluationTest. They establish curated regression coverage and do not estimate production recognition accuracy.

| Entry point | Implementation and evidence boundary |
|---|---|
| Chat, Speak and wake | The typed and recognized transcripts enter ActionOrchestrator. SessionMemory is scoped to the current thread and expires. Vosk and Android speech recognition stay separate from intent interpretation. |
| Settings, Features, saved chats and Activity | MainActivity, AgentSettings and Room supply these UI routes. The Features catalog is code-backed. Settings, chat history management and app permissions use the app UI. |
| Send a WhatsApp message | Resolve explicit app, recent supported app, or saved default. Open WhatsApp, locate the individual recipient, require review for a non-exact match, verify the chat title and composer, enter the exact message, and issue a single verified Send click. Mate reports an observed outgoing row or an unknown outcome. Recipient delivery and read status are separate. |
| Search WhatsApp | `Search for MateFixture in WhatsApp` opens WhatsApp and enters a query in its accessible search. This route does not enter the send adapter. |
| Scheduled commands | Parse and validate each step, save the exact communication arguments and due timestamp, register an alarm, claim the stored task once, execute validated steps, and save the observed outcome. The main app requires no voice wake for timed dispatch. |
| Other providers | Google and Gemini route through installed apps and depend on their exposed UI and connectivity. Direct cloud reasoning is disabled. Signal, Telegram, and SMS have no direct send adapter. Notification replies are a separate RemoteInput integration. |

## Timing and ambiguity

- `Send MateFixture helo in 1 minute`, `with 1 min time`, `after one minute`, and `a minute from now` create a task due 60,000 ms after the recorded request. The creation response and Schedule screen format the same stored timestamp and zone.
- `Send MateFixture "see you in 1 minute"` keeps the phrase inside the message. `Send MateFixture "see you in 1 minute" after two minutes` keeps the entire quotation and schedules it. Unquoted ambiguous phrases such as `Send MateFixture see you in 1 minute` prompt for clarification. With `saying`, unquoted time words stay in the body. Put the timing first or close the body in quotes to schedule.
- Short syntax uses a one-token contact name. Use `Send Avery Chen saying helo` for a multiword name. A threshold of 75% is a similarity score. Weak candidates never become confirmed recipients. An exact duplicate label must be disambiguated in WhatsApp by assigning a distinct contact name before automation can verify it.
- Setting the messaging default to **Ask when unspecified** triggers an app question when no supported context is available. Repeat the request with `On WhatsApp, ...`. Contact suggestions from the device address book depend on Android Contacts access. WhatsApp still has to expose a verifiable result.
- A locked phone defers UI commands until unlock. Missing screen controls leaves the task pending until the service reconnects. Exact alarms require Android's special access on affected versions. The in-process timer is a best-effort fallback while Mate is alive. Battery restrictions, force-stop, shutdown, and Android background policies can delay execution. Mate rechecks due tasks when its process starts, on unlock or relevant time changes, and when accessibility reconnects. [Android alarm guide](https://developer.android.com/develop/background-work/services/alarms)
- Cancellation deletes a pending task before the alarm is removed. Editing an existing scheduled chain has no UI. Delete it and create a replacement. If Mate stops after claiming a task, it marks the result as **Outcome unknown** and does not replay it. A user can check the target app before issuing a new request.

## WhatsApp acceptance procedure

Use a dedicated chat with a test account or consenting test recipient named `MateFixture`. Enable Mate screen controls and check that WhatsApp shows the exact chat name. Keep the chat draft empty. If testing under exact-alarm conditions, enable **Alarms & reminders** for Mate in Android.

1. Open WhatsApp by command and run `Search for MateFixture in WhatsApp`. Observe the search results and confirm there is no outgoing message.
2. Run `Message MateFixture helo`. Verify the intended chat and exact text in Mate's review, then approve. Verify one new outgoing bubble in WhatsApp. Check the other account separately if delivery itself matters.
3. Schedule `Open WhatsApp and send MateFixture test-A in 1 minute` and, in a separate trial, `Send MateFixture test-B after one minute`. Compare the displayed due time to the Schedule row. Check that WhatsApp has no new bubble before it is due. Leave Mate for the background trial and check for one bubble plus the resulting task status.
4. Repeat with a fresh marker while locked, with screen controls disabled, and after cancelling before the countdown ends. Check the pending reason, verify the absence of early messages, and restore the relevant prerequisite between trials. A task whose result is unknown should be checked in WhatsApp before another request is issued.

## C51 live follow-up on December 4, 2026

Mate 0.9.3 shows ordinary scheduled commands in chat history, explains the ordered steps, and lets the user select a contact before saving an ambiguous scheduled message. The task stores the selected exact name. The WhatsApp adapter distinguishes the empty English composer from a real draft by checking for the visible voice-note control and the absence of Send.

On the C51, the live command `open Whatsapp and message Mama "helo" with 1 min time` showed the original typed text. The authorized **Mama G** choice stored `helo` literally and a due timestamp exactly 60,000 ms after submission. Mate ran from the background, opened the verified WhatsApp chat, and completed task 6. A separate device UI inspection found exactly one `helo` message in the Mama G chat. Delivery and read status were outside this check. Two earlier scheduled trials reached the verified chat and stopped at the draft guard before dispatch. The final JVM suite had 52 passing tests, and Android Lint had zero errors.

[C51 live test log](../build/mate-mama-live/phone.log)

## Verification checklist

- [x] Inventory every Features row and map it to an executable route or limitation.
- [x] Build separate synthetic development and held-out sets and execute them against the actual parser.
- [x] Verify exact payloads, explicit app extraction, recipient coreference, quoted time text, and ambiguity recovery in the command engine.
- [ ] Verify similarity thresholds, exact matches, ambiguity and required review.
- [x] Verify a persisted atomic claim, a rejected early claim, cancellation, interrupted-run recovery and duplicate protection on Android.
- [x] Run isolated Android checks for time and persistence without dispatching real communication.

The baseline had 46 JVM tests. The updated suite passed 51 tests with zero failures. The development set passed 14 of 14 for intent and full structured output. The held-out set passed 55 of 55 for both measures. Separate JVM cases passed for exact and duplicate names, threshold changes, rejection of weak names, preserving text during coreference, refusing learned outgoing commands, and preventing a second dispatch reservation for the same scheduled execution.

The Android 16 emulator and Android 14 realme C51 each passed four instrumentation cases. They kept a due UI task pending without screen controls, reopened a Room database and allowed only one of eight concurrent claims, ran a real battery task after the one-minute deadline, and verified both WhatsApp scheduling forms and a multiline literal body against stored payloads. The C51 ran the checks under a separate package, which was removed afterward. The suite checked persistence by reopening Room. Operating-system reboot, force-stop and actual third-party delivery remain open.

The standard debug APK built successfully, passed signature and alignment checks, and has SHA-256 `a292f487ca7dd3a408fd971f527d83700cce21b774f5499ebf0f35032c885ae5`. Android Lint reported zero errors and 40 warnings after the Android 8 dialog cleanup fix.

The [emulator log](../build/mate-nlu-emulator.log), [C51 log](../build/mate-nlu-final-C51000000021345.log), and [lint output](../build/mate-nlu-lint.log) record the runs. Automated verification verdict applies to these parser, state and scheduler checks. The dedicated WhatsApp acceptance run below remains outstanding.

VERDICT: PASS
