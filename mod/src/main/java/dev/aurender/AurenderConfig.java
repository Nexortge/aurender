package dev.aurender;

import net.minecraft.client.Minecraft;
import org.polyfrost.oneconfig.api.config.v1.Config;
import org.polyfrost.oneconfig.api.config.v1.Property;
import org.polyfrost.oneconfig.api.config.v1.Tree;
import org.polyfrost.oneconfig.api.config.v1.Visualizer;
import org.polyfrost.oneconfig.api.config.v1.annotations.Checkbox;
import org.polyfrost.oneconfig.api.config.v1.annotations.Dropdown;
import org.polyfrost.oneconfig.api.config.v1.annotations.Keybind;
import org.polyfrost.oneconfig.api.config.v1.annotations.Number;
import org.polyfrost.oneconfig.api.config.v1.annotations.Slider;
import org.polyfrost.oneconfig.api.config.v1.annotations.Switch;
import org.polyfrost.oneconfig.api.config.v1.annotations.Text;
import org.polyfrost.oneconfig.api.event.v1.EventManager;
import org.polyfrost.oneconfig.api.event.v1.events.ScreenOpenEvent;
import org.polyfrost.oneconfig.api.platform.v1.Platform;
import org.polyfrost.oneconfig.api.ui.v1.OneConfigUI;
import org.polyfrost.oneconfig.api.ui.v1.keybind.KeybindHelper;
import org.polyfrost.oneconfig.api.ui.v1.keybind.OneConfigKeybind;
import org.polyfrost.oneconfig.api.ui.v1.page.OneConfigDestination;
import org.polyfrost.oneconfig.api.ui.v1.page.OneConfigPages;

import java.io.File;

/**
 * Aurender's settings page in the OneConfig menu (Mods, Utility). aurender.properties stays the settings file
 * (docs/adr/0002): when the page is built its fields are overwritten with the mod's current values, and every change
 * goes through {@link AurenderMod#applySetting}, which applies it and saves it to the file. OneConfig's own
 * aurender.json is only a mirror, except for the keys, which the properties file never held.
 * <p>
 * The page has four tabs: Settings, Hide (the hide switches), Recordings and Replays. Each list tab is one card ({@link LibraryList}, the only
 * Kotlin in Aurender) read from the Library whenever the OneConfig menu opens; double-clicking an entry opens the
 * replay manager on it.
 */
public final class AurenderConfig extends Config {
    /** The page's tabs are its categories: Settings, then one per Library kind. */
    private static final String SETTINGS = "Settings";
    private static final String RECORDING = "Recording", REPLAYS = "Replays", SOUND = "Sound", KEYS = "Keys", ADVANCED = "Advanced";
    /** The hide switches' tab: parts of the screen left out of the viewer and of videos. */
    private static final String HIDE = "Hide", HIDE_WHERE = "In the viewer and videos";
    /** No upper limit (the player's wish): the largest whole number the field can hold. */
    private static final float NO_MAX = Integer.MAX_VALUE;

    // Defaults match AurenderMod's code defaults (what OneConfig's reset goes back to); onInitialized copies in the file's values.

    // ---- Recording -----------------------------------------------------------------------------------------------

    @Switch(title = "Auto-record", category = SETTINGS, subcategory = RECORDING,
            description = "Start recording on its own when you join a world, instead of waiting for the start key.")
    public static boolean autoRecord = false;

    @Number(title = "Max recording length", category = SETTINGS, subcategory = RECORDING, min = 0, max = 1440, unit = "min",
            description = "A recording stops and saves itself after this long, so a forgotten one can't fill your disk. 0 = no limit.")
    public static int maxRecordMinutes = 60;

    @Checkbox(title = "Keep only the last part", category = SETTINGS, subcategory = RECORDING,
            description = "At the max recording length, keep recording and keep only the newest stretch of that length.")
    public static boolean rollingRecording = false;

    @Switch(title = "Auto-split", category = SETTINGS, subcategory = RECORDING,
            description = "Every world change ends the recording and starts a new one, so each game is its own recording.")
    public static boolean autoSplit = true;

    @Number(title = "Minimum game time", category = SETTINGS, subcategory = RECORDING, min = 0, max = NO_MAX, unit = "s",
            description = "Recordings Aurender started by itself that are shorter than this are thrown away.")
    public static int minGameSeconds = 60;

