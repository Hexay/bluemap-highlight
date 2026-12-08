package bluemaphighlight.model;

import java.util.Map;

/** Per-layer block count and centroid of one region, for its far-zoom dot. */
public record RegionSummary(int[] counts, double[][] centroids) {

    public static RegionSummary of(Map<Integer, ChunkHits> region, int layers) {
        int[] counts = new int[layers];
        double[][] sums = new double[layers][3];
        for (ChunkHits chunk : region.values()) {
            for (int l = 0; l < layers; l++) {
                int[] xyz = chunk.layer(l);
                for (int i = 0; i < xyz.length; i += 3) {
                    sums[l][0] += xyz[i] + 0.5;
                    sums[l][1] += xyz[i + 1] + 0.5;
                    sums[l][2] += xyz[i + 2] + 0.5;
                }
                counts[l] += xyz.length / 3;
            }
        }
        for (int l = 0; l < layers; l++) {
            if (counts[l] > 0) for (int a = 0; a < 3; a++) sums[l][a] /= counts[l];
        }
        return new RegionSummary(counts, sums);
    }
}
