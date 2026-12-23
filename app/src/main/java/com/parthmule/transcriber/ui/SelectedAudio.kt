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

    /** The import started from here whose outcome is not known yet. */
    val importId: StateFlow<String?> = savedState.getStateFlow(KEY_IMPORT_ID, null)

    fun importStarted(id: String, sourceUri: String) {
        savedState[KEY_IMPORT_ID] = id
        savedState[KEY_IMPORT_URI] = sourceUri
        select(null)
    }

    /**
     * Call when no import is running. Offers the file again if its import failed or died with the
     * process, but never once it is listed, which would risk billing it twice.
     */
    suspend fun importEnded(isListed: suspend (String) -> Boolean) {
        val id = importId.value ?: return
        val sourceUri = savedState.get<String>(KEY_IMPORT_URI)
        if (!isListed(id) && uri.value == null) select(sourceUri)
        savedState[KEY_IMPORT_ID] = null
        savedState[KEY_IMPORT_URI] = null
    }

    private companion object {
        const val KEY_URI = "selected_audio_uri"
        const val KEY_IMPORT_ID = "import_id"
        const val KEY_IMPORT_URI = "import_uri"
    }
}
