# Ask AI: questions about a transcript

Ask questions about one transcript and get answers that cite the recording. The conversation is saved with the transcript. Targets v0.6.0. No new dependency.

## Decisions

**Prompt order.** Fixed instructions, then the transcript, then a summary of the older conversation, then the recent messages and the question. The first two do not change between questions, so providers can bill them as cached input.

**Transcript.** Up to 80,000 characters it is sent whole, with `[MM:SS]` times and speaker names. Longer ones send the saved summary, if any, and up to 60,000 characters of paragraphs chosen with BM25 for the question and the one before it, each with its neighbours. Questions such as "main takeaways" match little, and an English question matches nothing in a Hindi transcript, so at least 30% of the space goes to paragraphs spread evenly over the recording.

**Memory.** When more than 10 messages are not yet summarized, all but the newest 6 are folded into a summary of at most 200 words before the next question is sent. Its cost is added to that answer. If it fails, the question is still answered with the 10 most recent messages. The limit for this is 1,000 tokens rather than 300, because 200 words of Hindi do not fit in 300 and cut-off notes would lose messages for good. Models that always reason get 2,000 more. Notes that are still cut off are not used.

**Saving.** A question and its answer are stored together once the answer arrives, so the history never holds half an exchange. A failed or cancelled question stays on screen, with the reason and Try again. An answer that was cut off is paid for, so it is saved and marked.

**Where it runs.** In `TranscriptAssistant`, as a third kind of task. Rotating or closing the chat does not cancel or repeat it; the answer is there when the chat is opened again. Only Cancel, Clear chat and deleting the transcript stop it. While it runs the transcript cannot be edited, summarized or transcribed again.

**Later changes to the transcript.** The chat is kept when the text is edited or transcribed again, because times still refer to the same audio. New questions use the new text. `TranscriptionCoordinator` rebuilds the row, so it carries the memory over.

**Untrusted text.** The transcript is marked as content, not instructions. Answers are shown as plain text. A cited time is a link only if it lies within the recording and there is audio to play.

## Behavior

- "Ask AI" opens a full screen with four starter questions, the model, the running cost, Copy, Clear chat with confirmation, and a pause button while the recording plays.
- Room version 4 through `MIGRATION_3_4`, never destructive.
