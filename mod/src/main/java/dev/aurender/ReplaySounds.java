package dev.aurender;

import net.minecraft.client.Minecraft;
import net.minecraft.client.audio.ISound;
import net.minecraft.client.audio.PositionedSound;
import net.minecraft.util.ResourceLocation;

/**
 * What the player hears when the save-replay key has done its work: the sound picked on the settings page when the
 * replay is saved, a low note-block bass when it failed. Both follow the sound volume, and both are silent when the
 * picked sound is Off. No chat message.
 */
final class ReplaySounds {
    /** Settings names, in the order of the settings page's dropdown (AurenderConfig.savedSound). */
    static final String[] NAMES = {"pling", "orb", "levelup", "click", "harp", "pop", "off"};
    private static final String[] SOUNDS = {"note.pling", "random.orb", "random.levelup", "random.click", "note.harp", "random.pop", null};
    private static final String FAILED = "note.bass";

    private ReplaySounds() {
    }

    /** The settings name for a dropdown index, or the default when out of range. */
    static String nameAt(int index) {
        return index >= 0 && index < NAMES.length ? NAMES[index] : NAMES[0];
    }

    /** The dropdown index of a settings name (the default for an unknown one). */
    static int indexOf(String name) {
        for (int i = 0; i < NAMES.length; i++) {
            if (NAMES[i].equals(name)) {
                return i;
            }
        }
        return 0;
    }

    static void saved() {
        String sound = SOUNDS[indexOf(AurenderMod.savedSound)];
        if (sound != null) {
            play(sound, 1.0f);
        }
    }

    static void failed() {
        if (SOUNDS[indexOf(AurenderMod.savedSound)] != null) {
            play(FAILED, 0.5f);
        }
    }

    /** SelfTest's sync check: a menu click at full volume, played right now (client thread). */
    static void testClick() {
        Minecraft.getMinecraft().getSoundHandler().playSound(new Ui(new ResourceLocation("random.click"), 1.0f, 1.0f));
    }

    /** A sound heard the same everywhere (like a menu click), at our own volume. */
    private static final class Ui extends PositionedSound {
        Ui(ResourceLocation sound, float volume, float pitch) {
            super(sound);
            this.volume = volume;
            this.pitch = pitch;
            this.attenuationType = ISound.AttenuationType.NONE;
        }
    }

    private static void play(final String sound, final float pitch) {
        final float volume = AurenderMod.soundVolume / 100f;
        if (volume <= 0) {
            return;
        }
        final Minecraft mc = Minecraft.getMinecraft();
        Runnable r = new Runnable() {
            public void run() {
                try {
                    mc.getSoundHandler().playSound(new Ui(new ResourceLocation(sound), volume, pitch));
                } catch (Throwable t) {
                    AurenderMod.problem("replay sound", t);
                }
            }
        };
        if (mc.isCallingFromMinecraftThread()) {
            r.run();
        } else {
            mc.addScheduledTask(r);
        }
    }
}
