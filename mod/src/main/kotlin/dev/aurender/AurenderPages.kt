@file:OptIn(ExperimentalOneConfigUiApi::class)

package dev.aurender

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composer
import org.polyfrost.oneconfig.api.ui.v1.ExperimentalOneConfigUiApi
import org.polyfrost.oneconfig.api.ui.v1.OneConfigUI
import org.polyfrost.oneconfig.api.ui.v1.page.OneConfigPage
import org.polyfrost.oneconfig.api.ui.v1.page.OneConfigPages
import org.polyfrost.oneconfig.api.ui.v1.page.PageGroup
import org.polyfrost.oneconfig.api.ui.v1.page.PageText
import org.polyfrost.oneconfig.api.ui.v1.theme.OneConfigTheme
import org.polyfrost.oneconfig.internal.ui.screens.ModConfig

/**
 * The "Aurender" group in OneConfig's left sidebar: Recordings, Replays and Settings. OneConfig opens from OneClient's
 * main menu too, so this is the way to the clips from there. Uses OneConfig's experimental page API, as PolyPlus does
 * for its OneClient group; [register] throws when this OneConfig doesn't have it, and the settings page keeps the
 * lists itself then (AurenderConfig).
 */
internal object AurenderPages {
    /** Between PolyPlus's OneClient group (150) and Personalization (200). */
    private const val ORDER = 160

    /** Aurender's own icon for Recordings, with a pixel version for the pixel themes (OneConfig's own icons have one). */
    private const val CAMERA = "assets/aurender/ico/camera.svg"
    private const val CAMERA_PIXEL = "assets/aurender/ico/minecraft/camera.svg"

    private val pages = HashMap<Library.Kind, OneConfigPage>()

    /** Adds the group. Throws (NoClassDefFoundError and the like) when OneConfig has no page API. */
    @JvmStatic
    fun register(recordings: LibraryList, replays: LibraryList, configId: String) {
        val group = PageGroup.create("aurender:aurender", PageText.literal("Aurender"), ORDER)
        // every page is made before any is registered: a OneConfig that lacks part of the API registers nothing
        val lists = listOf(
            ListPage(Library.Kind.RECORDINGS, recordings, CAMERA, 0, group),
            ListPage(Library.Kind.REPLAYS, replays, "lightning-01", 1, group),
        )
        val settings = if (modConfigScreenThere()) SettingsPage(configId, group) else null
        if (settings == null) {
            AurenderMod.LOG.warn("OneConfig's settings screen isn't where Aurender looks for it; the sidebar has no Settings entry (the mod card has the settings)")
        }
        OneConfigTheme.registerPixelIcon(CAMERA, CAMERA_PIXEL)
        for (page in lists) {
            OneConfigPages.registerIfAbsent(page)
            pages[page.kind] = page
        }
        settings?.let { OneConfigPages.registerIfAbsent(it) }
    }

    /** Opens the OneConfig menu on a list's page. */
    @JvmStatic
    fun open(kind: Library.Kind) {
        OneConfigUI.open(pages.getValue(kind))
    }

    /**
     * The Settings entry shows OneConfig's own screen for the mod card (an internal function, as in PolyPlus): checked
     * first, so a OneConfig that moved it drops the entry instead of failing when it is drawn.
     */
    private fun modConfigScreenThere(): Boolean = runCatching {
        Class.forName("org.polyfrost.oneconfig.internal.ui.screens.ModConfigKt").getMethod(
            "ModConfig", String::class.java, String::class.java, String::class.java, Composer::class.java,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
        )
    }.isSuccess

    private class ListPage(val kind: Library.Kind, private val list: LibraryList, icon: String, private val position: Int, group: PageGroup) :
        OneConfigPage("aurender:" + kind.folder, PageText.literal(kind.title), icon, group) {
        override val order: Int get() = position

        @Composable
        override fun Content() {
            list.Page()
        }
    }

    private class SettingsPage(private val configId: String, group: PageGroup) :
        OneConfigPage("aurender:settings", PageText.literal("Settings"), "settings", group) {
        override val order: Int get() = 2

        @Composable
        override fun Content() {
            ModConfig(configId)
        }
    }
}
