# Build and Run Mate Agent 2.1.0 (32)

Open the repository root in Android Studio. Use **JDK 21** for Gradle (`C:\Program Files\Android\Android Studio\jbr`), **Android SDK Platform 34**, and **Build Tools 34.0.0**. The wrapper selects Gradle 8.5. Set `ANDROID_HOME` or define `sdk.dir` in `local.properties`.

## Local offline voice and optional embedding assets

Large binary voice/ML assets and native `.so` libraries are excluded via `.gitignore` so Git stays fast and compact, while remaining on local disk for builds:

- `app/src/main/assets/wake-model/` — Offline Vosk/Kaldi wake-word & speech recognition model (`am/final.mdl`, `graph/Gr.fst`, `graph/HCLr.fst`, `ivector/`, `conf/`)
- `app/src/main/assets/vits-piper-en_GB-southern_english_male-medium/` — Offline Piper VITS TTS model (`en_GB-southern_english_male-medium.onnx`, `.onnx.json`, `tokens.txt`)
- `app/src/main/assets/espeak-ng-data/` — Phonemizer dictionaries required by Piper TTS
- `app/src/main/jniLibs/arm64-v8a/` — Native ONNX / Sherpa-ONNX / Piper JNI libraries (`libonnxruntime.so`, `libsherpa-onnx-jni.so`, `libpiper-phonemize-jni.so`)
- Optional `MQEV1` quantized embedding table — Place it in an app-scoped `models/embedder/` directory. Mate uses hybrid local embeddings when a table is absent or memory headroom is low. Local SLM inference has no active runtime in this build.

## Build & Verify (PowerShell)

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat :engine:commands:test :engine:tools:test :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
```

Use `--offline` when the dependencies are already cached. The debug APK is generated at `app/build/outputs/apk/debug/app-debug.apk`. Inspect its version and SHA-256 in the [verification report](docs/FINAL_VERIFICATION_REPORT.md).

## Physical-device upgrade

The candidate uses package `dev.mate.assistant`, min API 26 and target API 34. The debug variant uses the existing local debug signing configuration. Compare the installed app's signing certificate and version code with the APK before installing. An in-place install needs compatible signing and a version code the device accepts.

After the C51 owner confirms the physical device and authorizes USB debugging, use its verified serial:

```powershell
adb -s <verified-serial> install --no-streaming -r app/build/outputs/apk/debug/app-debug.apk
adb -s <verified-serial> shell am start -n dev.mate.assistant/.MainActivity
```

Enter the Gemini key inside Mate under **Mind → Tools & Privacy → Gemini Brain**. The [physical test plan](docs/PHYSICAL_DEVICE_TEST_PLAN.md) covers the installation and follow-up checks. This debug build is for direct installation. Google Play phone app submissions currently require target API 36 or higher. [Google Play target API requirements](https://developer.android.com/google/play/requirements/target-sdk)
