# Mate embedded voice sources

- [Sherpa-ONNX Kotlin/JNI](https://github.com/k2-fsa/sherpa-onnx/tree/af2d8d81dbfa61c4cea4c568da78f3982edca005), Apache 2.0.
- [ONNX Runtime](https://github.com/microsoft/onnxruntime), MIT.
- [Piper Phonemize v1.5.9](https://github.com/csukuangfj/piper-phonemize/tree/dae2d2d831f9f0817355f7c0e8abd98c2fb0a49d), GPL 3.0. The pinned [eSpeak NG source](https://github.com/csukuangfj/espeak-ng/tree/ed530aa113046142eb5115cf2fc9157854d0ffe1) is bundled into Piper Phonemize.
- [Southern English Male voice model](https://huggingface.co/csukuangfj/vits-piper-en_GB-southern_english_male-medium) and [Sherpa model packaging and attribution](https://github.com/k2-fsa/sherpa-onnx/blob/af2d8d81dbfa61c4cea4c568da78f3982edca005/scripts/piper/generate.py). The model repository lists Apache 2.0 and the Sherpa packaging script lists CC BY-NC-SA 4.0 for the packaged model. This Mate build is for private use.
- [Source Android APK repository](https://huggingface.co/csukuangfj2/sherpa-onnx-apk). The C51 previously used the 2.0.1 engine built 2026-10-26. Its verified SHA-256 is `2013d6ed2f4ed16c61f4d5cbaa6c37ded6fbd9a908ffd2e3333eb8f3c43dfb97`.
