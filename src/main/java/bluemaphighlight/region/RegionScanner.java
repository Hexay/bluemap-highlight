package bluemaphighlight.region;

import java.io.DataInput;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import bluemaphighlight.model.ChunkHits;

/** Scans the chunks of {@code r.X.Z.mca} files on disk, without loading chunks into the server. */
public final class RegionScanner {

    private static final Pattern REGION = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca");
    /** {@code sinceMillis} of {@link #scan} that reads every chunk. */
    public static final long ALL = -1;

    /** A region file on disk. */
    public record RegionPath(Path path, int x, int z, long mtime) {
        public String fileName() {
            return path.getFileName().toString();
        }
    }

    /**
     * Chunk slots of one region: {@link ChunkHits#EMPTY} where the chunk is absent, {@code null} where it was skipped
     * as unchanged or could not be read (keep what was known).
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

    /**
     * @param sinceMillis only chunks the server saved at or after this time (header timestamps, whole seconds, with
     *                    a second of slack) are read; the rest come back {@code null}. {@link #ALL} reads every chunk.
     *                    If no chunk qualifies although the file changed, its timestamps are not trusted: all are read.
     * @param cancelled   polled between chunks; a cancelled scan returns {@code null}
     */
    public RegionResult scan(RegionPath region, long sinceMillis, BooleanSupplier cancelled) throws IOException {
        ChunkHits[] hits = new ChunkHits[1024];
        int errors = 0;
        try (RegionFile file = new RegionFile(region.path(), region.x(), region.z())) {
            int[] timestamps = file.timestamps();
            long since = sinceMillis == ALL ? Long.MIN_VALUE : sinceMillis / 1000 - 1;
            long cutoff = since;
            if (Arrays.stream(timestamps).noneMatch(t -> t >= cutoff)) since = Long.MIN_VALUE;
            for (int i = 0; i < 1024; i++) {
                if (timestamps[i] < since) continue;
                if (cancelled.getAsBoolean()) return null;
                int chunkX = region.x() * 32 + (i & 31), chunkZ = region.z() * 32 + (i >> 5);
                // the server may be rewriting this chunk right now: skip it, its next save brings it back
                try {
                    DataInput nbt = file.openChunk(i);
                    hits[i] = nbt == null ? ChunkHits.EMPTY : chunks.scan(nbt, chunkX, chunkZ);
                } catch (IOException | RuntimeException e) {
                    errors++;
                }
            }
            return new RegionResult(region, hits, errors);
        }
    }
}