    @Number(title = "Camera sample rate", category = SETTINGS, subcategory = RECORDING, min = 0, max = NO_MAX, unit = "/s",
            description = "How often per second the camera is saved. Lower = smaller recordings; renders blend between. 0 = every frame.")
    public static int cameraRate = 480;

    @Switch(title = "REC indicator", category = SETTINGS, subcategory = RECORDING,
            description = "Show the red REC mark on screen while recording.")
    public static boolean showIndicator = true;

    // ---- Replays -------------------------------------------------------------------------------------------------

    @Switch(title = "Replay buffer", category = SETTINGS, subcategory = REPLAYS,
            description = "Keep the last stretch of play ready, so the save replay key can save it.")
    public static boolean replayBuffer = false;

    @Number(title = "Replay length", category = SETTINGS, subcategory = REPLAYS, min = 1, max = NO_MAX, unit = "s")
    public static int replaySeconds = 20;

    /** Same order as ReplaySounds.NAMES. */
    @Dropdown(title = "Saved sound", category = SETTINGS, subcategory = REPLAYS,
            options = {"Pling", "XP orb", "Level up", "Click", "Harp", "Pop", "Off"})
    public static int savedSound = 0;

    @Slider(title = "Sound volume", category = SETTINGS, subcategory = REPLAYS, min = 0, max = 100, step = 1)
    public static float soundVolume = 50;

    @Text(title = "Cursor image", category = SETTINGS, subcategory = REPLAYS,
            description = "Drawn over menus in replays. Empty = your desktop's cursor. Or the path to a .png (tip at its top left) or a Linux cursor file.")
    public static String cursorFile = "";

    // ---- Sound (SoundCapture) -------------------------------------------------------------------------------------

    @Switch(title = "Record sound", category = SETTINGS, subcategory = SOUND,
            description = "Videos get four tracks: Minecraft, Discord, your mic and the rest of your PC.")
    public static boolean recordSound = true;

    @Switch(title = "Record mic", category = SETTINGS, subcategory = SOUND)
    public static boolean recordMic = true;

    // ---- Keys (saved by OneConfig, mirrored to Minecraft's Controls menu; only while no screen is open) -----------

    @Keybind(title = "Start recording", category = SETTINGS, subcategory = KEYS)
    public static OneConfigKeybind startKey = KeybindHelper.builder()
            .key(Platform.compatibility().keys().getKeyF6())
            .action((Runnable) Recorder::startKey)
            .build();

    @Keybind(title = "Stop recording", category = SETTINGS, subcategory = KEYS)
    public static OneConfigKeybind stopKey = KeybindHelper.builder()
            .key(Platform.compatibility().keys().getKeyF7())
            .action((Runnable) Recorder::stopKey)
            .build();

    @Keybind(title = "Save replay", category = SETTINGS, subcategory = KEYS)
    public static OneConfigKeybind saveReplayKey = KeybindHelper.builder()
            .key(Platform.compatibility().keys().getKeyPageUp())
            .action((Runnable) Recorder::saveReplayKey)
            .build();

    // ---- Advanced ------------------------------------------------------------------------------------------------

    @Text(title = "ffmpeg path", category = SETTINGS, subcategory = ADVANCED,
            description = "The ffmpeg program used to encode videos. \"ffmpeg\" = the one on your PATH.")
    public static String ffmpegPath = "ffmpeg";

    @Text(title = "VAAPI device", category = SETTINGS, subcategory = ADVANCED,
            description = "Linux AMD/Intel GPU encoding: the render node, e.g. /dev/dri/renderD128. Empty = the first one.")
    public static String vaapiDevice = "";

    @Number(title = "Warmup frames", category = SETTINGS, subcategory = ADVANCED, min = 0, max = 1000,
            description = "Frames drawn and thrown away before a render starts, so chunks and effects have settled.")
    public static int warmupFrames = 60;

    @Switch(title = "Async readback", category = SETTINGS, subcategory = ADVANCED,
            description = "Read frames back from the GPU in the background (faster). Turn off if videos show glitches.")
    public static boolean asyncReadback = true;

    // ---- Hide (AurenderMod.lookHides) ------------------------------------------------------------------------------

    @Switch(title = "HUD", category = HIDE, subcategory = HIDE_WHERE)
    public static boolean hideHud = false;

    @Switch(title = "Hand", category = HIDE, subcategory = HIDE_WHERE)
    public static boolean hideHand = false;

