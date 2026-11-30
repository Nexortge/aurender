package dev.aurender;

import net.minecraft.entity.Entity;
import net.minecraft.world.World;

import java.util.List;
import java.util.function.Consumer;

/**
 * What a live tick does for entities that left the world (the start of World#updateEntities), without ticking anyone.
 * <p>
 * The replay applies the packets from before a clip's start at once, with no ticks between them, so dead entities
 * and those of unloaded chunks piled up until the first tick. That tick's cleanup matches entities by id
 * (Entity#equals compares ids): a player who died earlier, whose old copy sat in a chunk that then unloaded, and
 * who came back with the same id was taken out of the world together with the old copy. He stayed drawn where he
 * spawned and never moved (the red player of replay-20261130-214413). Run at every tick boundary of that stretch,
 * the old copies leave when they would have live, before a new one with their id shows up.
 */
final class EntityPurge {
    private EntityPurge() {
    }

    /**
     * @param unloaded  the world's unloadedEntityList (protected: an accessor in the game, reflection in the harness)
     * @param onRemoved the world's onEntityRemoved (protected too)
     */
    static void run(World world, List<Entity> unloaded, Consumer<Entity> onRemoved) {
        // Vanilla checks isChunkLoaded(x, z, true) before removing from the chunk; on the client that is always true,
        // and an unloaded spot gives the blank chunk, which ignores the removal.
        if (!unloaded.isEmpty()) {
            world.loadedEntityList.removeAll(unloaded);
            for (Entity e : unloaded) {
                if (e.addedToChunk) {
                    world.getChunkFromChunkCoords(e.chunkCoordX, e.chunkCoordZ).removeEntity(e);
                }
            }
            for (Entity e : unloaded) {
                onRemoved.accept(e);
            }
            unloaded.clear();
        }
        List<Entity> loaded = world.loadedEntityList;
        for (int i = 0; i < loaded.size(); i++) {
            Entity e = loaded.get(i);
            if (e.isDead) {
                if (e.addedToChunk) {
                    world.getChunkFromChunkCoords(e.chunkCoordX, e.chunkCoordZ).removeEntity(e);
                }
                loaded.remove(i--);
                onRemoved.accept(e);
            }
        }
    }
}
