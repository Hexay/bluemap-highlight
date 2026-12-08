package bluemaphighlight.model;

import java.util.Arrays;

/**
 * Highlighted blocks of one chunk: per layer index, world coordinates as {@code x,y,z} triples ({@code null} = none).
 */
public record ChunkHits(int[][] byLayer) {

    public static final ChunkHits EMPTY = new ChunkHits(new int[0][]);

    public boolean isEmpty() {
        for (int[] hits : byLayer) if (hits != null && hits.length > 0) return false;
        return true;
    }

    public int count(int layer) {
        return layer < byLayer.length && byLayer[layer] != null ? byLayer[layer].length / 3 : 0;
    }

    public int[] layer(int layer) {
        return layer < byLayer.length && byLayer[layer] != null ? byLayer[layer] : new int[0];
    }

    /** Collects hits in scan order, then freezes them into a {@link ChunkHits}. */
    public static final class Builder {
        private final int[][] buffers;
        private final int[] sizes;

        public Builder(int layers) {
            buffers = new int[layers][];
            sizes = new int[layers];
        }

        public void add(long mask, int x, int y, int z) {
            for (long m = mask; m != 0; m &= m - 1) {
                int layer = Long.numberOfTrailingZeros(m);
                if (layer >= buffers.length) continue;
                int[] b = buffers[layer];
                if (b == null) b = buffers[layer] = new int[48];
                else if (sizes[layer] + 3 > b.length) b = buffers[layer] = Arrays.copyOf(b, b.length * 2);
                b[sizes[layer]++] = x;
                b[sizes[layer]++] = y;
                b[sizes[layer]++] = z;
            }
        }

        public ChunkHits build() {
            int[][] out = new int[buffers.length][];
            boolean any = false;
            for (int i = 0; i < buffers.length; i++) {
                if (buffers[i] == null) continue;
                out[i] = Arrays.copyOf(buffers[i], sizes[i]);
                any = true;
            }
            return any ? new ChunkHits(out) : EMPTY;
        }
    }
}
