# Prompt 03 baseline · 2026-11-04

Inspected app manifests, Kotlin sources, engine/commands, Room schema, foreground voice service, Vosk assets, TTS integration and all instrumentation fixtures. Existing application version is 0.4.0, min API 26, compile/target API 34. The connected C51 runs Android 14. Google 17.70.15.ve.arm64, Gemini 1.0.995038376 and Chrome 155.0.8059.86 are installed.

Existing native Compose UI, Room v1 exchange history, search/deletion drawer, offline facts, installed-app resolution, direct app opening via accessibility, close-to-home, quiet Bro listening, five-second follow-up and male offline TTS are retained. Screen clicks and gestures already use current foreground-window nodes and proportional geometry. The fixture is test-only. Production has no package filter restricting gestures to that fixture, but each screen action currently stages a shortcut review and accepts only exact labels.

Missing work includes typed natural-language plans, contextual query/dictation turns, generic editable-field access, semantic submit, back/home, cancellable multi-step orchestration, app-specific Google and Gemini controllers, stable response extraction, granular step history, runtime preferences and active-task status controls.

The user's clarification on 2026-11-04 preserves the existing Settings command block. Prompt examples involving opening or automating Android Settings are excluded from acceptance. Bro remains supported, with Hey Mate added as an alias. Real device tests will distinguish direct command execution from microphone/acoustic recognition. No provider credentials are configured, so optional cloud intent interpretation remains unavailable. Google and Gemini adapters use the installed applications.
