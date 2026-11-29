package dev.subframe;

import java.util.ArrayList;
import java.util.List;

/**
 * When the live connection changed worlds, from the packets themselves: a Join Game, or a Respawn into another
 * dimension (both make the client throw its world away and build a new one). Hypixel sends two quick respawns
 * (away and back) when it moves you to another server, so that is two changes close together.
 * <p>
 * Used when a recording or replay is written: spool packets from before the last world change at or before the
 * file's first frame that only describe the old world are left out, so a clip saved hours into a session is about
 * as small as one saved right after joining. It is a filter and not a hard cut on purpose: Join Game is the only
 * packet that names the player's own entity id, and many servers send the scoreboard, teams and tab list only once.
 */
final class WorldChanges {
    static final int JOIN_GAME = 0x01, RESPAWN = 0x07;

    /** Spool times of the changes, oldest first. */
    private final List<Long> times = new ArrayList<Long>();
    private int dimension = Integer.MIN_VALUE;

    /** Every spooled play packet, in order (the network thread). */
    synchronized void packet(int id, byte[] data, long t) {
        if (id == JOIN_GAME && data.length >= 6) {
            // int entity id, byte game mode, byte dimension
            dimension = data[5];
            times.add(t);
        } else if (id == RESPAWN && data.length >= 4) {
            int dim = ((data[0] & 0xFF) << 24) | ((data[1] & 0xFF) << 16) | ((data[2] & 0xFF) << 8) | (data[3] & 0xFF);
            if (dim != dimension) {
                dimension = dim;
                times.add(t);
            }
        }
    }

    /** The time of the last world change at or before {@code t}, or {@link Long#MIN_VALUE} when there was none. */
    synchronized long lastAtOrBefore(long t) {
        for (int i = times.size() - 1; i >= 0; i--) {
            if (times.get(i) <= t) {
                return times.get(i);
            }
        }
        return Long.MIN_VALUE;
    }

    /**
     * Packets that only describe a world: chunks and blocks, entities (spawns, moves, metadata, equipment,
     * effects, removal), tile entities and maps, sounds, particles and effects. After a world change they point at
     * a world that is gone. Everything else (Join Game, scoreboard, teams, tab list, abilities, game state,
     * inventory, Aurender's markers) still matters and is kept.
     */
    static boolean describesOldWorld(int id) {
        switch (id) {
            case 0x04: // entity equipment
            case 0x0A: // use bed
            case 0x0B: // animation
            case 0x0C: // spawn player
            case 0x0D: // collect item
            case 0x0E: // spawn object
            case 0x0F: // spawn mob
            case 0x10: // spawn painting
            case 0x11: // spawn experience orb
            case 0x12: // entity velocity
            case 0x13: // destroy entities
            case 0x14: // entity
            case 0x15: // entity relative move
            case 0x16: // entity look
            case 0x17: // entity look and relative move
            case 0x18: // entity teleport
            case 0x19: // entity head look
            case 0x1A: // entity status
            case 0x1B: // attach entity
            case 0x1C: // entity metadata
            case 0x1D: // entity effect
            case 0x1E: // remove entity effect
            case 0x20: // entity properties
            case 0x21: // chunk data
            case 0x22: // multi block change
            case 0x23: // block change
            case 0x24: // block action
            case 0x25: // block break animation
            case 0x26: // map chunk bulk
            case 0x27: // explosion
            case 0x28: // effect
            case 0x29: // sound effect
            case 0x2A: // particles
            case 0x2C: // spawn global entity
            case 0x33: // update sign
            case 0x34: // maps
            case 0x35: // update tile entity
            case 0x49: // update entity NBT
                return true;
            default:
                return false;
        }
    }
}
