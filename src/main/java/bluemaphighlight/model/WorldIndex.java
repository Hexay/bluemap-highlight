package bluemaphighlight.model;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import bluemaphighlight.config.Layer;

/**
 * Highlighted blocks of one world, grouped by region (512×512) and chunk. Not thread-safe: only the plugin's worker
 * thread touches it (see {@link bluemaphighlight.HighlightService}).
 */
public final class WorldIndex {

    private final String worldName;
    private final List<Layer> layers;
    private final Map<Long, Map<Integer, ChunkHits>> regions = new HashMap<>();
    private final long[] totals;
    private final boolean[] capWarned;
    private final Set<Long> dirtyRegions = new HashSet<>();
    /** Chunks scanned from a live snapshot this session; region-file results for them are stale. */
    private final Set<Long> liveChunks = new HashSet<>();

    public WorldIndex(String worldName, List<Layer> layers) {
        this.worldName = worldName;
        this.layers = layers;
        this.totals = new long[layers.size()];
        this.capWarned = new boolean[layers.size()];
    }

    public static long key(int x, int z) {
        return ((long) x << 32) | (z & 0xFFFFFFFFL);
    }

    public static int keyX(long key) {
        return (int) (key >> 32);
    }

    public static int keyZ(long key) {
        return (int) key;
    }

    public String worldName() {
        return worldName;
    }

    /** Replaces a chunk's hits from a live snapshot; later region-file results for it are ignored. */
    public void putLive(int chunkX, int chunkZ, ChunkHits hits, Consumer<String> warn) {
        liveChunks.add(key(chunkX, chunkZ));
        put(chunkX, chunkZ, hits, warn);
    }

    /** The chunk was unloaded: its next save holds everything its live scans saw, so region-file results count again. */
    public void forgetLive(int chunkX, int chunkZ) {
        liveChunks.remove(key(chunkX, chunkZ));
    }

    /** Replaces a chunk's hits from its region file, unless a live scan already superseded it. */
    public void putSaved(int chunkX, int chunkZ, ChunkHits hits, Consumer<String> warn) {
        if (!liveChunks.contains(key(chunkX, chunkZ))) put(chunkX, chunkZ, hits, warn);
    }

    private void put(int chunkX, int chunkZ, ChunkHits hits, Consumer<String> warn) {
        long regionKey = key(chunkX >> 5, chunkZ >> 5);
        int local = ((chunkZ & 31) << 5) | (chunkX & 31);
        Map<Integer, ChunkHits> region = regions.get(regionKey);
        ChunkHits old = region == null ? null : region.get(local);
        if (old == null && hits.isEmpty()) return;
        if (old != null) for (int l = 0; l < totals.length; l++) totals[l] -= old.count(l);
        ChunkHits capped = applyCaps(hits, warn);
        if (capped.isEmpty()) {
            if (region != null) {
                region.remove(local);
                if (region.isEmpty()) regions.remove(regionKey);
            }
        } else {
            regions.computeIfAbsent(regionKey, k -> new HashMap<>()).put(local, capped);
        }
        dirtyRegions.add(regionKey);
    }

    private ChunkHits applyCaps(ChunkHits hits, Consumer<String> warn) {
        int[][] out = null;
        for (Layer layer : layers) {
            int l = layer.index(), n = hits.count(l);
            long room = Math.max(0, layer.maxBlocks() - totals[l]);
            if (n > room) {
                if (out == null) out = hits.byLayer().clone();
                out[l] = room == 0 ? null : Arrays.copyOf(hits.byLayer()[l], (int) room * 3);
                if (!capWarned[l]) {
                    capWarned[l] = true;
                    warn.accept("Layer '" + layer.id() + "' reached max-blocks (" + layer.maxBlocks() + ") in world '"
                            + worldName + "'; further blocks are not shown. Raise max-blocks or narrow its blocks.");
                }
                n = (int) room;
            }
            totals[l] += n;
        }
        return out == null ? hits : new ChunkHits(out);
    }

    /** Hits of every chunk in a region, or an empty map. */
    public Map<Integer, ChunkHits> region(long regionKey) {
        Map<Integer, ChunkHits> region = regions.get(regionKey);
        return region == null ? Map.of() : region;
    }

    public Set<Long> regionKeys() {
        return regions.keySet();
    }

    /** Regions changed since the last call. */
    public Set<Long> drainDirtyRegions() {
        Set<Long> out = Set.copyOf(dirtyRegions);
        dirtyRegions.clear();
        return out;
    }

    public long total(int layer) {
        return totals[layer];
    }
}
