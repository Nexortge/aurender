package dev.subframe;

import net.minecraft.client.Minecraft;
import org.polyfrost.oneconfig.api.config.v1.Config;
import org.polyfrost.oneconfig.api.config.v1.Node;
import org.polyfrost.oneconfig.api.config.v1.Property;
import org.polyfrost.oneconfig.api.config.v1.Tree;
import org.polyfrost.oneconfig.api.config.v1.Visualizer;
import org.polyfrost.oneconfig.api.config.v1.annotations.Keybind;
import org.polyfrost.oneconfig.api.config.v1.annotations.Number;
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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Aurender's settings page in the OneConfig menu (Mods, Utility). aurender.properties stays the settings file
 * (docs/adr/0002): when the page is built its fields are overwritten with the mod's current values, and every change
 * goes through {@link SubFrameMod#applySetting}, which applies it and saves it to the file. OneConfig's own
 * aurender.json is only a mirror, except for the two keys, which the properties file never held.
 * <p>
 * The Recordings and Replays sections are lists of {@value Library#PAGE_SIZE} button rows each, filled from the
 * Library whenever the OneConfig menu opens; clicking one opens the replay manager on it.
 */
public final class AurenderConfig extends Config {
    private static final String RECORDING = "Recording", KEYS = "Keys", ADVANCED = "Advanced";

    // Defaults are luka's code defaults (what OneConfig's reset goes back to); onInitialized copies in the file's values.

    // ---- Recording -----------------------------------------------------------------------------------------------

    @Switch(title = "Auto-record", subcategory = RECORDING,
            description = "Start recording on its own when you join a world, instead of waiting for the start key.")
    public static boolean autoRecord = false;

    @Number(title = "Max video length", subcategory = RECORDING, min = 0, max = 100000, unit = "s",
            description = "A render stops after this many seconds of video. 0 = no limit.")
    public static int maxSeconds = 0;

    @Switch(title = "REC indicator", subcategory = RECORDING,
            description = "Show the red REC mark on screen while recording.")
    public static boolean showIndicator = true;

    @Switch(title = "Show containers", subcategory = RECORDING,
            description = "Draw the chests and inventories you opened while recording in the viewer and in videos.")
    public static boolean showContainers = true;

    // ---- Keys (saved by OneConfig, mirrored to Minecraft's Controls menu; only while no screen is open) -----------

    @Keybind(title = "Start recording", subcategory = KEYS)
    public static OneConfigKeybind startKey = KeybindHelper.builder()
            .key(Platform.compatibility().keys().getKeyF6())
            .action((Runnable) Recorder::startKey)
            .build();

    @Keybind(title = "Stop recording", subcategory = KEYS)
    public static OneConfigKeybind stopKey = KeybindHelper.builder()
            .key(Platform.compatibility().keys().getKeyF7())
            .action((Runnable) Recorder::stopKey)
            .build();

    // ---- Advanced ------------------------------------------------------------------------------------------------

    @Text(title = "ffmpeg path", subcategory = ADVANCED,
            description = "The ffmpeg program used to encode videos. \"ffmpeg\" = the one on your PATH.")
    public static String ffmpegPath = "ffmpeg";

    @Text(title = "VAAPI device", subcategory = ADVANCED,
            description = "Linux AMD/Intel GPU encoding: the render node, e.g. /dev/dri/renderD128. Empty = the first one.")
    public static String vaapiDevice = "";

    @Number(title = "Warmup frames", subcategory = ADVANCED, min = 0, max = 1000,
            description = "Frames drawn and thrown away before a render starts, so chunks and effects have settled.")
    public static int warmupFrames = 60;

    @Switch(title = "Async readback", subcategory = ADVANCED,
            description = "Read frames back from the GPU in the background (faster). Turn off if videos show glitches.")
    public static boolean asyncReadback = true;

    // ---------------------------------------------------------------------------------------------------------------

    private static AurenderConfig instance;
    private final Section recordings = new Section(Library.Kind.RECORDINGS);
    private final Section replays = new Section(Library.Kind.REPLAYS);

    public AurenderConfig() {
        super("aurender.json", "assets/aurender/icon.png", "Aurender", Category.UTILITY);
        instance = this;
        saveOnChange("autoRecord");
        saveOnChange("maxSeconds");
        saveOnChange("showIndicator");
        saveOnChange("showContainers");
        saveOnChange("ffmpegPath");
        saveOnChange("vaapiDevice");
        saveOnChange("warmupFrames");
        saveOnChange("asyncReadback");
        EventManager.register(ScreenOpenEvent.class, (ScreenOpenEvent e) -> onScreenOpen(e.getScreen()));
    }

    /** A change on the page: apply it and save it to aurender.properties. */
    private void saveOnChange(final String option) {
        addCallback(option, () -> {
            try {
                SubFrameMod.applySetting(option, String.valueOf(fieldValue(option)));
            } catch (Throwable t) {
                SubFrameMod.problem("settings page " + option, t);
            }
        });
    }

    private static Object fieldValue(String option) {
        switch (option) {
            case "autoRecord": return autoRecord;
            case "maxSeconds": return maxSeconds;
            case "showIndicator": return showIndicator;
            case "showContainers": return showContainers;
            case "ffmpegPath": return ffmpegPath;
            case "vaapiDevice": return vaapiDevice;
            case "warmupFrames": return warmupFrames;
            case "asyncReadback": return asyncReadback;
            default: throw new IllegalArgumentException(option);
        }
    }

    @Override
    protected void onInitialized(Tree tree) {
        // aurender.properties wins over whatever OneConfig loaded from aurender.json
        autoRecord = SubFrameMod.autoRecord;
        maxSeconds = SubFrameMod.maxSeconds;
        showIndicator = SubFrameMod.showIndicator;
        showContainers = SubFrameMod.showContainers;
        ffmpegPath = SubFrameMod.ffmpegPath;
        vaapiDevice = SubFrameMod.vaapiDevice;
        warmupFrames = SubFrameMod.warmupFrames;
        asyncReadback = SubFrameMod.asyncReadback;

        // the lists go between Keys and Advanced: take the Advanced rows out and put them back after the lists
        List<Node> advanced = new ArrayList<Node>();
        for (Node n : new ArrayList<Node>(tree.map.values())) {
            if (ADVANCED.equals(n.getMetadata("subcategory"))) {
                advanced.add(n);
                tree.remove(n.getID());
            }
        }
        recordings.build(tree);
        replays.build(tree);
        for (Node n : advanced) {
            tree.put(n);
        }
        recordings.refill();
        replays.refill();
        save();
    }

    /** The OneConfig menu is opening: refill both lists (a fresh open starts again at the newest page). */
    private void onScreenOpen(Object screen) {
        try {
            if (!OneConfigUI.isOneConfigScreen(screen)) {
                return;
            }
            Object from = Minecraft.getMinecraft().currentScreen;
            // back from paging (the page reopens itself) or from the replay manager: stay on the same page
            boolean fresh = !OneConfigUI.isOneConfigScreen(from) && !(from instanceof ReplayManagerScreen);
            recordings.refill(fresh);
            replays.refill(fresh);
        } catch (Throwable t) {
            SubFrameMod.problem("settings page lists", t);
        }
    }

    /** Opens the OneConfig menu on the Aurender page (Done in the replay manager). */
    static void openPage() {
        try {
            OneConfigUI.open(destination());
        } catch (Throwable t) {
            SubFrameMod.problem("open settings page", t);
            Minecraft.getMinecraft().displayGuiScreen(null);
        }
    }

    private static OneConfigDestination destination() {
        // the mod card's route is keyed by the config's tree id ("aurender.json")
        return new OneConfigDestination.ModConfig(OneConfigPages.modConfig(instance != null ? instance.id : "aurender.json"));
    }

    // ---------------------------------------------------------------------------------------------------------------

    /** One list on the page: a folder button, {@value Library#PAGE_SIZE} entry rows, a message when empty, page buttons. */
    private static final class Section {
        private final Library.Kind kind;
        private final String subcategory;
        private final Label[] names = new Label[Library.PAGE_SIZE];
        private final List<Row> rows = new ArrayList<Row>();
        private final Label pageLabel = new Label();
        private List<File> all = Collections.emptyList();
        private List<File> shown = Collections.emptyList();
        private int page;

        Section(Library.Kind kind) {
            this.kind = kind;
            this.subcategory = kind.title;
        }

        void build(Tree tree) {
            rows.clear();
            String id = kind.folder;
            add(tree, new Row(id + "_open", "Open " + kind.folder, "The " + kind.folder + "/videos folder, where rendered videos go.",
                    "Open folder", subcategory, this::openFolder, () -> Property.Display.SHOWN));
            Row empty = new Row(id + "_empty", "No " + kind.folder + " yet", kind.emptyMessage, null, subcategory, null,
                    () -> all.isEmpty() ? Property.Display.SHOWN : Property.Display.HIDDEN);
            empty.addMetadata("visualizer", Visualizer.InfoVisualizer.class); // a message, no button
            add(tree, empty);
            for (int i = 0; i < names.length; i++) {
                final int slot = i;
                names[i] = new Label();
                add(tree, new Row(id + "_" + i, names[i], null, "Open", subcategory, () -> click(slot),
                        () -> slot < shown.size() ? Property.Display.SHOWN : Property.Display.HIDDEN));
            }
            add(tree, new Row(id + "_next", pageLabel, null, "Next page", subcategory, () -> turn(1),
                    () -> all.isEmpty() ? Property.Display.HIDDEN
                            : page < Library.pageCount(all.size()) - 1 ? Property.Display.SHOWN : Property.Display.DISABLED));
            add(tree, new Row(id + "_prev", "Newer " + kind.folder, null, "Previous page", subcategory, () -> turn(-1),
                    () -> page > 0 ? Property.Display.SHOWN : Property.Display.HIDDEN));
        }

        private void add(Tree tree, Row row) {
            rows.add(row);
            tree.put(row);
        }

        void refill() {
            refill(false);
        }

        /** Reads the folder again and refills the rows' titles; {@code fresh} goes back to the newest page. */
        void refill(boolean fresh) {
            all = Library.list(kind);
            page = fresh ? 0 : Library.clampPage(page, all.size());
            shown = Library.page(all, page);
            for (int i = 0; i < names.length; i++) {
                if (names[i] != null) {
                    names[i].text = i < shown.size() ? Library.baseName(shown.get(i)) : "-";
                }
            }
            pageLabel.text = "Page " + (page + 1) + " of " + Library.pageCount(all.size()) + " (" + all.size() + " " + kind.noun
                    + (all.size() == 1 ? "" : "s") + ")";
            for (Row r : rows) {
                r.revaluateDisplay();
            }
        }

        private void click(int slot) {
            if (slot >= shown.size()) {
                return;
            }
            File f = shown.get(slot);
            if (!f.isFile()) {
                // deleted or renamed outside the game since the page was filled
                refill();
                return;
            }
            Platform.screen().display(new ReplayManagerScreen(kind, f));
        }

        private void turn(int by) {
            page = Library.clampPage(page + by, all.size());
            refill();
            // the menu does not redraw a row whose title changed, so open the page again (a new screen draws everything)
            Object screen = OneConfigUI.createScreen(destination());
            if (screen != null) {
                Platform.screen().display(screen);
            }
        }

        private void openFolder() {
            Library.openFolder(Library.videos(kind));
        }
    }

    /** A title that can change after the row is built (OneConfig only lets a node's title be set once). */
    private static final class Label {
        volatile String text = "-";

        @Override
        public String toString() {
            return text;
        }
    }

    /** A button row with its own title object and a display rule that is checked again on every refill. */
    private static final class Row extends Property<Void> {
        Row(String id, Object title, String description, String buttonText, String subcategory, Runnable action,
            java.util.function.Supplier<Property.Display> display) {
            super(id, title, description, Void.class);
            addMetadata("visualizer", Visualizer.ButtonVisualizer.class);
            if (action != null) {
                addMetadata("text", buttonText);
                addMetadata("runnable", (Runnable) () -> {
                    try {
                        action.run();
                    } catch (Throwable t) {
                        SubFrameMod.problem("settings page button " + id, t);
                    }
                });
            }
            addMetadata("category", "General");
            addMetadata("subcategory", subcategory);
            addDisplayCondition(display);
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
