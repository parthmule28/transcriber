package com.parthmule.transcriber.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.parthmule.transcriber.data.SttModelChoice

/** Asks for a plain transcript or one with speakers, and shows the model and price that uses. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SpeakerChoice(
    models: SttModelChoice,
    withSpeakers: Boolean,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            listOf("Transcript" to false, "With speakers" to true).forEachIndexed { index, (label, isWithSpeakers) ->
                SegmentedButton(
                    selected = withSpeakers == isWithSpeakers,
                    onClick = { onChange(isWithSpeakers) },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = 2),
                    // The default color of the selected option is that of the card on Home.
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = colors.primary,
                        activeContentColor = colors.onPrimary,
                    ),
                    // With a check mark, "With speakers" does not fit in a dialog.
                    icon = {},
                ) {
                    Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        val model = models.model(withSpeakers)
        Text(
            text = "${model.displayName} · ${model.price}",
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
