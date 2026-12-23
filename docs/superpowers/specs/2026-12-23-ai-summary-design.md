# AI summary and translation

Summarize a transcript (overview, key points, action items, suggested title) and translate it to English through OpenRouter chat models, with the same zero-data-retention routing as transcription. Targets v0.5.0. No new dependency.

## Findings that shaped the design

- All four curated models exist and have ZDR endpoints with `response_format` and `reasoning`. `z-ai/glm-5.3-flash` has mandatory reasoning and rejects `effort: "none"`, so it is sent `"low"`.
- Without `max_tokens`, OpenRouter holds credit for the model's full output limit (up to 943K tokens), which can fail with 402 on a small balance. Every request sets a limit.
- When a model reaches that limit it answers 200 with `finish_reason: "length"`. A cut-off answer must not be saved as if it were complete.
- `TranscriptionCoordinator` rebuilds the whole row on every save, which would drop the new columns.

## Decisions

**Where requests run.** In a process-wide `TranscriptAssistant`, like imports, so rotating or leaving the screen does not cancel a paid request. One task per transcript. There is no foreground service: Android may stop a request while the app is in the background, and the user then retries.

**Long translations.** Text is split at paragraphs into pieces of about 8,000 characters, translated up to three at a time. This avoids output limits and timeouts, and small models shorten very long texts. Nothing is saved unless every piece succeeds.

**Key points.** The agreed schema has no column for them, so `actionItemsJson` holds `{"key_points":[],"action_items":[]}`.

**Stale results.** Summary and translation are saved only if the transcript text is still the text that was sent. Editing keeps existing results, and Regenerate / Translate again replaces them. The coordinator keeps them only while the text is unchanged, so an offline Resume loses nothing and new text never carries an old summary.

**Summary language.** Same language as the transcript; translation is a separate action.

**Untrusted text.** Prompts mark the transcript as content, not instructions. Output is shown as plain text only.

## Behavior

- Chips above the text: Summarize / Regenerate and Translate to English / Translate again. While one runs it shows progress and Cancel. Without a key or ZDR confirmation they open Settings.
- The summary card collapses, shows model and actual cost, copies as text, and offers the suggested title in one tap.
- Original / English switches what is read, searched, copied, shared and saved. Editing always edits the original; subtitles always use the original because the translation has no timing.
- Markdown export gains a Summary section when there is one, and is otherwise unchanged.
- Room version 2 through `MIGRATION_1_2`, never destructive.
