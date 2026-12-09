package bluemaphighlight.region;

import java.io.DataInput;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;

import bluemaphighlight.match.BlockMatcher;
import bluemaphighlight.model.ChunkHits;

/**
 * Finds highlighted blocks in saved chunk NBT. A section is only unpacked when its palette holds a matching block, so
 * rare blocks cost little more than parsing. Handles 1.18+ ({@code sections/block_states}) and 1.13–1.17
 * ({@code Level/Sections/Palette/BlockStates}); older numeric-id chunks yield nothing.
 */
public final class ChunkNbtScanner {

    private static final Set<String> KEEP = Set.of("DataVersion", "Level", "sections", "Sections", "Y",
            "block_states", "palette", "data", "Palette", "BlockStates", "Name", "id", "");
    /** 20w17a (1.16): packed entries stopped spanning two longs. */
    private static final int NO_SPANNING_VERSION = 2527;

    private final BlockMatcher matcher;
    private final int layers;

    public ChunkNbtScanner(BlockMatcher matcher, int layers) {
        this.matcher = matcher;
        this.layers = layers;
    }

    public ChunkHits scan(DataInput nbt, int chunkX, int chunkZ) throws IOException {
        Map<String, Object> root = Nbt.readRoot(nbt, KEEP);
        int dataVersion = root.get("DataVersion") instanceof Integer v ? v : 0;
        ChunkHits.Builder hits = new ChunkHits.Builder(layers);
        if (root.get("sections") instanceof List<?> sections) {
            for (Object s : sections) {
                if (!(s instanceof Map<?, ?> section) || !(section.get("block_states") instanceof Map<?, ?> states)) {
                    continue;
                }
                scanSection(hits, chunkX, chunkZ, section.get("Y"), states.get("palette"), states.get("data"), false);
            }
        } else if (root.get("Level") instanceof Map<?, ?> level && level.get("Sections") instanceof List<?> sections) {
            boolean spanning = dataVersion < NO_SPANNING_VERSION;
            for (Object s : sections) {
                if (s instanceof Map<?, ?> section) {
                    scanSection(hits, chunkX, chunkZ, section.get("Y"), section.get("Palette"),
                            section.get("BlockStates"), spanning);
                }
            }
        }
        return hits.build();
    }

    private void scanSection(ChunkHits.Builder hits, int chunkX, int chunkZ, Object yTag, Object paletteTag,
                             Object dataTag, boolean spanning) {
        if (!(yTag instanceof Number sectionY) || !(paletteTag instanceof List<?> palette) || palette.isEmpty()) return;
        long[] masks = new long[palette.size()];
        boolean any = false;
        for (int i = 0; i < masks.length; i++) {
            String name = blockName(palette.get(i));
            if (name != null) {
                masks[i] = matcher.mask(name);
                any |= masks[i] != 0;
            }
        }
        if (!any) return;
        int baseX = chunkX << 4, baseY = sectionY.intValue() << 4, baseZ = chunkZ << 4;
        long[] data = dataTag instanceof long[] d ? d : null;
        if (palette.size() == 1 || data == null || data.length == 0) {
            if (masks[0] != 0) fillSection(hits, masks[0], baseX, baseY, baseZ);
            return;
        }
        int bits = Math.max(4, 32 - Integer.numberOfLeadingZeros(palette.size() - 1));
        if (spanning) {
            unpackSpanning(hits, masks, data, bits, baseX, baseY, baseZ);
            return;
        }
        long valueMask = (1L << bits) - 1;
        int perLong = 64 / bits;
        for (int w = 0, i = 0; w < data.length && i < 4096; w++) {
            long word = data[w];
            for (int k = 0; k < perLong && i < 4096; k++, i++, word >>>= bits) {
                int paletteIndex = (int) (word & valueMask);
                if (paletteIndex < masks.length && masks[paletteIndex] != 0) {
                    hits.add(masks[paletteIndex], baseX + (i & 15), baseY + (i >> 8), baseZ + ((i >> 4) & 15));
                }
            }
        }
    }

    /** Before 1.16 entries were packed back to back, one may span two longs. */
    private static void unpackSpanning(ChunkHits.Builder hits, long[] masks, long[] data, int bits, int baseX,
                                       int baseY, int baseZ) {
        long valueMask = (1L << bits) - 1;
        for (int i = 0; i < 4096; i++) {
            long bit = (long) i * bits;
            int word = (int) (bit >>> 6), offset = (int) (bit & 63);
            if (word >= data.length) break;
            long value = data[word] >>> offset;
            if (offset + bits > 64 && word + 1 < data.length) value |= data[word + 1] << (64 - offset);
            int paletteIndex = (int) (value & valueMask);
            if (paletteIndex < masks.length && masks[paletteIndex] != 0) {
                hits.add(masks[paletteIndex], baseX + (i & 15), baseY + (i >> 8), baseZ + ((i >> 4) & 15));
            }
        }
    }

    /**
     * A palette entry is {@code {Name, Properties}} (≤ 26.2), {@code {id, properties}} (26.3+), a bare name, or
     * {@code {"": name}} (a bare name inside a list that also holds compounds).
     */
    static String blockName(Object entry) {
        if (entry instanceof String name) return name;
        if (!(entry instanceof Map<?, ?> map)) return null;
        for (String key : new String[]{"Name", "id", ""}) {
            if (map.get(key) instanceof String name) return name;
        }
        return null;
    }

    private static void fillSection(ChunkHits.Builder hits, long mask, int baseX, int baseY, int baseZ) {
        for (int i = 0; i < 4096; i++) hits.add(mask, baseX + (i & 15), baseY + (i >> 8), baseZ + ((i >> 4) & 15));
    }
}
