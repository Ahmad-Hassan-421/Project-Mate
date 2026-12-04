# Bro voice activation

The top-center switch starts a user-requested microphone foreground service while Mate is visible. It continues using the installed on-device English recognizer after the user leaves the activity. An ongoing notification opens Mate or stops activation. Off destroys recognition and cancels pending listening/speaking callbacks. It starts off after process death or reboot and uses START_NOT_STICKY.

Say **Bro** or **Hey Mate**, wait for **On your command sir**, then give a supported command. During playback Mate uses a local interruption listener with acoustic echo cancellation when the device supports it. The floating transcript shows what the command recognizer heard separately from the action Mate interpreted.

Mate retains the configurable ten-second command-start window after microphone readiness. The next order can be given without repeating Bro. Silence returns to quiet wake listening with activation still on. “Go to sleep” turns Voice Activation off, cancels work and releases the microphone. Manual activation is required before the next wake word. “Pause Mate” suspends capture and offers an explicit Resume in Mate.

The bundled Apache-2.0 Vosk small English model handles wake and playback interruption. In Automatic mode, active commands prefer Android's on-device recognizer and use Mate's bundled recognizer as a fallback. The C51 has Android's US English speech model installed, so it can use that model when the preferred English locale is unavailable. Speech recognition and the British English output voice are separate. **Mate offline · English** uses Mate's own microphone path for active commands. Mate defaults to silent readiness feedback. Android recognizer audio cues depend on the provider. Wake accuracy in noise, long-duration battery use and OEM background behavior require physical trials.

The **Mate built-in offline voice** setting runs the Piper **en_GB-southern_english_male-medium** model through Sherpa-ONNX and Piper phonemization in Mate's process on arm64. Mate uses the same model and default speaker as the former standalone engine. It applies the selected speech speed and pitch, and can stop playback when a command interrupts it. Other ABIs use the Android speech engine. Upstream component sources, attribution, and the original engine APK digest are listed in the packaged `mate-voice-notices` assets.

- Model documentation and published Android download are at https://k2-fsa.github.io/sherpa/onnx/tts/all/English/vits-piper-en_GB-southern_english_male-medium.html
- Download repository is https://huggingface.co/csukuangfj2/sherpa-onnx-apk
- Expected voice APK SHA-256 is 2013d6ed2f4ed16c61f4d5cbaa6c37ded6fbd9a908ffd2e3333eb8f3c43dfb97

Both typed commands and voice commands share CommandRunner and Room history. Responses are spoken after saving the result. Asynchronous accessibility results are spoken when their callbacks arrive. With Mate screen controls connected, app-launch commands open the requested app directly and verify its foreground package. Background launching without that service reports the missing access. Android Settings and NayaPay are protected.

The command-start timer is separate from end-of-utterance silence and Google/Gemini response waits. Speech that begins within the window can continue beyond ten seconds, with a separate 120-second recognition watchdog. If Android ends the session early without a usable transcript, Mate can use its quiet local recognizer for the remainder of that window. Quiet Bro / Hey Mate waiting resumes when the window expires. Provider and OEM limits still apply.

## Verification

Prompt 04 adds an immediate/six-second/nine-second accepted-transcript phone test and checks return to quiet standby after the ten-second window. See the current [implementation report](PROMPT04_IMPLEMENTATION_REPORT.md) for final evidence. The older results below remain historical.

On 2026-11-01, 0.3.2 passed nine JVM tests and three C51 instrumentation tests, including actual quiet wake-model initialization, five-second return to standby while remaining enabled, and Go to sleep switching activation off. The test supplies recognized text for command routing, so it does not establish spoken wake accuracy.

On 2026-11-01, version 0.3.1 passed all eight JVM tests and three C51 instrumentation tests. The new service regression supplied recognized transcripts through the same result handler as the microphone, then verified actual battery, time and date command execution, speech completion, renewed microphone readiness and saved successful Room records. Those isolated test records were removed. This verifies the command and speech handoff, while microphone recognition remains a separate check. A laptop-speaker acoustic trial did not yield a verified Bro detection and is unverified.

On 2026-10-31, Mate 0.3.0 and the hash-verified voice engine were installed on C51_U_EEA, Android 14. All eight JVM tests passed. Both VoiceDeviceTest instrumentation tests passed in 28 seconds on that phone. The generated speech WAV contained audio, the microphone service remained enabled after the activity moved to the background, and stopping it disabled activation. The temporary instrumentation APK was removed after testing. Actual spoken Bro detection and long-duration listening remain user trials.

JVM tests cover Bro boundaries, prefixed facts/actions, older typed aliases and the existing parser rules. Current phone instrumentation checks playback and cancellation using the embedded voice, alongside background listening and shutdown. See the [phase-by-phase verification report](PROMPT06_REVERIFICATION_REPORT.md) for current results and remaining live checks.
