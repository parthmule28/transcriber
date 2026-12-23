package com.parthmule.transcriber

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import com.parthmule.transcriber.ui.HomeScreen
import com.parthmule.transcriber.ui.theme.TranscriberTheme

class MainActivity : ComponentActivity() {
    private val selectedAudioUri = mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        selectedAudioUri.value = extractSharedAudioUri(intent)

        setContent {
            TranscriberTheme {
                HomeScreen(
                    sharedAudioUri = selectedAudioUri.value,
                    onAudioSelected = { uri -> selectedAudioUri.value = uri },
                    onOpenSettings = {
                        // Wired in the OpenRouter API key & settings PR.
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractSharedAudioUri(intent)?.let { uri ->
            selectedAudioUri.value = uri
        }
    }

    private fun extractSharedAudioUri(intent: Intent?): Uri? {
        if (intent?.action != Intent.ACTION_SEND) return null
        val type = intent.type ?: return null
        if (!type.startsWith("audio/")) return null

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
    }
}
