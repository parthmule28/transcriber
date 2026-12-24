# Transcriber

A fast, simple Android audio transcriber powered by OpenRouter Speech-to-Text. Built to handle everything from quick voice notes to 3+ hour recordings reliably on a phone.

## How it works

- **OpenRouter Speech-to-Text (ZDR):** Sends audio via `multipart/form-data` uploads with `provider={"zdr":true,"data_collection":"deny","sort":"price"}` to curated ZDR models (default: `openai/whisper-large-v3-turbo`), automatically stepping down concurrency on `402` credit holds / `429` rate limits and failing fast on fatal auth or credit errors.
- **Fast native chunking pipeline:** Splits long recordings into **5-minute overlapping chunks** using a reusable `MediaExtractor` and Jetpack Media3 `Mp4Muxer` (with `MediaCodec` + 16 kHz mono WAV fallback for non-AAC formats), pipelined through a bounded `Channel(capacity = 2)` so chunk `N+1` extracts while chunk `N` uploads.
- **Resumable local history:** Runs inside an Android 15 `dataSync` Foreground Service with Room per-chunk checkpoints (resume without re-billing), instant cooperative cancel, in-app transcript editing, and **Copy / Save .txt / Share** as text, `.txt`, `.md` or `.srt`.
- **Timestamps and speakers:** Shows when each paragraph was said and plays the recording from there. Added files are copied into the app for this, until you remove the audio or delete the transcript. Choose **With speakers** when starting a transcription to label who is talking, using Nemotron or Scribe, and rename them afterwards.
- **AI summary and translation:** On request, sends a transcript's text to a chat model you choose in Settings, with the same ZDR routing, and saves an overview, key points, action items, a suggested title or an English translation with the transcript.
- **Ask AI:** Answers questions about a transcript, with times you can tap to play. The chat is saved with the transcript, and older messages are condensed to keep it cheap.
- **Backup and storage:** Exports every transcript, summary, translation and chat as one Markdown file from Settings, and removes the audio of finished recordings to free space. App data is left out of Android's cloud backup and phone transfer on purpose, so export before switching phones. The file cannot be imported back.
- **Encrypted key storage:** Stores your OpenRouter API key encrypted with a hardware-backed AES-256-GCM key in Android Keystore.
- **Update notices:** Checks this repository's latest GitHub release at most once a day (anonymously, no key or recording data sent) and opens the download in your browser.
- **Share Sheet first:** Share a recording straight from Samsung Voice Recorder or WhatsApp into Transcriber — no hunting through folders.

## PR Roadmap

1. **PR #1 — Android Compose scaffold, 5-minute chunk planner & transcript assembler, unit tests, and CI**
2. **PR #2 — Native Android audio pipeline (`MediaExtractor`/`MediaCodec`), OpenRouter multipart client, and Keystore key storage**
3. **PR #3 — Foreground Service, Room history & per-chunk resume checkpoints, Compose UI, and Share Sheet wiring**
4. **PR #4 — Refresh HomeScreen API key/ZDR state when leaving Settings via back gesture**
5. **PR #5 — Fast extraction session, buffered WAV writer, and pipelined producer–consumer uploads**
6. **PR #6 — Price-sorted ZDR routing, concurrent `402` recovery, and UI progress polish**
7. **PR #7 — Instant cooperative cancel, Jetpack Media3 `Mp4Muxer`, retry serialization gate, and fail-fast error handling**
8. **PR #8 — Release signing, R8 shrinking, and signed APK GitHub Actions workflow**

## Building & testing locally

Requires **JDK 17** and the **Android SDK** (`platforms;android-35`, `build-tools;35.0.0`).

```bash
./gradlew testDebugUnitTest assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

## Releasing a signed APK

Releases are built and signed automatically by `.github/workflows/release.yml` whenever a `vMAJOR.MINOR.PATCH` tag is pushed.

Configure these 4 GitHub Actions repository secrets once:

- `RELEASE_KEYSTORE_BASE64` — base64-encoded PKCS12/JKS release keystore
- `RELEASE_KEYSTORE_PASSWORD` — keystore password
- `RELEASE_KEY_ALIAS` — signing key alias
- `RELEASE_KEY_PASSWORD` — signing key password

> **Back up your release keystore and passwords** in a password manager. Android requires the same signing key for future in-place app updates — losing it means uninstalling and reinstalling the app on every phone.

To publish a release:

```bash
git tag v0.1.0
git push origin v0.1.0
```

The workflow runs unit tests, builds an R8-shrunk signed APK, verifies the signature with `apksigner`, generates `SHA256SUMS.txt`, and publishes both assets to GitHub Releases.
