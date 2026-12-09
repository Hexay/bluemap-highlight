package bluemaphighlight.region;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import bluemaphighlight.config.Layer;
import bluemaphighlight.match.BlockMatcher;
import bluemaphighlight.model.ChunkHits;

class RegionScannerTest {

    private static final List<Layer> LAYERS =
            List.of(new Layer(0, "chests", "Chests", List.of("minecraft:chest"), "#ffffff", false, 1000));

    private static byte[] chestChunk(int x, int y, int z) {
        int[] indices = new int[4096];
        indices[(y << 8) | (z << 4) | x] = 1;
        Map<String, Object> section = Map.of("Y", (byte) 0, "block_states", Map.of(
                "palette", List.of(Map.of("Name", "minecraft:air"), Map.of("Name", "minecraft:chest")),
                "data", ChunkNbtScannerTest.pack(indices, 4)));
        return NbtWriter.root(Map.of("DataVersion", 4000, "sections", List.of(section)));
    }

    private static byte[] compress(byte[] nbt, int type) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (var out = type == 1 ? new GZIPOutputStream(bytes) : new DeflaterOutputStream(bytes)) {
            out.write(nbt);
        }
        return bytes.toByteArray();
    }

    /** Region with chunk slot 0 (zlib), slot 33 (gzip) and slot 2 holding garbage. */
    private static void writeRegion(Path file) throws IOException {
        byte[][] payloads = {compress(chestChunk(1, 2, 3), 2), compress(chestChunk(4, 5, 6), 1), {1, 2, 3, 4}};
        int[] slots = {0, 33, 2};
        int[] types = {2, 1, 2};
        ByteBuffer region = ByteBuffer.allocate(4096 * (2 + payloads.length));
        for (int i = 0; i < payloads.length; i++) {
            int sector = 2 + i;
            region.putInt(slots[i] * 4, (sector << 8) | 1);
            region.putInt(4096 + slots[i] * 4, 1000 + i);
            region.position(sector * 4096);
            region.putInt(payloads[i].length + 1).put((byte) types[i]).put(payloads[i]);
        }
        Files.write(file, region.array());
    }

    @Test
    void scansCompressedChunksAndReportsBrokenOnes(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("r.-1.2.mca");
        writeRegion(file);
        List<RegionScanner.RegionPath> regions = RegionScanner.list(dir);
        assertEquals(1, regions.size());

        RegionScanner scanner = new RegionScanner(new ChunkNbtScanner(new BlockMatcher(LAYERS), 1));
        RegionScanner.RegionResult result = scanner.scan(regions.get(0), RegionScanner.ALL, () -> false);

        // region -1,2 → chunk (-32, 64) at slot 0; slot 33 = local (1, 1)
        assertArrayEquals(new int[]{-512 + 1, 2, 1024 + 3}, result.hits()[0].layer(0));
        assertArrayEquals(new int[]{-512 + 16 + 4, 5, 1024 + 16 + 6}, result.hits()[33].layer(0));
        assertNull(result.hits()[2]);
        assertEquals(1, result.errors());
        assertSame(ChunkHits.EMPTY, result.hits()[5]);
    }

    @Test
    void readsOnlyChunksSavedSince(@TempDir Path dir) throws IOException {
        // header timestamps: slot 0 → 1000 s, slot 33 → 1001 s, slot 2 → 1002 s
        writeRegion(dir.resolve("r.0.0.mca"));
        RegionScanner.RegionPath region = RegionScanner.list(dir).get(0);
        RegionScanner scanner = new RegionScanner(new ChunkNbtScanner(new BlockMatcher(LAYERS), 1));

        RegionScanner.RegionResult result = scanner.scan(region, 1002_500, () -> false);
        assertNull(result.hits()[0]);
        assertArrayEquals(new int[]{16 + 4, 5, 16 + 6}, result.hits()[33].layer(0));
        assertEquals(1, result.errors());
        assertNull(result.hits()[5]);

        // nothing saved since: the timestamps can't be right, so everything is read
        assertSame(ChunkHits.EMPTY, scanner.scan(region, 5_000_000, () -> false).hits()[5]);
    }
}
