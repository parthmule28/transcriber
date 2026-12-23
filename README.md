# Transcriber

A fast, simple Android audio transcriber powered by OpenRouter Whisper. Built to handle everything from quick voice notes to 3+ hour recordings reliably on a phone.

## How it works

- **OpenRouter Whisper:** Sends audio via sequential `multipart/form-data` uploads to `openai/whisper-large-v3-turbo` (or `openai/whisper-large-v3`), with bounded retry/backoff on transient `429` / `402` in-flight credit holds and ZDR awareness.
- **Built for long recordings:** Audio is split into **5-minute overlapping chunks** (snapping to quiet pauses when available) so even a 3-hour recording becomes ~36 fast, resumable uploads well under OpenRouter's 25 MB limit and 60s timeout.
- **Share Sheet first:** Share a recording straight from Samsung Voice Recorder or WhatsApp into Transcriber — no hunting through folders.

## PR Roadmap

1. **PR #1 — Android Compose scaffold, 5-minute chunk planner & transcript assembler, unit tests, and CI** (`feat/android-scaffold`)
2. **PR #2 — Native Android audio pipeline (`MediaExtractor`/`MediaCodec`) + OpenRouter multipart client + Keystore key storage**
3. **PR #3 — Foreground Service, Room history & per-chunk resume checkpoints, full snappy Compose UI, and Share Sheet wiring**
4. **PR #4 — Signed release APK GitHub Actions workflow**

## Building & testing locally

Requires **JDK 17** and the **Android SDK** (`platforms;android-35`, `build-tools;35.0.0`).

```bash
./gradlew testDebugUnitTest assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.
