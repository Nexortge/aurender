@file:OptIn(ExperimentalOneConfigUiApi::class)

package dev.aurender

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.minecraft.client.Minecraft
import org.polyfrost.oneconfig.api.ui.v1.ExperimentalOneConfigUiApi
import org.polyfrost.oneconfig.api.ui.v1.components.ControlStyle
import org.polyfrost.oneconfig.api.ui.v1.components.DialogTitle
import org.polyfrost.oneconfig.api.ui.v1.components.ModalDialog
import org.polyfrost.oneconfig.api.ui.v1.components.NumberField
import org.polyfrost.oneconfig.api.ui.v1.components.ProgressBar
import org.polyfrost.oneconfig.api.ui.v1.components.ScrollContainer
import org.polyfrost.oneconfig.api.ui.v1.components.SectionHeader
import org.polyfrost.oneconfig.api.ui.v1.components.Select
import org.polyfrost.oneconfig.api.ui.v1.components.Switch
import org.polyfrost.oneconfig.api.ui.v1.components.Text
import org.polyfrost.oneconfig.api.ui.v1.components.TextButton
import org.polyfrost.oneconfig.api.ui.v1.components.TextField
import org.polyfrost.oneconfig.api.ui.v1.theme.OneConfigTheme
import java.io.File
import kotlin.math.roundToInt

/**
 * The render panel on the right of the viewer, in the player's OneConfig theme: sections that fold (Blending with an
 * on/off switch, Look, Output) and Render at the bottom, which turns into the render's progress and then its outcome.
 * The space left of it is empty: the picture shows through there (ViewerFrame). Tab hides it; Esc opens the viewer
 * menu (Options, Game menu, Close replay). The values are the export settings in AurenderMod, as the old render menu
 * had them (session only, except the hide switches, "use recorded settings" and the encoder row, which are saved).
 */
internal object ViewerPanel {
    private var shown by mutableStateOf(true)
    private var menu by mutableStateOf(false)
    /** The large-render check's lines while it is open, else null. */
    private var bigRender by mutableStateOf<List<String>?>(null)
    private var blendingOpen by mutableStateOf(true)
    private var lookOpen by mutableStateOf(false)
    private var outputOpen by mutableStateOf(true)
    /** Counts changes made here: the values live in AurenderMod, outside Compose, and the panel redraws from them. */
    private var edits by mutableIntStateOf(0)

    @JvmStatic
    fun toggle() {
        Snapshot.withMutableSnapshot { shown = !shown }
    }

    @JvmStatic
    fun openMenu() {
        Snapshot.withMutableSnapshot { menu = true }
    }

    @JvmStatic
    fun closeMenu() {
        Snapshot.withMutableSnapshot { menu = false }
    }

    @JvmStatic
    fun menuOpen(): Boolean = menu

    /** Esc: closes the menu or the large-render check when one is open; false when none was. */
    @JvmStatic
    fun closeDialog(): Boolean {
        if (!menu && bigRender == null) return false
        Snapshot.withMutableSnapshot {
            menu = false
            bigRender = null
        }
        return true
    }

    /** "1:05" or "12 s". */
    private fun timeLeft(seconds: Double): String {
        val s = maxOf(0L, Math.round(seconds))
        return if (s < 60) "$s s" else "%d:%02d".format(s / 60, s % 60)
    }

    private fun changed() {
        edits++
    }

    // ---- layout -------------------------------------------------------------------------------------------------

    @Composable
    fun Content() {
        Row(Modifier.fillMaxSize()) {
            Spacer(Modifier.weight(1f).fillMaxHeight())
            if (shown) {
                Panel(Modifier.width(320.dp).fillMaxHeight().onGloballyPositioned {
                    ViewerFrame.panelAt(it.positionInRoot().x, it.findRootCoordinates().size.width.toFloat())
                })
                DisposableEffect(Unit) {
                    onDispose { ViewerFrame.panelAt(0f, 0f) }
                }
            }
        }
        if (menu) Menu()
        bigRender?.let { BigRenderCheck(it) }
    }

