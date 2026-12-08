package bluemaphighlight.match;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import bluemaphighlight.config.Layer;

/** Block id → bitmask of the layers that highlight it. */
public final class BlockMatcher {

    private final Map<String, Long> masks = new HashMap<>();

    public BlockMatcher(List<Layer> layers) {
        for (Layer layer : layers) {
            for (String block : layer.blocks()) masks.merge(block, 1L << layer.index(), (a, b) -> a | b);
        }
    }

    /** @param blockId namespaced, as stored in chunk palettes */
    public long mask(String blockId) {
        Long mask = masks.get(blockId);
        return mask == null ? 0 : mask;
    }

    public Map<String, Long> masks() {
        return Map.copyOf(masks);
    }
}
