package bluemaphighlight.region;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import bluemaphighlight.config.Layer;
import bluemaphighlight.match.BlockMatcher;
import bluemaphighlight.model.ChunkHits;

/** {@code ./gradlew bench -Pbench.dir=<region folder>}: backfill throughput over real region files. */
@Tag("bench")
class RegionScanBench {

    private static final List<Layer> LAYERS = List.of(
            new Layer(0, "chests", "Chests", List.of("minecraft:chest", "minecraft:trapped_chest", "minecraft:barrel"),
                    "#ffb020", true, Integer.MAX_VALUE),
            new Layer(1, "spawners", "Spawners", List.of("minecraft:spawner"), "#ff4040", true, Integer.MAX_VALUE),
            new Layer(2, "diamonds", "Diamonds",
                    List.of("minecraft:diamond_ore", "minecraft:deepslate_diamond_ore"), "#40e0ff", true,
                    Integer.MAX_VALUE));

    @Test
    void scan() throws Exception {
        Path dir = Path.of(System.getProperty("bench.dir"));
        List<RegionScanner.RegionPath> files = RegionScanner.list(dir);
        RegionScanner scanner = new RegionScanner(new ChunkNbtScanner(new BlockMatcher(LAYERS), LAYERS.size()));
        int passes = Integer.getInteger("bench.passes", 4);
        long bytes = 0;
        for (RegionScanner.RegionPath f : files) bytes += java.nio.file.Files.size(f.path());
        for (int pass = 0; pass < passes; pass++) {
            long t0 = System.nanoTime();
            int chunks = 0, errors = 0;
            long[] hits = new long[LAYERS.size()];
            for (RegionScanner.RegionPath file : files) {
                RegionScanner.RegionResult result = scanner.scan(file, RegionScanner.ALL, () -> false);
                errors += result.errors();
                for (ChunkHits h : result.hits()) {
                    if (h == null || h == ChunkHits.EMPTY) continue;
                    chunks++;
                    for (int l = 0; l < hits.length; l++) hits[l] += h.count(l);
                }
            }
            double s = (System.nanoTime() - t0) / 1e9;
            System.out.printf("pass %d: %d regions (%.0f MB) in %.2f s = %.1f regions/s, %.0f MB/s; %d chunks with"
                    + " hits, chests=%d spawners=%d diamonds=%d, errors %d%n", pass, files.size(), bytes / 1e6, s,
                    files.size() / s, bytes / 1e6 / s, chunks, hits[0], hits[1], hits[2], errors);
        }
    }
}
