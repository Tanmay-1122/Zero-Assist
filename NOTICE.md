# Notice

Zero-Assist is maintained as its own Android app. The repository currently includes an upstream Rust engine submodule under `zeroclaw/` and an Android FFI workspace under `zeroclaw-android/`.

Some internal package names and native library names are retained for compatibility. Public app branding is Zero-Assist.

The Android package includes Silero VAD (MIT), WeSpeaker VoxCeleb ResNet34-LM (CC BY 4.0) and NVIDIA NeMo English Conformer CTC Small (CC BY 4.0). See the [model notices, export credits and checksums](app/src/main/assets/wake/NOTICE.txt) and the [Apache 2.0 license](app/src/main/assets/wake/Apache-2.0.txt) for the sherpa-onnx tooling. These assets retain their own licenses.
