# Build and run Mate

Open the repository root in Android Studio. Use JDK 21 for Gradle (the tested configuration uses Android Studio’s bundled JBR), Android SDK Platform 34 and Build Tools 34.0.0. The wrapper selects Gradle 8.5. Set ANDROID_HOME to the SDK folder or let Android Studio generate local.properties.

## Local Offline Voice & Native Model Assets (Excluded from Git)

Large binary voice/ML assets and native `.so` libraries are excluded via `.gitignore` so Git stays fast and well under repository limits, while remaining on local disk for builds:

- `app/src/main/assets/wake-model/` — Offline Vosk/Kaldi wake-word & speech recognition model (`am/final.mdl`, `graph/Gr.fst`, `graph/HCLr.fst`, `ivector/`, `conf/`)
- `app/src/main/assets/vits-piper-en_GB-southern_english_male-medium/` — Offline Piper VITS TTS model (`en_GB-southern_english_male-medium.onnx`, `.onnx.json`, `tokens.txt`)
- `app/src/main/assets/espeak-ng-data/` — Phonemizer dictionaries and language data required by Piper TTS
- `app/src/main/jniLibs/arm64-v8a/` — Native ONNX / Sherpa-ONNX / Piper JNI libraries (`libonnxruntime.so`, `libsherpa-onnx-jni.so`, `libpiper-phonemize-jni.so`)

Ensure these directories exist locally before running `:app:assembleDebug`.

From PowerShell at the repository root:

```powershell
.\gradlew.bat :engine:commands:test :app:assembleDebug
```

The debug APK is app/build/outputs/apk/debug/app-debug.apk. Choose the app run configuration and an Android 8.0 or newer device. On a connected test device, use:

```powershell
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n dev.mate.assistant/.MainActivity
```

The packaged private build is `Mate-0.8.2.apk` (version code 16). Use a non-streamed install on the C51.

```powershell
adb -s C51000000021345 install --no-streaming -r Mate-0.8.2.apk
```

This build blocks NayaPay and Android Settings. [Phase 06 implementation and test report](docs/PROMPT06_REVERIFICATION_REPORT.md)

Build instrumentation with `:app:assembleDebugAndroidTest` and install the test APK on a test device. The user must have already enabled Mate screen controls. The runner preserves other accessibility selections and reports a disconnected or incomplete test session as a failure:

```powershell
.\scripts\run-phone-tests.ps1 -Adb '<SDK>\platform-tools\adb.exe' -Serial '<device-serial>' -Classes 'dev.mate.assistant.Prompt03DeviceTest#testAHistoryAndUniversalText' -Log 'phone-test-results.log'
```

Google/Gemini integration tests make real harmless queries in the installed apps; use a test account/device where appropriate. The separate instrumentation APK is not needed for normal use.

Start with **Start chatting** and type **What time is it?**. Open **Chats → Activities** to inspect the result. Restart, open the drawer, and select the saved conversation. The launcher uses a navy launch theme even when Android uses light mode. Voice and screen control setup are described in README.md.

To run the repeatable offline smoke test, use a fresh installation on a disposable emulator. Pass the path to adb and its emulator serial to scripts/test-offline.ps1. The test operates the UI, toggles airplane mode and restarts the app. It requires English system UI. Manual checks still include TalkBack, large text, API 26 and physical-device battery readings.
