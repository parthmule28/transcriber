# Transcriber

A fast, clean, local-first Android audio transcriber designed to be effortless to use on a phone.

## How it works

- **Local (free & offline):** NVIDIA `parakeet-tdt-0.6b-v2` (INT8) running on-device via `sherpa-onnx` with Silero VAD segmentation. Handles recordings up to 10+ minutes without running out of memory.
- **Cloud (fast for very long recordings):** OpenRouter `openai/whisper-large-v3-turbo` via sequential multipart uploads with bounded retry/backoff and ZDR awareness.
- **Auto-routing (default):**
  - Recordings **≤ 10 minutes** run locally on Parakeet (falls back to cloud if the local model isn't downloaded yet).
  - Recordings **> 10 minutes** route to OpenRouter if an API key is configured and online (falls back to local if offline or no key is set).
  - Users can override the mode at any time using the **Auto / Local / Cloud** selector.

## PR Roadmap

1. **PR #1 — Android Compose scaffold, 10-min auto-router, and CI** (`feat/android-scaffold`)
2. **PR #2 — Native audio decoder (`MediaExtractor`/`MediaCodec`) + OpenRouter cloud engine**
3. **PR #3 — Local Parakeet v2 engine (`sherpa-onnx`) + Silero VAD + model manager**
4. **PR #4 — Foreground Service, Room history database, Keystore API key storage, and full UI**
5. **PR #5 — Signed release APK workflow via GitHub Actions**

## Building locally

Requires **JDK 17** and the **Android SDK** (`platforms;android-35`, `build-tools;35.0.0`).

```bash
./gradlew testDebugUnitTest assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.
