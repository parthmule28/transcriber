package com.parthmule.transcriber.ui

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.StateFlow

/**
 * The picked or shared audio waiting on Home. Saved state keeps it across rotation and process
 * death, so the activity's intent is only needed once.
 */
class SelectedAudio(private val savedState: SavedStateHandle) : ViewModel() {
    val uri: StateFlow<String?> = savedState.getStateFlow(KEY_URI, null)

    fun select(uri: String?) {
        savedState[KEY_URI] = uri
    }

    /**
     * Takes the shared audio of a new launch. Android delivers the same intent again after a
     * rotation or from Recents, where offering it once more could bill the file twice.
     */
    fun onLaunch(sharedUri: String?, isRestored: Boolean, isFromRecents: Boolean) {
        if (!isRestored && !isFromRecents && sharedUri != null) select(sharedUri)
    }

    private companion object {
        const val KEY_URI = "selected_audio_uri"
    }
}
