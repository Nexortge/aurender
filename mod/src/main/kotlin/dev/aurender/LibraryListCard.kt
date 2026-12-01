@file:OptIn(ExperimentalOneConfigUiApi::class)

package dev.aurender

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import org.polyfrost.oneconfig.api.ui.v1.components.DialogTitle
import org.polyfrost.oneconfig.api.ui.v1.components.ModalDialog
import org.polyfrost.oneconfig.api.ui.v1.components.PageScaffold
import org.polyfrost.oneconfig.api.ui.v1.components.ScrollContainer
import org.polyfrost.oneconfig.api.ui.v1.components.Text
import org.polyfrost.oneconfig.api.ui.v1.components.TextButton
import org.polyfrost.oneconfig.api.ui.v1.components.TextPromptDialog
import org.polyfrost.oneconfig.api.ui.v1.theme.OneConfigTheme
import java.io.File

/**
 * The Recordings or Replays list: one line per file, newest first. Click a line to select it and see its details with
 * Open, Rename and Delete; double-click to open it straight away (the viewer). Shown as a page in OneConfig's sidebar
 * ([Page], see [AurenderPages]) or, when OneConfig has no sidebar pages, as a card on the settings page ([visualizer]).
 * Shapes and colours come from the player's OneConfig theme; no usage hints (the list explains itself).
 * Names and details come from [Library], lengths from [RecordingLengths], renaming and deleting from [ClipFiles].
 */
internal class LibraryList(private val kind: Library.Kind) {
    class Entry(val file: File, val name: String, val details: String)

    /** What the list shows; replaced (never changed in place) so Compose redraws. */
    var entries by mutableStateOf(emptyList<Entry>())
        private set

    /** The selected file (by path, so it survives a refresh), or null. */
    private var selected by mutableStateOf<String?>(null)

    /** A message over the list (why a render stopped, why a clip didn't open), or null. */
    private var status by mutableStateOf<String?>(null)

    /** The clip a rename or delete dialog is open for. */
    private var renaming by mutableStateOf<Entry?>(null)
    private var deleting by mutableStateOf<Entry?>(null)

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

    /** Selects this file (it shows once the list has it). */
    fun select(file: File) {
        Snapshot.withMutableSnapshot { selected = file.path }
    }

