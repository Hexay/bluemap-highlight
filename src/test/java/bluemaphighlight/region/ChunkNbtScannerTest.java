package bluemaphighlight.region;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import bluemaphighlight.config.Layer;
import bluemaphighlight.match.BlockMatcher;
import bluemaphighlight.model.ChunkHits;

class ChunkNbtScannerTest {

    private static final List<Layer> LAYERS = List.of(
            new Layer(0, "chests", "Chests", List.of("minecraft:chest"), "#ffffff", false, 1000),
            new Layer(1, "ores", "Ores", List.of("minecraft:diamond_ore"), "#ffffff", false, 1000));
    private static final ChunkNbtScanner SCANNER = new ChunkNbtScanner(new BlockMatcher(LAYERS), LAYERS.size());

    private static Map<String, Object> block(String name) {
        return Map.of("Name", name, "Properties", Map.of("facing", "north"));
    }

    /** Packs palette indices the 1.16+ way: no entry spans two longs. */
    static long[] pack(int[] indices, int bits) {
        int perLong = 64 / bits;
        long[] data = new long[(indices.length + perLong - 1) / perLong];
        for (int i = 0; i < indices.length; i++) data[i / perLong] |= (long) indices[i] << ((i % perLong) * bits);
        return data;
    }

    /** Packs the pre-1.16 way: entries run across long boundaries. */
    static long[] packSpanning(int[] indices, int bits) {
        long[] data = new long[indices.length * bits / 64];
        for (int i = 0; i < indices.length; i++) {
            long bit = (long) i * bits;
            int word = (int) (bit >>> 6), offset = (int) (bit & 63);
            data[word] |= (long) indices[i] << offset;
            if (offset + bits > 64) data[word + 1] |= (long) indices[i] >>> (64 - offset);
        }
        return data;
    }

    private static ChunkHits scan(Map<String, Object> root, int chunkX, int chunkZ) throws IOException {
        return SCANNER.scan(new DataInputStream(new ByteArrayInputStream(NbtWriter.root(root))), chunkX, chunkZ);
    }

    private static int index(int x, int y, int z) {
        return (y << 8) | (z << 4) | x;
    }

    @Test
    void modernPackedSectionFindsExactPositions() throws IOException {
        // 17 palette entries → 5 bits, 12 per long: exercises the non-spanning layout
        List<Object> palette = new java.util.ArrayList<>();
        palette.add(block("minecraft:stone"));
        for (int i = 1; i < 16; i++) palette.add(block("minecraft:filler_" + i));
        palette.add(block("minecraft:chest"));
        int[] indices = new int[4096];
        indices[index(3, 4, 7)] = 16;
        indices[index(15, 15, 15)] = 16;
        Map<String, Object> section = Map.of("Y", (byte) -2, "block_states",
                Map.of("palette", palette, "data", pack(indices, 5)), "BlockLight", new byte[2048]);
        ChunkHits hits = scan(Map.of("DataVersion", 4000, "sections", List.of(section)), -1, 2);

        assertArrayEquals(new int[]{-16 + 3, -32 + 4, 32 + 7, -16 + 15, -32 + 15, 32 + 15}, hits.layer(0));
        assertEquals(0, hits.count(1));
    }

    @Test
    void paletteShapesOf26_3() throws IOException {
        // bare name, {id, properties}, {"": name} (mixed list)
        List<Object> palette = List.of(Map.of("", "minecraft:stone"),
                Map.of("id", "minecraft:chest", "properties", Map.of("facing", "east")),
                Map.of("", "minecraft:diamond_ore"));
        int[] indices = new int[4096];
        indices[index(0, 0, 0)] = 1;
        indices[index(1, 0, 0)] = 2;
        Map<String, Object> mixed = Map.of("Y", (byte) 0, "block_states",
                Map.of("palette", palette, "data", pack(indices, 4)));
        Map<String, Object> bare = Map.of("Y", (byte) 1, "block_states",
                Map.of("palette", List.of("minecraft:diamond_ore")));
        ChunkHits hits = scan(Map.of("DataVersion", 5023, "sections", List.of(mixed, bare)), 0, 0);

        assertArrayEquals(new int[]{0, 0, 0}, hits.layer(0));
        assertEquals(1 + 4096, hits.count(1));
    }

    @Test
    void singleEntryPaletteFillsSection() throws IOException {
        Map<String, Object> section = Map.of("Y", (byte) 0,
                "block_states", Map.of("palette", List.of(block("minecraft:diamond_ore"))));
        ChunkHits hits = scan(Map.of("DataVersion", 4000, "sections", List.of(section)), 0, 0);
        assertEquals(4096, hits.count(1));
    }

    @Test
    void sectionWithoutMatchesIsSkipped() throws IOException {
        Map<String, Object> section = Map.of("Y", (byte) 0, "block_states",
                Map.of("palette", List.of(block("minecraft:air"), block("minecraft:stone")),
                        "data", pack(new int[4096], 4)));
        assertTrue(scan(Map.of("DataVersion", 4000, "sections", List.of(section)), 0, 0).isEmpty());
    }

    @Test
    void legacySpanningLayout() throws IOException {
        // 1.15: 5 bits per entry, spanning longs
        List<Object> palette = new java.util.ArrayList<>();
        for (int i = 0; i < 16; i++) palette.add(block("minecraft:filler_" + i));
        palette.add(block("minecraft:chest"));
        int[] indices = new int[4096];
        indices[index(12, 0, 0)] = 16; // entry 12: bits 60..64, spans the first two longs
        indices[index(1, 9, 2)] = 16;
        Map<String, Object> section = Map.of("Y", (byte) 1, "Palette", palette,
                "BlockStates", packSpanning(indices, 5));
        Map<String, Object> level = Map.of("Sections", List.of(section));
        ChunkHits hits = scan(Map.of("DataVersion", 2230, "Level", level), 0, 0);

        assertArrayEquals(new int[]{12, 16, 0, 1, 16 + 9, 2}, hits.layer(0));
    }
}
