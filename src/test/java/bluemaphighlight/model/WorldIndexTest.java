package bluemaphighlight.model;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import bluemaphighlight.config.Layer;

class WorldIndexTest {

    private static final List<Layer> LAYERS =
            List.of(new Layer(0, "chests", "Chests", List.of("minecraft:chest"), "#ffffff", false, 3));

    private static ChunkHits hits(int... xyz) {
        return new ChunkHits(new int[][]{xyz});
    }

    @Test
    void replacingAChunkUpdatesTotalsAndEmptiesRegions() {
        WorldIndex index = new WorldIndex("w", LAYERS);
        index.putSaved(-1, 0, hits(-5, 64, 3), s -> {});
        assertEquals(1, index.total(0));
        assertEquals(Set.of(WorldIndex.key(-1, 0)), index.drainDirtyRegions());

        index.putSaved(-1, 0, ChunkHits.EMPTY, s -> {});
        assertEquals(0, index.total(0));
        assertTrue(index.regionKeys().isEmpty());
        assertEquals(Set.of(WorldIndex.key(-1, 0)), index.drainDirtyRegions());
    }

    @Test
    void liveScanWinsOverSavedData() {
        WorldIndex index = new WorldIndex("w", LAYERS);
        index.putLive(0, 0, hits(1, 2, 3), s -> {});
        index.putSaved(0, 0, ChunkHits.EMPTY, s -> {});
        assertEquals(1, index.total(0));
    }

    @Test
    void capTruncatesAndWarnsOnce() {
        WorldIndex index = new WorldIndex("w", LAYERS);
        List<String> warnings = new ArrayList<>();
        index.putSaved(0, 0, hits(0, 0, 0, 1, 0, 0), warnings::add);
        index.putSaved(1, 0, hits(16, 0, 0, 17, 0, 0), warnings::add);
        index.putSaved(2, 0, hits(32, 0, 0), warnings::add);
        assertEquals(3, index.total(0));
        assertArrayEquals(new int[]{16, 0, 0}, index.region(0).get(1).layer(0));
        assertEquals(1, warnings.size());
    }
}
