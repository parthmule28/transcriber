package com.parthmule.transcriber.ui

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptDraftTest {
    private fun draft(text: String) = TranscriptDraft().apply { start("job-1", text, cursor = 0) }

    @Test
    fun beginSave_returnsTrimmedTextOnlyOnce() {
        val draft = draft("  Corrected text. \n")

        assertEquals("Corrected text.", draft.beginSave())
        assertNull("second tap while saving", draft.beginSave())
    }

    @Test
    fun beginSave_neverReturnsTextAfterTheDraftIsCleared() {
        val draft = draft("Corrected text.")
        draft.beginSave()
        draft.clear()
        draft.endSave()

        assertNull(draft.beginSave())
    }

    @Test
    fun beginSave_ignoresBlankText() {
        assertNull(draft(" \n ").beginSave())
    }

    @Test
    fun endSave_allowsRetryAndKeepsTheDraft() {
        val draft = draft("Corrected text.")
        draft.beginSave()
        draft.endSave()

        assertEquals("Corrected text.", draft.beginSave())
    }

    @Test
    fun start_placesCursorWithinText() {
        val draft = TranscriptDraft().apply { start("job-1", "Hello", cursor = 3) }
        assertEquals(TextFieldValue("Hello", TextRange(3)), draft.value)
        draft.start("job-1", "Hello", cursor = 99)
        assertEquals(TextRange(5), draft.value.selection)
    }

    @Test
    fun isEditing_lastsFromStartUntilClear() {
        val draft = TranscriptDraft()
        assertFalse(draft.isEditing)
        draft.start("job-1", "Text.", cursor = 0)
        assertTrue(draft.isEditing)
        draft.clear()
        assertFalse(draft.isEditing)
    }
}
