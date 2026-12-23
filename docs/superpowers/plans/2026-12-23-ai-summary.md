# AI summary and translation Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Deliver AI summaries, suggested titles and English translation against main, and leave the PR open for review.

**Spec:** [Design](../specs/2026-12-23-ai-summary-design.md)

## Global Constraints

- Every request sends `"provider":{"zdr":true,"data_collection":"deny","sort":"price"}` and never follows redirects. Logs hold status, time, cost and generation ID only.
- `MIGRATION_1_2` through `addMigrations`; no destructive fallback. `TranscriptSummary` (Home) stays as it is.
- Network, parsing and splitting off the main thread. No new dependency or icon library.

## Review Focus

1. No path loses or overwrites transcript text.
2. Upgrading from v0.4.0 keeps every transcript.
3. A cut-off or empty answer is never saved.
4. Double taps and rotation never bill twice.

### Task 1: Models and chat client

- [ ] Tests: `ApiKeyStoreTest` (default, stored, unknown model), `OpenRouterChatClientTest` (ZDR block, reasoning, GLM, JSON mode, 400 fallback, usage, cut-off, errors, redirects).
- [ ] `CuratedChatModels` and `selectedChatModelId` in `data/ApiKeyStore.kt`; shared `network/OpenRouterHttp.kt`; `network/OpenRouterChatClient.kt`; Settings selector.

### Task 2: Storage and parsing

- [ ] Tests: `MigrationTest`, `TranscriptSummaryParserTest`, `TranscriptStoreTest` (guarded saves), `TranscriptionCoordinatorTest` (kept when the text is unchanged, dropped otherwise).
- [ ] Room version 2, `saveSummary` / `saveTranslation`, `domain/TranscriptSummaryParser.kt`.

### Task 3: Summarize, translate and export

- [ ] Tests: `TranscriptAssistantTest`, `TranscriptExporterTest` (summary section).
- [ ] `service/TranscriptAssistant.kt`, `ui/TranscriptAiSection.kt`, detail screen and `MainActivity` wiring, README.
- [ ] `testDebugUnitTest lintDebug assembleDebug assembleRelease`, migration check against real SQLite, branch review, push, open the PR.
