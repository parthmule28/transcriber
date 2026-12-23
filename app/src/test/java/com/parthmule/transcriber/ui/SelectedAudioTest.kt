package com.parthmule.transcriber.ui

import androidx.lifecycle.SavedStateHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Android hands the activity its original share intent again whenever it is recreated. */
class SelectedAudioTest {
    private val savedState = SavedStateHandle()
    private val selected = SelectedAudio(savedState)

    private fun launchWithShare() = selected.onLaunch(SHARED, isRestored = false, isFromRecents = false)

    @Test
    fun newShare_isOffered() {
        launchWithShare()
        assertEquals(SHARED, selected.uri.value)
    }

    @Test
    fun rotationAfterTheShareWasHandled_doesNotOfferItAgain() {
        launchWithShare()
        selected.select(null)

        selected.onLaunch(SHARED, isRestored = true, isFromRecents = false)

        assertNull(selected.uri.value)
    }

    @Test
    fun reopeningFromRecents_doesNotOfferAnOldShare() {
        selected.onLaunch(SHARED, isRestored = false, isFromRecents = true)
        assertNull(selected.uri.value)
    }

    @Test
    fun rotationBeforeTheShareWasHandled_keepsIt() {
        launchWithShare()
        selected.onLaunch(SHARED, isRestored = true, isFromRecents = false)
        assertEquals(SHARED, selected.uri.value)
    }

    @Test
    fun rotation_keepsANewerSelection() {
        launchWithShare()
        selected.select("content://picked")
        selected.onLaunch(SHARED, isRestored = true, isFromRecents = false)
        assertEquals("content://picked", selected.uri.value)
    }

    @Test
    fun unhandledShare_survivesTheProcessBeingKilled() {
        launchWithShare()
        val restored = SelectedAudio(SavedStateHandle(savedState.keys().associateWith { savedState.get<Any?>(it) }))
        restored.onLaunch(SHARED, isRestored = true, isFromRecents = false)
        assertEquals(SHARED, restored.uri.value)
    }

    @Test
    fun launchWithoutAShare_offersNothing() {
        selected.onLaunch(null, isRestored = false, isFromRecents = false)
        assertNull(selected.uri.value)
    }

    private companion object {
        const val SHARED = "content://shared"
    }
}
