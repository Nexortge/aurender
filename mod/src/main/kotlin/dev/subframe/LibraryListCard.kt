@file:OptIn(ExperimentalOneConfigUiApi::class)

package dev.subframe

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.polyfrost.oneconfig.api.config.v1.Property
import org.polyfrost.oneconfig.api.config.v1.Visualizer
import org.polyfrost.oneconfig.api.ui.v1.ExperimentalOneConfigUiApi
import org.polyfrost.oneconfig.api.ui.v1.components.ControlStyle
import org.polyfrost.oneconfig.api.ui.v1.components.Text
import org.polyfrost.oneconfig.api.ui.v1.components.TextButton
import org.polyfrost.oneconfig.api.ui.v1.theme.OneConfigTheme
import java.io.File

/**
 * The Recordings / Replays list on the settings page: one card, one line per file, newest first. Click a line to
 * select it and see its details with an Open button; double-click to open it straight away (the replay manager).
 * Shapes and colours come from the player's OneConfig theme; no usage hints (the list explains itself).
 * Only the drawing is here: names and details come from [Library], lengths from [RecordingLengths], and opening
 * from [AurenderConfig.openManager].
 */
internal class LibraryList(private val kind: Library.Kind) {
    class Entry(val file: File, val name: String, val details: String)

    /** What the card shows; replaced (never changed in place) so Compose redraws. */
    var entries by mutableStateOf(emptyList<Entry>())
        private set

    /** The selected file (by path, so it survives a refresh), or null. */
    private var selected by mutableStateOf<String?>(null)

    @Volatile
    private var files: List<File> = emptyList()

    /** Reads the folder again (called when the OneConfig menu opens), then fills in lengths as they become known. */
    fun refresh() {
        files = Library.list(kind)
        rebuild()
        for (f in files) {
            RecordingLengths.request(f) { rebuild() }
        }
    }

    private fun rebuild() {
        val next = files.map {
            val seconds = RecordingLengths.cached(it)
            Entry(it, Library.displayName(kind, it, seconds), Library.details(it, seconds))
        }
        // lengths arrive on a background thread: publish through a snapshot so the UI picks the change up safely
        Snapshot.withMutableSnapshot {
            entries = next
            if (next.none { it.file.path == selected }) selected = null
        }
    }

    /** OneConfig draws this full width in place of the row's own title and control. */
    val visualizer: Visualizer = Visualizer { _: Property<*> -> Card() }

    @Composable
    private fun Card() {
        val theme = OneConfigTheme.current
        val shown = entries
        Column(Modifier.fillMaxWidth()) {
            if (shown.isEmpty()) {
                Text(kind.emptyMessage, color = theme.textColorSecondary, modifier = Modifier.padding(vertical = 4.dp))
                return@Column
            }
            for (entry in shown) {
                key(entry.file.path) { Line(entry) }
            }
            shown.firstOrNull { it.file.path == selected }?.let { Details(it) }
        }
    }

    @Composable
    private fun Line(entry: Entry) {
        val theme = OneConfigTheme.current
        val hover = remember { MutableInteractionSource() }
        val hovered by hover.collectIsHoveredAsState()
        val isSelected = entry.file.path == selected
        val fill = when {
            isSelected -> OneConfigTheme.accent.copy(alpha = 0.25f)
            hovered -> theme.textColor.copy(alpha = theme.hoverOverlayAlpha)
            else -> Color.Transparent
        }
        Box(
            Modifier
                .fillMaxWidth()
                .clip(OneConfigTheme.shapes.field) // the theme's own corners: square in the pixel themes
                .background(fill)
                .hoverable(hover)
                .pointerInput(entry.file) {
                    // select on press: an onTap here would wait out the double-click time before it fired
                    detectTapGestures(
                        onPress = { selected = entry.file.path },
                        onDoubleTap = { AurenderConfig.openManager(kind, entry.file) },
                    )
                }
                .padding(horizontal = 10.dp, vertical = 7.dp),
        ) {
            Text(entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis, legacyFormatting = false)
        }
    }

    /** Under the list: the selected file's name, size, length and date, and what can be done with it. */
    @Composable
    private fun Details(entry: Entry) {
        val theme = OneConfigTheme.current
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 10.dp)
                .clip(OneConfigTheme.shapes.medium)
                .background(theme.textColor.copy(alpha = theme.hoverOverlayAlpha))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(entry.name, style = OneConfigTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    legacyFormatting = false)
                Text(entry.details, style = OneConfigTheme.typography.caption, color = theme.textColorSecondary, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, legacyFormatting = false)
            }
            // step 3 adds "Link OBS audio" here, for replays saved together with OBS's replay buffer
            TextButton("Open " + kind.noun, onClick = { AurenderConfig.openManager(kind, entry.file) }, style = ControlStyle.Primary)
        }
    }
}