    @Composable
    private fun Panel(modifier: Modifier) {
        val theme = OneConfigTheme.current
        val gutter = theme.spacing.pageGutter
        seen.let { } // read, so the panel redraws when something outside Compose changed (poll)
        edits.let { }
        val r = Replay.active
        val rendering = r != null && r.rendering()
        Column(modifier.background(theme.pageBackground).padding(gutter)) {
            when {
                r == null -> {}
                rendering -> Progress(r)
                r.renderedTo() != null -> Saved(r, r.renderedTo()!!)
                r.renderStopped() != null -> Stopped(r, r.renderStopped()!!)
                else -> {
                    ScrollContainer(rememberScrollState(), Modifier.weight(1f).fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth()) {
                            Blending()
                            Look()
                            Output()
                        }
                    }
                    Spacer(Modifier.height(gutter))
                    val range = r.rangeLabel()
                    TextButton(if (range == null) "Render" else "Render $range", onClick = { render(r) },
                        style = ControlStyle.Primary, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }

    /** The last [outsideState] seen. */
    private var seen by mutableStateOf<List<Any?>>(emptyList())

    /**
     * The replay, its render and the export settings live outside Compose: the viewer screen calls this a few times a
     * second (from the game's frames, which run during a render too) and the panel redraws when something it shows
     * has changed. The panel can be built before the replay is active, so this also fills it in at the start.
     */
    @JvmStatic
    fun poll() {
        val now = outsideState()
        if (now != seen) Snapshot.withMutableSnapshot { seen = now }
    }

    /** What the panel shows from outside Compose, as one value: when it changes, the panel is drawn again. */
    private fun outsideState(): List<Any?> {
        val r = Replay.active
        return listOf(
            r, r?.isPreview, r?.rendering(), r?.renderedTo(), r?.renderStopped(), r?.rangeLabel(),
            r?.let { (it.jobProgress() * 100).roundToInt() }, r?.let { it.renderSecondsLeft().roundToInt() },
            AurenderMod.outputFps, AurenderMod.blend, AurenderMod.subframes, AurenderMod.shutter, AurenderMod.weighting,
            AurenderMod.renderWidth, AurenderMod.renderHeight, AurenderMod.outputPng, AurenderMod.encoderArgs,
            AurenderMod.useRecordedSettings, hides.map { AurenderMod.hide(it.first) }, Encoders.autoArgsIfKnown(),
        )
    }

    // ---- sections -----------------------------------------------------------------------------------------------

    @Composable
    private fun Section(title: String, open: Boolean, onToggle: () -> Unit, switch: Boolean? = null,
                        onSwitch: (Boolean) -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
        SectionHeader(title, expanded = open, onToggle = onToggle, trailing = if (switch == null) null else {
            { Switch(checked = switch, onCheckedChange = onSwitch) }
        })
        if (open) {
            Column(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
        }
    }

    @Composable
    private fun Line(label: String, control: @Composable () -> Unit) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, legacyFormatting = false)
            control()
        }
    }

    @Composable
    private fun Number(label: String, value: Float, range: ClosedFloatingPointRange<Float>, decimals: Int, step: Float,
                       onChange: (Float) -> Unit) {
        Line(label) {
            NumberField(value, { onChange(it); changed() }, Modifier.width(110.dp), range = range, step = step, decimals = decimals)
        }
    }

    @Composable
    private fun Blending() {
        Section("Blending", blendingOpen, { blendingOpen = !blendingOpen }, AurenderMod.blend, {
            AurenderMod.blend = it
            changed()
        }) {
            Number("Output fps", AurenderMod.outputFps.toFloat(), 1f..1_000_000f, 0, 1f) { AurenderMod.outputFps = it.roundToInt().coerceAtLeast(1) }
            if (AurenderMod.blend) {
                Number("Subframes", AurenderMod.subframes.toFloat(), 1f..Float.MAX_VALUE, 0, 1f) { AurenderMod.subframes = it.roundToInt().coerceAtLeast(1) }
                Number("Intensity", AurenderMod.shutter.toFloat(), BlendPlan.MIN_INTENSITY.toFloat()..BlendPlan.MAX_INTENSITY.toFloat(), 2, 0.05f) {
                    AurenderMod.shutter = BlendPlan.clampIntensity(it.toDouble())
                }
                Line("Weighting") {
                    Select(BlendPlan.normalizeName(AurenderMod.weighting), BlendPlan.WEIGHTINGS.toList(), {
                        AurenderMod.weighting = it
                        changed()
                    }, Modifier.width(150.dp), label = { BlendPlan.label(it) })
                }
            }
        }
    }

    private val hides = listOf(
        "hideHud" to "Hide HUD", "hideHand" to "Hide hand", "hideCrosshair" to "Hide crosshair", "hideChat" to "Hide chat",
        "hideScoreboard" to "Hide scoreboard", "hideNametags" to "Hide nametags", "hideTabList" to "Hide tab list",
        "hideMenus" to "Hide menus", "hideCursor" to "Hide cursor arrow",
    )

    @Composable
    private fun Look() {
        Section("Look", lookOpen, { lookOpen = !lookOpen }) {
            for ((key, label) in hides) {
                Line(label) {
                    Switch(checked = AurenderMod.hide(key), onCheckedChange = {
                        AurenderMod.applySetting(key, it.toString())
                        AurenderConfig.hideChanged(key, it)
                        changed()
                    })
                }
            }
            Line("Use recorded settings") {
                Switch(checked = AurenderMod.useRecordedSettings, onCheckedChange = {
                    AurenderMod.applySetting("useRecordedSettings", it.toString())
                    Replay.active?.useRecordedSettings(it)
                    changed()
                })
            }
        }
    }

    /** The size presets, the window's first. */
    private fun sizeLabel(size: IntArray): String =
        if (size[0] == 0) "Window" else "${size[0]}x${size[1]}"

    @Composable
    private fun Output() {
        Section("Output", outputOpen, { outputOpen = !outputOpen }) {
            val current = intArrayOf(AurenderMod.renderWidth, AurenderMod.renderHeight)
            val presets = ExportSettings.SIZES
            val preset = presets.indexOfFirst { it.contentEquals(current) } // -1: a typed size
            Line("Resolution") {
                Select(preset, presets.indices.toList(), {
                    AurenderMod.renderWidth = presets[it][0]
                    AurenderMod.renderHeight = presets[it][1]
                    changed()
                }, Modifier.width(150.dp), label = { if (it < 0) "Custom" else sizeLabel(presets[it]) })
            }
            SizeField()
            Line("Output") {
                Select(AurenderMod.outputPng, listOf(false, true), {
                    AurenderMod.outputPng = it
                    changed()
                }, Modifier.width(150.dp), label = { if (it) "PNG images" else "Video" })
            }
            if (!AurenderMod.outputPng) EncoderField()
        }
    }

    /** Any size, typed as 2560x1080; Enter sets it. */
    @Composable
    private fun SizeField() {
        val shownSize = "${ExportSettings.renderWidth()}x${ExportSettings.renderHeight()}"
        var typed by remember(shownSize) { mutableStateOf(shownSize) }
        val valid = ExportSettings.parseSize(typed) != null
        Line("Size") {
            TextField(typed, { typed = it }, Modifier.width(150.dp), invalid = !valid, onSubmit = {
                ExportSettings.parseSize(typed)?.let {
                    AurenderMod.renderWidth = it[0]
                    AurenderMod.renderHeight = it[1]
                    changed()
                }
            })
        }
    }

    /** The ffmpeg encoder arguments: empty (or the automatic line unchanged) is automatic. Enter saves them for every render. */
    @Composable
    private fun EncoderField() {
        val auto = Encoders.autoArgsIfKnown() ?: ""
        var typed by remember(AurenderMod.encoderArgs) { mutableStateOf(AurenderMod.encoderArgs) }
        Column(Modifier.fillMaxWidth()) {
            Text("Encoder", legacyFormatting = false)
            TextField(typed, { typed = it }, Modifier.fillMaxWidth(), placeholder = auto, onSubmit = {
                val own = typed.trim().let { if (it == auto) "" else it }
                AurenderMod.applySetting("encoderArgs", own)
                typed = own
                changed()
            })
        }
    }

    // ---- render -------------------------------------------------------------------------------------------------

    private fun render(r: Replay) {
        val big = ExportSettings.bigRender(r, ExportSettings.renderWidth(), ExportSettings.renderHeight())
        if (big != null) {
            bigRender = big.toList()
        } else {
            startRender(r)
        }
    }

    private fun startRender(r: Replay) {
        if (r.isPreview) AurenderMod.nextTick { if (Replay.active === r && r.isPreview) r.startRender() }
    }

    @Composable
    private fun ColumnScope.Progress(r: Replay) {
        val theme = OneConfigTheme.current
        Spacer(Modifier.weight(1f))
        val p = r.jobProgress()
        ProgressBar(if (p > 0) p.toFloat() else null, Modifier.fillMaxWidth())
        Spacer(Modifier.height(6.dp))
        val left = r.renderSecondsLeft()
        Text("${(p * 100).roundToInt()} %" + if (left >= 0) "   ${timeLeft(left)} left" else "",
            color = theme.textColorSecondary, legacyFormatting = false)
        Spacer(Modifier.height(10.dp))
        TextButton("Cancel", onClick = { r.cancelRender() }, style = ControlStyle.Danger, modifier = Modifier.fillMaxWidth())
    }

    @Composable
    private fun ColumnScope.Saved(r: Replay, made: File) {
        val theme = OneConfigTheme.current
        Spacer(Modifier.weight(1f))
        Text(if (made.isDirectory) "Images saved" else "Video saved", style = OneConfigTheme.typography.bodyMedium, legacyFormatting = false)
        Text(made.name, color = theme.textColorSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis, legacyFormatting = false)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton("Show in folder", onClick = { Library.openFolder(if (made.isDirectory) made else made.parentFile) },
                modifier = Modifier.weight(1f))
            TextButton("Back", onClick = { r.clearRenderOutcome(); changed() }, style = ControlStyle.Primary, modifier = Modifier.weight(1f))
        }
    }