    @Switch(title = "Crosshair", category = HIDE, subcategory = HIDE_WHERE)
    public static boolean hideCrosshair = false;

    @Switch(title = "Chat", category = HIDE, subcategory = HIDE_WHERE)
    public static boolean hideChat = false;

    @Switch(title = "Scoreboard", category = HIDE, subcategory = HIDE_WHERE)
    public static boolean hideScoreboard = false;

    @Switch(title = "Nametags", category = HIDE, subcategory = HIDE_WHERE)
    public static boolean hideNametags = false;

    @Switch(title = "Tab list", category = HIDE, subcategory = HIDE_WHERE)
    public static boolean hideTabList = false;

    @Switch(title = "Menus", category = HIDE, subcategory = HIDE_WHERE)
    public static boolean hideMenus = false;

    @Switch(title = "Cursor arrow", category = HIDE, subcategory = HIDE_WHERE)
    public static boolean hideCursor = false;

    // ---------------------------------------------------------------------------------------------------------------

    private static AurenderConfig instance;
    private final Section recordings = new Section(Library.Kind.RECORDINGS);
    private final Section replays = new Section(Library.Kind.REPLAYS);

    public AurenderConfig() {
        super("aurender.json", "Aurender", Category.UTILITY); // no icon: OneConfig draws the name on the card
        instance = this;
        saveOnChange("autoRecord");
        saveOnChange("maxRecordMinutes");
        saveOnChange("rollingRecording");
        saveOnChange("autoSplit");
        saveOnChange("minGameSeconds");
        saveOnChange("cameraRate");
        saveOnChange("replayBuffer");
        saveOnChange("replaySeconds");
        saveOnChange("savedSound");
        saveOnChange("soundVolume");
        saveOnChange("showIndicator");
        saveOnChange("recordSound");
        saveOnChange("recordMic");
        saveOnChange("ffmpegPath");
        saveOnChange("cursorFile");
        saveOnChange("vaapiDevice");
        saveOnChange("warmupFrames");
        saveOnChange("asyncReadback");
        for (String h : AurenderMod.HIDE_SETTINGS) {
            saveOnChange(h);
        }
        EventManager.register(ScreenOpenEvent.class, (ScreenOpenEvent e) -> onScreenOpen(e.getScreen()));
    }

    /** A change on the page: apply it and save it to aurender.properties. */
    private void saveOnChange(final String option) {
        addCallback(option, () -> {
            try {
                AurenderMod.applySetting(option, String.valueOf(fieldValue(option)));
            } catch (Throwable t) {
                AurenderMod.problem("settings page " + option, t);
            }
        });
    }

    private static Object fieldValue(String option) {
        switch (option) {
            case "autoRecord": return autoRecord;
            case "maxRecordMinutes": return maxRecordMinutes;
            case "rollingRecording": return rollingRecording;
            case "autoSplit": return autoSplit;
            case "minGameSeconds": return minGameSeconds;
            case "cameraRate": return cameraRate;
            case "replayBuffer": return replayBuffer;
            case "replaySeconds": return replaySeconds;
            case "savedSound": return ReplaySounds.nameAt(savedSound);
            case "soundVolume": return Math.round(soundVolume);
            case "showIndicator": return showIndicator;
            case "recordSound": return recordSound;
            case "recordMic": return recordMic;
            case "ffmpegPath": return ffmpegPath;
            case "cursorFile": return cursorFile;
            case "vaapiDevice": return vaapiDevice;
            case "warmupFrames": return warmupFrames;
            case "asyncReadback": return asyncReadback;
            case "hideHud": return hideHud;
            case "hideHand": return hideHand;
            case "hideCrosshair": return hideCrosshair;
            case "hideChat": return hideChat;
            case "hideScoreboard": return hideScoreboard;
            case "hideNametags": return hideNametags;
            case "hideTabList": return hideTabList;
            case "hideMenus": return hideMenus;
            case "hideCursor": return hideCursor;
            default: throw new IllegalArgumentException(option);
        }
    }

