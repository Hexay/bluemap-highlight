package bluemaphighlight.live;

import java.util.Map;

import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;

import bluemaphighlight.match.BlockMatcher;
import bluemaphighlight.model.ChunkHits;

/** Finds highlighted blocks in a loaded chunk's snapshot; safe off the main thread. */
public final class SnapshotScanner {

    private final long[] masksByMaterial = new long[Material.values().length];
    private final int layers;

    public SnapshotScanner(BlockMatcher matcher, int layers) {
        this.layers = layers;
        for (Map.Entry<String, Long> e : matcher.masks().entrySet()) {
            Material material = Material.matchMaterial(e.getKey());
            if (material != null && material.isBlock()) masksByMaterial[material.ordinal()] |= e.getValue();
        }
    }

    /** Block ids in the config that this server does not know, for a startup warning. */
    public static boolean isKnownBlock(String blockId) {
        Material material = Material.matchMaterial(blockId);
        return material != null && material.isBlock();
    }

    public boolean matches(Material material) {
        return masksByMaterial[material.ordinal()] != 0;
    }

    public ChunkHits scan(ChunkSnapshot snapshot, int minY, int maxY) {
        ChunkHits.Builder hits = new ChunkHits.Builder(layers);
        int baseX = snapshot.getX() << 4, baseZ = snapshot.getZ() << 4;
        for (int sectionY = minY; sectionY < maxY; sectionY += 16) {
            if (snapshot.isSectionEmpty((sectionY - minY) >> 4)) continue;
            for (int y = sectionY; y < sectionY + 16 && y < maxY; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        long mask = masksByMaterial[snapshot.getBlockType(x, y, z).ordinal()];
                        if (mask != 0) hits.add(mask, baseX + x, y, baseZ + z);
                    }
                }
            }
        }
        return hits.build();
    }
}
