package bluemaphighlight.config;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

public record HighlightConfig(int outlineDistance, int drawDistance, int rescanDelaySeconds, Set<String> excludedWorlds,
                              List<Layer> layers) {

    /** Layer masks are {@code long}s. */
    public static final int MAX_LAYERS = 64;
    private static final Pattern LAYER_ID = Pattern.compile("[a-z0-9_-]+");
    private static final Pattern COLOR = Pattern.compile("#[0-9a-fA-F]{6}");

    public static HighlightConfig load(FileConfiguration config) {
        List<Layer> layers = new ArrayList<>();
        ConfigurationSection section = config.getConfigurationSection("layers");
        if (section != null) {
            for (String id : section.getKeys(false)) {
                ConfigurationSection layer = section.getConfigurationSection(id);
                if (layer == null || !layer.getBoolean("enabled", true)) continue;
                layers.add(parseLayer(layers.size(), id, layer));
            }
        }
        if (layers.size() > MAX_LAYERS) throw new IllegalArgumentException("at most " + MAX_LAYERS + " enabled layers");
        return new HighlightConfig(
                Math.max(16, config.getInt("outline-distance", 400)),
                Math.max(32, config.getInt("draw-distance", 256)),
                Math.max(0, config.getInt("rescan-delay", 2)),
                Set.copyOf(config.getStringList("excluded-worlds")),
                List.copyOf(layers));
    }

    private static Layer parseLayer(int index, String id, ConfigurationSection layer) {
        if (!LAYER_ID.matcher(id).matches()) {
            throw new IllegalArgumentException("layer id '" + id + "' may only use a-z, 0-9, _ and -");
        }
        String color = layer.getString("color", "#ffb020");
        if (!COLOR.matcher(color).matches()) {
            throw new IllegalArgumentException("layer '" + id + "': color must look like #ffb020");
        }
        List<String> blocks = layer.getStringList("blocks").stream().map(HighlightConfig::namespaced).toList();
        if (blocks.isEmpty()) throw new IllegalArgumentException("layer '" + id + "' has no blocks");
        return new Layer(index, id, layer.getString("name", id), blocks, color.toLowerCase(Locale.ROOT),
                layer.getBoolean("default-visible", false), Math.max(1, layer.getInt("max-blocks", 200_000)));
    }

    static String namespaced(String block) {
        String id = block.trim().toLowerCase(Locale.ROOT);
        return id.contains(":") ? id : "minecraft:" + id;
    }

    /** Changes whenever stored scan results stop matching this config, forcing a full rescan. */
    public String scanFingerprint() {
        StringBuilder sb = new StringBuilder();
        for (Layer layer : layers) {
            sb.append(layer.id()).append('=').append(layer.blocks()).append('/').append(layer.maxBlocks()).append(';');
        }
        return Integer.toHexString(sb.toString().hashCode());
    }
}
