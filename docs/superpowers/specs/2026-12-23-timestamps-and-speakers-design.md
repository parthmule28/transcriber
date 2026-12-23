# Timestamps, tap to seek and speaker labels

Show when each paragraph was said and by whom, and play the recording from there. No new dependency.

## Findings that shaped the design

Checked against `/api/v1/audio/transcriptions/models/{id}` and the speech-to-text guide:

- All four curated models accept `verbose_json` with segment timestamps on every endpoint.
- `diarize` is accepted for Nemotron (Morph only, not Prime Intellect or DeepInfra) and Scribe v3. It requires `verbose_json`; other models answer 400.
- Labels are documented on `words[]` as `speaker` (number) and sometimes `speaker_label` (text). Segments may or may not carry them, and some providers may return words only.

## Decisions

**The transcript text stays the source of truth.** Segments supply only times and speakers. `TextAligner` finds where each segment's words are in the current text, using words unique to both (as patience diff does) and spreading the rest between them. So edits show up on screen and in `.srt`, no text is ever lost, and old transcripts without segments look as before.

**Every finished part has a segment.** If a provider returns none, the whole part becomes one segment. Otherwise its text would be shown under the wrong time.

**Stitching.** Times are offset by the part's start. A segment that starts before the previous part's last one ends and repeats its words is trimmed, or dropped when nothing is left. Stored segments are re-stitched when a job resumes.

**HTTP 400.** One retry as plain JSON. If that works, the client remembers it, so a long job does not upload every part twice: it stops asking for speakers first, and for timestamps only if those are refused too. A 404 while asking for speakers is treated the same, since not every provider labels them.

**Live recordings** ask for timestamps but not speakers: each 8-20 second piece would number its speakers from scratch. Re-transcribing the saved recording adds them.

**Speaker names** are stored by label for the whole transcript. Labels can swap between 5-minute parts, which Settings and the rename dialog say. Names survive Resume and are dropped when the audio is transcribed again from scratch.

**Player.** `AudioPlayerController` is owned by the screen, so audio keeps playing while the player card is scrolled away. A small floating button then pauses it. Position updates five times a second and is read only by the player card and a derived "active paragraph" index.

## Behavior

- Each paragraph shows its start time and, if known, its speaker. Tapping the time plays from there; tapping the speaker renames them everywhere.
- Paragraphs break when the speaker changes, at the user's own line breaks, or at a sentence end once long enough.
- Without saved audio (finished imports) times are shown but cannot be tapped. The English view has no times.
- Room version 3 through `MIGRATION_2_3`, never destructive.
