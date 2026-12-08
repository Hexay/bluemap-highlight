package bluemaphighlight.live;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.World;

import bluemaphighlight.model.WorldIndex;

/**
 * Chunks with block changes, rescanned once they have been quiet for the rescan delay so bursts (explosions, fluids,
 * pistons) cost one scan. Main thread only: {@link #tick} takes the snapshots and hands them to {@code sink}.
 */
public final class DirtyChunks {

    /** Snapshots taken per tick at most; the rest wait for the next tick. */
    private static final int MAX_PER_TICK = 64;

    private final Map<UUID, Map<Long, Long>> dueTicks = new HashMap<>();
    private final long delayTicks;
    private final Consumer<Chunk> sink;
    private long tick;

    public DirtyChunks(int delaySeconds, Consumer<Chunk> sink) {
        this.delayTicks = delaySeconds * 20L;
        this.sink = sink;
    }

    public void mark(World world, int chunkX, int chunkZ) {
        dueTicks.computeIfAbsent(world.getUID(), k -> new HashMap<>())
                .put(WorldIndex.key(chunkX, chunkZ), tick + delayTicks);
    }

    public void markBlock(World world, int blockX, int blockZ) {
        mark(world, blockX >> 4, blockZ >> 4);
    }

    /** Call every tick. */
    public void tick() {
        tick++;
        int budget = MAX_PER_TICK;
        for (Iterator<Map.Entry<UUID, Map<Long, Long>>> worlds = dueTicks.entrySet().iterator(); worlds.hasNext(); ) {
            Map.Entry<UUID, Map<Long, Long>> entry = worlds.next();
            World world = Bukkit.getWorld(entry.getKey());
            if (world == null) {
                worlds.remove();
                continue;
            }
            for (Iterator<Map.Entry<Long, Long>> it = entry.getValue().entrySet().iterator(); it.hasNext(); ) {
                Map.Entry<Long, Long> chunk = it.next();
                if (chunk.getValue() > tick) continue;
                if (budget-- <= 0) return;
                it.remove();
                int x = WorldIndex.keyX(chunk.getKey()), z = WorldIndex.keyZ(chunk.getKey());
                // an unloaded chunk was already scanned by the unload hook
                if (world.isChunkLoaded(x, z)) sink.accept(world.getChunkAt(x, z));
            }
            if (entry.getValue().isEmpty()) worlds.remove();
        }
    }
}
