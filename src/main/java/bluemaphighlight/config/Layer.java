package bluemaphighlight.config;

import java.util.List;

/**
 * One highlight layer. {@code index} is its bit in {@link bluemaphighlight.match.BlockMatcher} masks and its slot in
 * {@link bluemaphighlight.model.ChunkHits}.
 *
 * @param blocks namespaced block ids ({@code minecraft:chest})
 * @param color  CSS hex color, {@code #rrggbb}
 */
public record Layer(int index, String id, String name, List<String> blocks, String color, boolean defaultVisible,
                    int maxBlocks) {

    public static final String MARKER_SET_PREFIX = "bluemap-highlight-";

    public String markerSetId() {
        return MARKER_SET_PREFIX + id;
    }
}
