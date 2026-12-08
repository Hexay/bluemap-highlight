package bluemaphighlight.region;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import bluemaphighlight.model.ChunkHits;

/** Scans every chunk of {@code r.X.Z.mca} files on disk, without loading chunks into the server. */
public final class RegionScanner {

    private static final Pattern REGION = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca");

    /** A region file on disk. */
    public record RegionPath(Path path, int x, int z, long mtime) {
        public String fileName() {
            return path.getFileName().toString();
        }
    }

    /**
     * All 1024 chunk slots of one region: {@link ChunkHits#EMPTY} where the chunk is absent, {@code null} where it
     * could not be read (keep what was known).
     */
    public record RegionResult(RegionPath region, ChunkHits[] hits, int errors) {
    }

    private final ChunkNbtScanner chunks;

    public RegionScanner(ChunkNbtScanner chunks) {
        this.chunks = chunks;
    }

    public static List<RegionPath> list(Path regionDir) throws IOException {
        List<RegionPath> out = new ArrayList<>();
        if (regionDir == null || !Files.isDirectory(regionDir)) return out;
        try (Stream<Path> files = Files.list(regionDir)) {
            for (Path p : files.toList()) {
                Matcher m = REGION.matcher(p.getFileName().toString());
                if (!m.matches() || Files.size(p) == 0) continue;
                out.add(new RegionPath(p, Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)),
                        Files.getLastModifiedTime(p).toMillis()));
            }
        }
        return out;
    }

    /** @param cancelled polled between chunks; a cancelled scan returns {@code null} */
    public RegionResult scan(RegionPath region, BooleanSupplier cancelled) throws IOException {
        ChunkHits[] hits = new ChunkHits[1024];
        int errors = 0;
        try (RegionFile file = new RegionFile(region.path(), region.x(), region.z())) {
            for (int i = 0; i < 1024; i++) {
                if (cancelled.getAsBoolean()) return null;
                int chunkX = region.x() * 32 + (i & 31), chunkZ = region.z() * 32 + (i >> 5);
                // the server may be rewriting this chunk right now: skip it, its live scan or next pass fixes it
                try (DataInputStream nbt = file.openChunk(i)) {
                    hits[i] = nbt == null ? ChunkHits.EMPTY : chunks.scan(nbt, chunkX, chunkZ);
                } catch (IOException | RuntimeException e) {
                    errors++;
                }
            }
        }
        return new RegionResult(region, hits, errors);
    }
}