    @Override
    protected void onInitialized(Tree tree) {
        // aurender.properties wins over whatever OneConfig loaded from aurender.json
        autoRecord = AurenderMod.autoRecord;
        maxRecordMinutes = AurenderMod.maxRecordMinutes;
        rollingRecording = AurenderMod.rollingRecording;
        autoSplit = AurenderMod.autoSplit;
        minGameSeconds = AurenderMod.minGameSeconds;
        cameraRate = AurenderMod.cameraRate;
        replayBuffer = AurenderMod.replayBuffer;
        replaySeconds = AurenderMod.replaySeconds;
        savedSound = ReplaySounds.indexOf(AurenderMod.savedSound);
        soundVolume = AurenderMod.soundVolume;
        showIndicator = AurenderMod.showIndicator;
        recordSound = AurenderMod.recordSound;
        recordMic = AurenderMod.recordMic;
        ffmpegPath = AurenderMod.ffmpegPath;
        cursorFile = AurenderMod.cursorFile;
        vaapiDevice = AurenderMod.vaapiDevice;
        warmupFrames = AurenderMod.warmupFrames;
        asyncReadback = AurenderMod.asyncReadback;
        hideHud = AurenderMod.hideHud;
        hideHand = AurenderMod.hideHand;
        hideCrosshair = AurenderMod.hideCrosshair;
        hideChat = AurenderMod.hideChat;
        hideScoreboard = AurenderMod.hideScoreboard;
        hideNametags = AurenderMod.hideNametags;
        hideTabList = AurenderMod.hideTabList;
        hideMenus = AurenderMod.hideMenus;
        hideCursor = AurenderMod.hideCursor;

        recordings.build(tree);
        replays.build(tree);
        save();
    }

    /** The OneConfig menu is opening: read both folders again, so a recording saved since shows up. */
    private void onScreenOpen(Object screen) {
        try {
            if (OneConfigUI.isOneConfigScreen(screen)) {
                recordings.list.refresh();
                replays.list.refresh();
            }
        } catch (Throwable t) {
            AurenderMod.problem("settings page lists", t);
        }
    }

    /** A double-clicked list entry: the replay manager on it (unless it vanished since the list was read). */
    static void openManager(Library.Kind kind, File file) {
        if (!file.isFile()) {
            if (instance != null) {
                (kind == Library.Kind.REPLAYS ? instance.replays : instance.recordings).list.refresh();
            }
            return;
        }
        Platform.screen().display(new ReplayManagerScreen(kind, file));
    }

    /** Opens the OneConfig menu on the Aurender page (Done in the replay manager). */
    static void openPage() {
        try {
            OneConfigUI.open(destination());
        } catch (Throwable t) {
            AurenderMod.problem("open settings page", t);
            Minecraft.getMinecraft().displayGuiScreen(null);
        }
    }

    private static OneConfigDestination destination() {
        // the mod card's route is keyed by the config's tree id ("aurender.json")
        return new OneConfigDestination.ModConfig(OneConfigPages.modConfig(instance != null ? instance.id : "aurender.json"));
    }

    // ---------------------------------------------------------------------------------------------------------------

    /** One list tab: the list card, then a button for the kind's videos folder. */
    private static final class Section {
        private final Library.Kind kind;
        final LibraryList list;

        Section(Library.Kind kind) {
            this.kind = kind;
            this.list = new LibraryList(kind);
        }

        void build(Tree tree) {
            Row card = new Row(kind.folder + "_list", kind.title, null, kind.title, null, null);
            card.addMetadata("visualizer", list.getVisualizer());
            card.addMetadata("fullWidth", true);
            card.addMetadata("hideLabel", true);
            tree.put(card);
            tree.put(new Row(kind.folder + "_videos", "Videos folder", "Where videos rendered from your " + kind.folder + " go.",
                    kind.title, "Open folder", () -> Library.openFolder(Library.videos(kind))));
            list.refresh();
        }
    }

    /** A row on a list tab: a button (with {@code action}), or whatever visualizer is put on it afterwards. */
    private static final class Row extends Property<Void> {
        Row(String id, String title, String description, String tab, String buttonText, Runnable action) {
            super(id, title, description, Void.class);
            addMetadata("visualizer", Visualizer.ButtonVisualizer.class);
            if (action != null) {
                addMetadata("text", buttonText);
                addMetadata("runnable", (Runnable) () -> {
                    try {
                        action.run();
                    } catch (Throwable t) {
                        AurenderMod.problem("settings page button " + id, t);
                    }
                });
            }
            addMetadata("category", tab);
            addMetadata("subcategory", tab);
        }

        @Override
        public Void get() {
            return null;
        }

        @Override
        public boolean setReferential(Void value) {
            return false;
        }

        @Override
        protected void set0(Void value) {
        }
    }
}
