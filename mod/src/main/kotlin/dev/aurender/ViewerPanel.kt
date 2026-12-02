@file:OptIn(ExperimentalOneConfigUiApi::class)

package dev.aurender

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.minecraft.client.Minecraft
import org.polyfrost.oneconfig.api.ui.v1.ExperimentalOneConfigUiApi
import org.polyfrost.oneconfig.api.ui.v1.components.Checkbox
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
 * The render panel on the right of the viewer, in the player's OneConfig theme: sections that fold (Blending and Color
 * with an on/off switch, Audio, Look, Output, Preview) and Render at the bottom, which turns into the render's progress and then its outcome.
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
    private var colourOpen by mutableStateOf(true)
    private var audioOpen by mutableStateOf(true)
    private var lookOpen by mutableStateOf(false)
    private var outputOpen by mutableStateOf(true)
    private var previewOpen by mutableStateOf(true)
    /**
     * The export settings as the panel shows them: a copy in Compose state of the values in AurenderMod (outside
     * Compose), taken again after every change made here and by [poll]. The panel reads only this copy, so Compose knows
     * what to draw again when a value changes (reading AurenderMod directly, a changed number stayed on screen as it was).
     */
    private class Exports(
        val fps: Int, val blend: Boolean, val subframes: Int, val shutter: Double, val weighting: String,
        val customWeights: String, val gamma: Double, val width: Int, val height: Int, val png: Boolean, val encoderArgs: String, val recorded: Boolean,
        val hides: Map<String, Boolean>, val audio: AudioMix, val colour: ColourGrade,
    ) {
        override fun equals(other: Any?) = other is Exports && fields() == other.fields()
        override fun hashCode() = fields().hashCode()
        private fun fields() = listOf(fps, blend, subframes, shutter, weighting, customWeights, gamma, width, height, png, encoderArgs, recorded, hides, audio, colour)

        companion object {
            fun now() = Exports(
                AurenderMod.outputFps, AurenderMod.blend, AurenderMod.subframes, AurenderMod.shutter, AurenderMod.weighting,
                AurenderMod.customWeights, AurenderMod.blendGamma, AurenderMod.renderWidth, AurenderMod.renderHeight, AurenderMod.outputPng, AurenderMod.encoderArgs,
                AurenderMod.useRecordedSettings, AurenderMod.HIDE_SETTINGS.associateWith { AurenderMod.hide(it) }, AurenderMod.audio,
                AurenderMod.colour,
            )
        }
    }

    private var v by mutableStateOf(Exports.now())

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

    /** The boxes in the panel that have the keyboard now (a number or text box being typed in). */
    private val typingIn = HashSet<String>()

    /** True while a box in the panel has the keyboard: the viewer's keys (Space, I, O, X, ...) are typing then. */
    @JvmStatic
    fun typing(): Boolean = typingIn.isNotEmpty()

    /** Marks a box: while it (or anything in it) has the focus, [typing] is true. */
    private fun Modifier.typingBox(name: String): Modifier = onFocusChanged {
        if (it.hasFocus) typingIn.add(name) else typingIn.remove(name)
    }.onGloballyPositioned { boxAt[name] = it.boundsInRoot() }

    /** Where each box is on the screen (root coordinates), so a click can tell whether it landed in the one being typed in. */
    private val boxAt = HashMap<String, Rect>()

    /** The panel's focus manager, for [dropFocus]. */
    private var focusManager: FocusManager? = null

    /** True when [at] is inside the box being typed in. */
    private fun inTypingBox(at: Offset): Boolean = typingIn.any { boxAt[it]?.contains(at) == true }

    /** A click outside the panel's Compose content (the timeline bar): the box being typed in lets go of the keyboard. */
    @JvmStatic
    fun dropFocus() {
        if (typingIn.isNotEmpty()) focusManager?.clearFocus()
    }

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
        v = Exports.now()
    }

    // ---- layout -------------------------------------------------------------------------------------------------

    @Composable
    fun Content() {
        val focus = LocalFocusManager.current
        focusManager = focus
        // any click outside the box being typed in takes the keyboard from it, seen before the control under it acts
        Row(Modifier.fillMaxSize().pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (typingIn.isNotEmpty() && !inTypingBox(down.position)) focus.clearFocus()
            }
        }) {
            Spacer(Modifier.weight(1f).fillMaxHeight())
            if (shown) {
                Panel(Modifier.width(320.dp).fillMaxHeight().onGloballyPositioned {
                    ViewerFrame.panelAt(it.positionInRoot().x, it.findRootCoordinates().size.width.toFloat())
                })
                DisposableEffect(Unit) {
                    onDispose {
                        ViewerFrame.panelAt(0f, 0f)
                        typingIn.clear() // a hidden panel has no box with the keyboard
                    }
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
        val r = Replay.active
        val rendering = r != null && r.rendering()
        Column(modifier.background(theme.pageBackground).padding(gutter)) {
            when {
                r == null -> {}
                rendering && !r.applyingPreview() -> Progress(r)
                r.renderedTo() != null -> Saved(r, r.renderedTo()!!)
                r.renderStopped() != null -> Stopped(r, r.renderStopped()!!)
                else -> {
                    ScrollContainer(rememberScrollState(), Modifier.weight(1f).fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth()) {
                            // while Apply runs, only it: a change now would not be in the frame it makes
                            if (!rendering) {
                                Blending()
                                Colour()
                                Audio()
                                Look()
                                Output()
                            }
                            Preview(r)
                        }
                    }
                    if (!rendering) {
                        Spacer(Modifier.height(gutter))
                        val range = r.rangeLabel()
                        TextButton(if (range == null) "Render" else "Render $range", onClick = { render(r) },
                            style = ControlStyle.Primary, modifier = Modifier.fillMaxWidth())
                    }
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
        val exports = Exports.now()
        val lutFiles = CubeLut.list(Library.luts())
        if (now != seen || exports != v || lutFiles != luts) {
            Snapshot.withMutableSnapshot {
                seen = now
                v = exports
                luts = lutFiles
            }
        }
    }

    /** The .cube files in the LUT folder, as [poll] last saw them (a file dropped in shows up within a moment). */
    private var luts by mutableStateOf<List<String>>(emptyList())

    /**
     * Every frame of the viewer: tells Compose about values changed since the last one (a click in the panel, a key in
     * a box), so they are drawn at once and not only when something else makes Compose look again.
     */
    @JvmStatic
    fun frame() {
        Snapshot.sendApplyNotifications()
    }

    /** What the panel shows from outside Compose, as one value: when it changes, the panel is drawn again. */
    private fun outsideState(): List<Any?> {
        val r = Replay.active
        return listOf(
            r, r?.isPreview, r?.rendering(), r?.renderedTo(), r?.renderStopped(), r?.rangeLabel(),
            r?.let { (it.jobProgress() * 100).roundToInt() }, r?.let { it.renderSecondsLeft().roundToInt() },
            Encoders.autoArgsIfKnown(), r?.applyingPreview(), PreviewFrame.ready(), PreviewFrame.showsResult(), PreviewFrame.frame(),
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

    /** Counts refused values: a refusal builds the number boxes afresh, so they show the value that was kept. */
    private var refusals by mutableStateOf(0)

    /** A number box on a line of its own, [label] on the left; see [NumberBox]. */
    @Composable
    private fun Number(label: String, value: Float, range: ClosedFloatingPointRange<Float>, decimals: Int, step: Float,
                       onChange: (Float) -> Boolean) {
        Line(label) { NumberBox(label, value, range, decimals, step, onChange = onChange) }
    }

    /**
     * A number box ([name] tells it apart from the others); [onChange] returns false to refuse a value that can't work
     * (0, negative), which then isn't kept.
     */
    @Composable
    private fun NumberBox(name: String, value: Float, range: ClosedFloatingPointRange<Float>, decimals: Int, step: Float,
                          unit: String? = null, onChange: (Float) -> Boolean) {
        key(refusals) {
            NumberField(value, {
                if (!onChange(it)) {
                    refusals++
                    typingIn.remove(name) // the box is built afresh: the old one can't say it lost the keyboard
                }
                changed()
            }, Modifier.width(110.dp).typingBox(name), range = range, step = step, decimals = decimals, unit = unit)
        }
    }

    @Composable
    private fun Blending() {
        Section("Blending", blendingOpen, { blendingOpen = !blendingOpen }, v.blend, {
            AurenderMod.blend = it
            changed()
        }) {
            // the fields go down to 0 so that 0 (or a negative, which they turn into 0) is refused: the value stays as it was
            Number("Output fps", v.fps.toFloat(), 0f..Float.MAX_VALUE, 0, 1f) {
                (it >= 0.5f).also { ok -> if (ok) AurenderMod.outputFps = it.roundToInt() }
            }
            if (v.blend) {
                // subframes and subframe fps are one setting: typing either sets the other (an uneven rate rounds to whole subframes)
                Number("Subframes", v.subframes.toFloat(), 0f..Float.MAX_VALUE, 0, 1f) {
                    (it >= 0.5f).also { ok -> if (ok) AurenderMod.subframes = it.roundToInt() }
                }
                Number("Subframe fps", BlendPlan.subframeFps(v.fps, v.subframes).toFloat(), 0f..Float.MAX_VALUE, 0, v.fps.toFloat()) {
                    val s = BlendPlan.subframesFor(v.fps, it.toDouble())
                    (s > 0).also { ok -> if (ok) AurenderMod.subframes = s }
                }
                Number("Intensity", v.shutter.toFloat(), 0f..Float.MAX_VALUE, 2, 0.05f) {
                    BlendPlan.usable(it.toDouble()).also { ok -> if (ok) AurenderMod.shutter = it.toDouble() }
                }
                Number("Gamma", v.gamma.toFloat(), 0f..Float.MAX_VALUE, 2, 0.1f) {
                    BlendPlan.usableGamma(it.toDouble()).also { ok -> if (ok) AurenderMod.blendGamma = it.toDouble() }
                }
                val weighting = BlendPlan.normalizeName(v.weighting)
                Line("Weighting") {
                    Select(weighting, weightings, {
                        AurenderMod.weighting = it
                        changed()
                    }, Modifier.width(150.dp), label = { BlendPlan.label(it) })
                }
                if (weighting == BlendPlan.CUSTOM) CustomWeights()
                WeightBars()
            }
        }
    }

    private val weightings = BlendPlan.WEIGHTINGS.toList() + BlendPlan.CUSTOM

    /** The player's own weighting numbers ("1 2 4 2 1"): each usable change counts at once, so the bars follow the typing. */
    @Composable
    private fun CustomWeights() {
        var typed by remember(v.customWeights) { mutableStateOf(v.customWeights) }
        TextField(typed, {
            typed = it
            if (BlendPlan.parseCustom(it) != null) {
                AurenderMod.customWeights = it
                changed()
            }
        }, Modifier.fillMaxWidth().typingBox("weights"), invalid = BlendPlan.parseCustom(typed) == null)
    }

    /** At most this many bars: past it, the weighting's shape is drawn at this many. */
    private const val MAX_BARS = 64

    /** The weights of the frames blended into one video frame, oldest on the left, with how many there are under them. */
    @Composable
    private fun WeightBars() {
        val theme = OneConfigTheme.current
        val n = BlendPlan(v.subframes, v.shutter, v.weighting, v.customWeights, v.gamma).n
        val bars = BlendPlan.bars(v.weighting, v.customWeights, n, MAX_BARS)
        val top = bars.maxOrNull()?.takeIf { it > 0f } ?: 1f
        Row(Modifier.fillMaxWidth().height(48.dp).padding(top = 6.dp), verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(if (bars.size <= 32) 2.dp else 0.dp)) {
            for (w in bars) {
                Box(Modifier.weight(1f).fillMaxHeight((w / top).coerceIn(0.02f, 1f))
                    .background(theme.accentBrush, theme.shapes.small))
            }
        }
        Text("%,d %s blended".format(n, if (n == 1) "frame" else "frames"), color = theme.textColorSecondary,
            legacyFormatting = false)
    }

    /** A typed number as the box shows it (1.1, not the 1.100000023841858 a float becomes as a double). */
    private fun typed(f: Float): Double = f.toString().toDouble()

    /** Brightness, contrast, saturation, hue, then a LUT from the LUT folder mixed in by strength (ColourGrade). */
    @Composable
    private fun Colour() {
        val c = v.colour
        Section("Color", colourOpen, { colourOpen = !colourOpen }, c.on(), {
            AurenderMod.colour = AurenderMod.colour.withOn(it)
            changed()
        }) {
            Factor("Brightness", c.brightness()) { g, x -> g.withBrightness(x) }
            Factor("Contrast", c.contrast()) { g, x -> g.withContrast(x) }
            Factor("Saturation", c.saturation()) { g, x -> g.withSaturation(x) }
            Line("Hue") {
                NumberBox("Hue", c.hue().toFloat(), -Float.MAX_VALUE..Float.MAX_VALUE, 0, 1f, "°") {
                    ColourGrade.usableHue(typed(it)).also { ok -> if (ok) AurenderMod.colour = AurenderMod.colour.withHue(typed(it)) }
                }
            }
            // a picked LUT that is no longer in the folder stays listed, so the box shows it (the render then says it's missing)
            val options = listOf("") + luts + (if (c.lut().isEmpty() || c.lut() in luts) emptyList() else listOf(c.lut()))
            Line("LUT") {
                Select(c.lut(), options, {
                    AurenderMod.colour = AurenderMod.colour.withLut(it)
                    changed()
                }, Modifier.width(150.dp), label = { if (it.isEmpty()) "None" else it.replace(cubeEnd, "") })
            }
            TextButton("Open folder", onClick = { Library.openFolder(Library.luts()) }, modifier = Modifier.fillMaxWidth())
            Line("LUT strength") {
                NumberBox("lutStrength", c.lutStrength().toFloat(), -1f..Float.MAX_VALUE, 0, 5f, "%") {
                    ColourGrade.usableFactor(typed(it)).also { ok -> if (ok) AurenderMod.colour = AurenderMod.colour.withLutStrength(typed(it)) }
                }
            }
        }
    }

    /** A colour factor (1 = unchanged, 0 and up): the box goes below 0 so that a negative is refused rather than turned into 0. */
    @Composable
    private fun Factor(label: String, value: Double, with: (ColourGrade, Double) -> ColourGrade) {
        Number(label, value.toFloat(), -1f..Float.MAX_VALUE, 2, 0.05f) {
            ColourGrade.usableFactor(typed(it)).also { ok -> if (ok) AurenderMod.colour = with(AurenderMod.colour, typed(it)) }
        }
    }

    private val cubeEnd = Regex("(?i)\\.cube$")

    /** Per sound track: in the video or not, and its volume (no upper limit); then one mixed track or one per sound track. */
    @Composable
    private fun Audio() {
        Section("Audio", audioOpen, { audioOpen = !audioOpen }) {
            for ((t, name) in SoundFiles.TRACKS.withIndex()) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(v.audio.on(t), {
                        AurenderMod.audio = AurenderMod.audio.withOn(t, it)
                        changed()
                    })
                    Spacer(Modifier.width(8.dp))
                    Text(name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, legacyFormatting = false)
                    // the box goes below 0 so that a negative is refused rather than turned into 0 (silent)
                    NumberBox("volume$name", v.audio.volume(t).toFloat(), -1f..Float.MAX_VALUE, 0, 5f, "%") {
                        AudioMix.usableVolume(it.toDouble()).also { ok ->
                            if (ok) AurenderMod.audio = AurenderMod.audio.withVolume(t, it.toDouble())
                        }
                    }
                }
            }
            Line("Tracks") {
                Select(v.audio.mix(), listOf(false, true), {
                    AurenderMod.audio = AurenderMod.audio.withMix(it)
                    changed()
                }, Modifier.width(150.dp), label = { if (it) "Mix" else "Separate" })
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
                    Switch(checked = v.hides[key] == true, onCheckedChange = {
                        AurenderMod.applySetting(key, it.toString())
                        AurenderConfig.hideChanged(key, it)
                        changed()
                    })
                }
            }
            Line("Use recorded settings") {
                Switch(checked = v.recorded, onCheckedChange = {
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
            val current = intArrayOf(v.width, v.height)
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
                Select(v.png, listOf(false, true), {
                    AurenderMod.outputPng = it
                    changed()
                }, Modifier.width(150.dp), label = { if (it) "PNG images" else "Video" })
            }
            if (!v.png) EncoderField()
        }
    }

    /** Any size, typed as 2560x1080; Enter sets it. */
    @Composable
    private fun SizeField() {
        val shownSize = if (v.width > 0) "${v.width}x${v.height}" else "${ExportSettings.renderWidth()}x${ExportSettings.renderHeight()}"
        var typed by remember(shownSize) { mutableStateOf(shownSize) }
        val valid = ExportSettings.parseSize(typed) != null
        Line("Size") {
            TextField(typed, { typed = it }, Modifier.width(150.dp).typingBox("size"), invalid = !valid, onSubmit = {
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
        var typed by remember(v.encoderArgs) { mutableStateOf(v.encoderArgs) }
        Column(Modifier.fillMaxWidth()) {
            Text("Encoder", legacyFormatting = false)
            TextField(typed, { typed = it }, Modifier.fillMaxWidth().typingBox("encoder"), placeholder = auto, onSubmit = {
                val own = typed.trim().let { if (it == auto) "" else it }
                AurenderMod.applySetting("encoderArgs", own)
                typed = own
                changed()
            })
        }
    }

    /**
     * Apply makes the video frame at the viewer's spot and shows it in place of the picture (the viewer pauses first);
     * only Apply makes it again. Original / Result flips between the live picture and that frame.
     */
    @Composable
    private fun Preview(r: Replay) {
        seen.let { } // read, so this is drawn again when Apply's render starts and ends (poll)
        Section("Preview", previewOpen, { previewOpen = !previewOpen }) {
            if (r.applyingPreview()) {
                ProgressBar(null, Modifier.fillMaxWidth())
                TextButton("Cancel", onClick = { r.cancelRender() }, style = ControlStyle.Danger, modifier = Modifier.fillMaxWidth())
            } else {
                TextButton("Apply", onClick = {
                    AurenderMod.nextTick { if (Replay.active === r && r.isPreview) r.applyPreview() }
                }, modifier = Modifier.fillMaxWidth())
                if (PreviewFrame.ready()) {
                    Line("Show") {
                        Select(PreviewFrame.showsResult(), listOf(false, true), {
                            PreviewFrame.showResult(it)
                            poll()
                        }, Modifier.width(150.dp), label = { if (it) "Result" else "Original" })
                    }
                }
            }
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
        seen.let { } // read, so this is drawn again as the render goes on (poll)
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
        seen.let { } // read, so this is drawn again as the render goes on (poll)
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
        seen.let { } // read, so this is drawn again as the render goes on (poll)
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
