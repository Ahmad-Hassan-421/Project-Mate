# Build and Run Mate Agent (`v2.0.0`)

Open the repository root in Android Studio. Use **JDK 21** for Gradle (`C:\Program Files\Android\Android Studio\jbr`), **Android SDK Platform 34**, and **Build Tools 34.0.0**. The wrapper selects Gradle 8.5. Set `ANDROID_HOME` or define `sdk.dir` in `local.properties`.

## Local Offline Voice & Optional Local SLM Assets (Excluded from Git)

Large binary voice/ML assets and native `.so` libraries are excluded via `.gitignore` so Git stays fast and compact, while remaining on local disk for builds:

- `app/src/main/assets/wake-model/` — Offline Vosk/Kaldi wake-word & speech recognition model (`am/final.mdl`, `graph/Gr.fst`, `graph/HCLr.fst`, `ivector/`, `conf/`)
- `app/src/main/assets/vits-piper-en_GB-southern_english_male-medium/` — Offline Piper VITS TTS model (`en_GB-southern_english_male-medium.onnx`, `.onnx.json`, `tokens.txt`)
- `app/src/main/assets/espeak-ng-data/` — Phonemizer dictionaries required by Piper TTS
- `app/src/main/jniLibs/arm64-v8a/` — Native ONNX / Sherpa-ONNX / Piper JNI libraries (`libonnxruntime.so`, `libsherpa-onnx-jni.so`, `libpiper-phonemize-jni.so`)
- Optional local quantized SLM weights (`*.gguf`, `*.onnx`, `*.bin`, `*.tflite`) — Place at runtime in app-scoped storage (`Android/data/dev.mate.assistant/files/models/` or internal `files/models/`). If absent or if free RAM is below 400 MB, Auton 2.0 cleanly uses Tier-1 Reflex + Heuristic mode.

## Build & Verify (PowerShell)

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat :engine:commands:test :engine:tools:test :app:testDebugUnitTest :app:assembleDebug :app:compileDebugAndroidTestKotlin :app:lintDebug
```

The debug APK is generated at `app/build/outputs/apk/debug/app-debug.apk`. On a connected device (e.g. `C51000000021345`):

```powershell
adb -s C51000000021345 install --no-streaming -r app/build/outputs/apk/debug/app-debug.apk
adb -s C51000000021345 shell am start -n dev.mate.assistant/.MainActivity
```