    fun showStatus(message: String?) {
        Snapshot.withMutableSnapshot { status = message }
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

    // ---- actions ------------------------------------------------------------------------------------------------

    /** Open and double-click: the viewer on this clip, at the next tick (a world loads and the screen changes). */
    private fun open(entry: Entry) {
        if (!entry.file.isFile) {
            refresh()
            return
        }
        if (!Replay.canOpen()) return
        status = null
        AurenderMod.nextTick {
            if (!Replay.openFromList(entry.file)) showStatus("Could not open the ${kind.noun}. See the game log.")
        }
    }

    private fun rename(entry: Entry, typed: String) {
        renaming = null
        try {
            val renamed = Library.rename(entry.file, typed)
            selected = renamed.path
        } catch (r: ClipFiles.Refused) {
            status = r.message
        }
        refresh()
    }

    private fun delete(entry: Entry, withVideos: Boolean) {
        deleting = null
        Library.delete(entry.file, withVideos)
        refresh()
    }

    // ---- the sidebar page ---------------------------------------------------------------------------------------

    @Composable
    fun Page() {
        val theme = OneConfigTheme.current
        val gutter = theme.spacing.pageGutter
        val shown = entries
        val current = shown.firstOrNull { it.file.path == selected }
        PageScaffold(toolbar = {
            Status(Modifier.weight(1f))
            TextButton("Open folder", onClick = { openFolder() })
        }) {
            Column(Modifier.fillMaxSize()) {
                if (shown.isEmpty()) {
                    Text(kind.emptyMessage, color = theme.textColorSecondary, modifier = Modifier.padding(horizontal = gutter))
                } else {
                    val listState = rememberLazyListState()
                    // opened on a clip (back from the viewer): bring it into view
                    LaunchedEffect(Unit) {
                        val i = shown.indexOfFirst { it.file.path == selected }
                        if (i > 0) listState.scrollToItem(i)
                    }
                    ScrollContainer(listState, Modifier.weight(1f).fillMaxWidth()) {
                        LazyColumn(Modifier.fillMaxSize().padding(horizontal = gutter), state = listState) {
                            items(shown, key = { it.file.path }) { Line(it) }
                        }
                    }
                }
                if (current != null) {
                    Details(current, Modifier.padding(horizontal = gutter).padding(bottom = gutter))
                }
            }
        }
        Dialogs()
    }

    // ---- the card on the settings page (no sidebar) ---------------------------------------------------------------

    /** OneConfig draws this full width in place of the row's own title and control. */
    val visualizer: Visualizer = Visualizer { _: Property<*> -> Card() }

    @Composable
    private fun Card() {
        val theme = OneConfigTheme.current
        val shown = entries
        Column(Modifier.fillMaxWidth()) {
            Status(Modifier.padding(bottom = 6.dp))
            if (shown.isEmpty()) {
                Text(kind.emptyMessage, color = theme.textColorSecondary, modifier = Modifier.padding(vertical = 4.dp))
            } else {
                for (entry in shown) {
                    key(entry.file.path) { Line(entry) }
                }
                shown.firstOrNull { it.file.path == selected }?.let { Details(it, Modifier) }
            }
        }
        Dialogs()
    }

    // ---- pieces -------------------------------------------------------------------------------------------------

    @Composable
    private fun Status(modifier: Modifier) {
        val theme = OneConfigTheme.current
        val message = status ?: if (Replay.canOpen()) null else "Leave the world to open a ${kind.noun}."
        Box(modifier) {
            if (message != null) {
                Text(message, color = if (status != null) theme.error else theme.textColorSecondary, maxLines = 2,
                    overflow = TextOverflow.Ellipsis, legacyFormatting = false)
            }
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
                        onPress = {
                            if (selected != entry.file.path) status = null
                            selected = entry.file.path
                        },
                        onDoubleTap = { open(entry) },
                    )
                }
                .padding(horizontal = 10.dp, vertical = 7.dp),
        ) {
            Text(entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis, legacyFormatting = false)
        }
    }

    /** Under the list: the selected file's name, size, length and date, and what can be done with it. */
    @Composable
    private fun Details(entry: Entry, modifier: Modifier) {
        val theme = OneConfigTheme.current
        Row(
            modifier
                .fillMaxWidth()
                .padding(top = 10.dp)
                .clip(OneConfigTheme.shapes.medium)
                .background(theme.textColor.copy(alpha = theme.hoverOverlayAlpha))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(entry.name, style = OneConfigTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    legacyFormatting = false)
                Text(entry.details, style = OneConfigTheme.typography.caption, color = theme.textColorSecondary, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, legacyFormatting = false)
            }
            val playing = Replay.isPlaying(entry.file)
            TextButton("Rename", onClick = { renaming = entry }, enabled = !playing)
            TextButton("Delete", onClick = { deleting = entry }, style = ControlStyle.Danger, enabled = !playing)
            TextButton("Open", onClick = { open(entry) }, style = ControlStyle.Primary, enabled = Replay.canOpen())
        }
    }

    @Composable
    private fun Dialogs() {
        renaming?.let { entry ->
            TextPromptDialog(
                title = "Rename ${kind.noun}",
                initial = Library.baseName(entry.file),
                onConfirm = { rename(entry, it) },
                onDismiss = { renaming = null },
                confirmLabel = "Rename",
                validate = { ClipFiles.nameProblem(entry.file, it) },
            )
        }
        deleting?.let { entry ->
            val theme = OneConfigTheme.current
            val videos = remember(entry) { Library.videosOf(entry.file) }
            val sound = remember(entry) { SoundFiles.existing(entry.file) }
            val videoBytes = remember(entry) { videos.sumOf { ClipFiles.sizeOf(it) } }
            ModalDialog(
                onDismiss = { deleting = null },
                title = { DialogTitle("Delete ${entry.name}?") },
                buttons = {
                    TextButton("Cancel", onClick = { deleting = null })
                    if (videos.isNotEmpty()) {
                        TextButton("Delete with videos", onClick = { delete(entry, true) }, style = ControlStyle.Danger)
                    }
                    TextButton("Delete", onClick = { delete(entry, false) }, style = ControlStyle.DangerFilled)
                },
            ) {
                val parts = mutableListOf(kind.noun.replaceFirstChar { it.uppercase() } + " " + Library.bytes(entry.file.length()))
                if (sound != null) parts += "sound " + Library.bytes(sound.length())
                parts += if (videos.isEmpty()) "no videos" else
                    "${videos.size} video${if (videos.size == 1) "" else "s"} " + Library.bytes(videoBytes)
                Text(parts.joinToString(", ") + ".", color = theme.textColorSecondary, legacyFormatting = false)
            }
        }
    }

    private fun openFolder() {
        val dir = Library.videos(kind)
        if (!Library.openFolder(dir)) status = "Could not open " + dir.absolutePath
    }
}
