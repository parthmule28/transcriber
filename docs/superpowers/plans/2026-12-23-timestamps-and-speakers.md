# Timestamps, tap to seek and speaker labels Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Deliver timestamped paragraphs, tap to seek and speaker labels against main, and leave the PR open for review.

**Spec:** [Design](../specs/2026-12-23-timestamps-and-speakers-design.md)

## Global Constraints

- Every upload keeps the ZDR provider block, including the 400 retry. No transcript text in logs.
- `MIGRATION_2_3` through `addMigrations`; no destructive fallback. `TranscriptSummary` (Home) stays as it is.
- Aligning, stitching and exporting off the main thread. No new dependency or icon library.

## Review Focus

1. No path loses or reorders transcript text.
2. A provider that ignores or rejects the new fields still gives a transcript.
3. Resume neither loses nor duplicates segments.
4. Edited text appears in `.srt`.

### Task 1: Request and parse

- [ ] Tests: `TextAlignerTest`, `SpeakerSegmentsTest`, `TranscriptAssemblerTest` (offsets, overlaps, speakers), `OpenRouterClientTest` (fields per model, segments, words, 400 fallback).
- [ ] `domain/TextAligner.kt`, `domain/SpeakerSegments.kt`, `TranscriptAssembler.assembleSegments`, `OpenRouterClient`.

### Task 2: Store

- [ ] Tests: `MigrationTest`, `TranscriptStoreTest`, `TranscriptionCoordinatorTest` (saved, resumed, plain parts, names), `LiveSegmenterTest` (start times), `LiveRecordingFinisherTest`.
- [ ] Room version 3, coordinator and live recording.

### Task 3: Export

- [ ] Tests: `TranscriptExporterTest` (segments with edited text).
- [ ] `toSrt` from segments.

### Task 4: Screen

- [ ] Tests: `AudioPlayerControllerTest`, `TimedParagraphsTest`, `SpeakerNamesTest`.
- [ ] Hoisted player, time chips, speaker pills, rename dialog, Settings note, README.
- [ ] `testDebugUnitTest lintDebug assembleDebug assembleRelease`, migration check against real SQLite, branch review, push, open the PR.
