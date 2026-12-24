# Ask AI Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Deliver a saved, cited chat about one transcript against main, and leave the PR open for review.

**Spec:** [Design](../specs/2026-12-23-ask-ai-chat-design.md)

## Global Constraints

- Every request keeps the ZDR provider block and is never silently resent. No transcript or chat text in logs.
- `MIGRATION_3_4` through `addMigrations`; no destructive fallback. `TranscriptSummary` (Home) stays as it is.
- Formatting and search off the main thread. No new dependency or icon library.

## Review Focus

1. Instructions and transcript are identical between questions.
2. No path loses a paid answer silently, asks twice, or saves after Clear or Delete.
3. Chat memory survives every row rewrite and never skips or repeats messages.

### Task 1: Store

- [ ] Tests: `MigrationTest`, `TranscriptStoreTest`, `TranscriptionCoordinatorTest` (memory kept).
- [ ] Room version 4, checked against real SQLite.

### Task 2: Context and memory

- [ ] Tests: `TranscriptChatMemoryTest`, `ParagraphSearchTest`, `CitationsTest`.
- [ ] `domain/TranscriptChatMemory.kt`, `domain/ParagraphSearch.kt`, `domain/Citations.kt`.

### Task 3: Asking

- [ ] Tests: `TranscriptChatTest`, `TranscriptAssistantTest` (questions, clearing).
- [ ] `service/TranscriptChat.kt`, `AiTask.CHAT`.

### Task 4: Screen

- [ ] `ui/TranscriptChatScreen.kt`, Ask AI chip, Settings text, README.
- [ ] `testDebugUnitTest lintDebug assembleDebug assembleRelease`, branch review, push, open the PR.