    @Composable
    private fun ColumnScope.Stopped(r: Replay, why: String) {
        val theme = OneConfigTheme.current
        Spacer(Modifier.weight(1f))
        Text(why, color = theme.error, maxLines = 4, overflow = TextOverflow.Ellipsis, legacyFormatting = false)
        Spacer(Modifier.height(10.dp))
        TextButton("Back", onClick = { r.clearRenderOutcome(); changed() }, style = ControlStyle.Primary, modifier = Modifier.fillMaxWidth())
    }

    @Composable
    private fun BigRenderCheck(lines: List<String>) {
        val theme = OneConfigTheme.current
        ModalDialog(
            onDismiss = { bigRender = null },
            title = { DialogTitle("Large render") },
            buttons = {
                TextButton("Back", onClick = { bigRender = null })
                TextButton("Render", onClick = {
                    bigRender = null
                    Replay.active?.let { startRender(it) }
                }, style = ControlStyle.Primary)
            },
        ) {
            for (line in lines) {
                Text(line, color = if (line.contains("not enough")) theme.error else theme.textColorSecondary, legacyFormatting = false)
            }
        }
    }

    // ---- the viewer menu (Esc) ----------------------------------------------------------------------------------

    @Composable
    private fun Menu() {
        ModalDialog(onDismiss = { menu = false }, width = 260.dp) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton("Options", onClick = { leaveTo { Replay.active?.openOptions() } },
                    modifier = Modifier.fillMaxWidth())
                TextButton("Game menu", onClick = { leaveTo { mc -> mc.displayGuiScreen(ReplayPauseMenu()) } },
                    modifier = Modifier.fillMaxWidth())
                TextButton("Close replay", onClick = { leaveTo { Replay.active?.quit() } }, style = ControlStyle.Danger,
                    modifier = Modifier.fillMaxWidth())
            }
        }
    }

    /** Closes the menu and, at the next tick (a screen change mid-frame would cut this one short), goes on. */
    private fun leaveTo(action: (Minecraft) -> Unit) {
        menu = false
        AurenderMod.nextTick { action(Minecraft.getMinecraft()) }
    }
}
