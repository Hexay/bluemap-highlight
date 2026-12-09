package bluemaphighlight.store;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import bluemaphighlight.config.HighlightConfig;
import bluemaphighlight.config.Layer;
import bluemaphighlight.model.ChunkHits;
import bluemaphighlight.model.WorldIndex;

/**
 * The files the web client reads, under {@code <webroot>/assets/bluemap-highlight/}:
 * {@code config.json} (layers, outline distance, map id → world dir), {@code highlight.js}, {@code dot-<layer>.svg},
 * and per world {@code worlds/<dir>/index.json} (region → version) plus {@code r.<x>.<z>.json} (layer → flat xyz).
 */
public final class WebStore {

    public static final String SCRIPT_URL = "assets/bluemap-highlight/highlight.js";
    private static final Gson GSON = new Gson();

    private final Path base;

    public WebStore(Path webRoot) {
        this.base = webRoot.resolve("assets").resolve("bluemap-highlight");
    }

    public static String worldDir(String worldName) {
        return worldName.replaceAll("[^A-Za-z0-9_-]", "_");
    }

    public static String dotUrl(Layer layer) {
        return "assets/bluemap-highlight/dot-" + layer.id() + ".svg";
    }

    public void installClient(InputStream script, HighlightConfig config, Map<String, String> mapWorldDirs)
            throws IOException {
        Files.createDirectories(base);
        writeAtomic(base.resolve("highlight.js"), script.readAllBytes());
        for (Layer layer : config.layers()) {
            String svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"16\" height=\"16\"><circle cx=\"8\" cy=\"8\""
                    + " r=\"6\" fill=\"" + layer.color() + "\" stroke=\"#000\" stroke-opacity=\".5\" stroke-width=\"1.5\"/></svg>";
            writeAtomic(base.resolve("dot-" + layer.id() + ".svg"), svg.getBytes(StandardCharsets.UTF_8));
        }
        JsonObject json = new JsonObject();
        json.addProperty("outlineDistance", config.outlineDistance());
        json.addProperty("drawDistance", config.drawDistance());
        JsonArray layers = new JsonArray();
        for (Layer layer : config.layers()) {
            JsonObject l = new JsonObject();
            l.addProperty("id", layer.id());
            l.addProperty("name", layer.name());
            l.addProperty("color", layer.color());
            l.addProperty("markerSet", layer.markerSetId());
            layers.add(l);
        }
        json.add("layers", layers);
        json.add("maps", GSON.toJsonTree(mapWorldDirs));
        writeAtomic(base.resolve("config.json"), GSON.toJson(json).getBytes(StandardCharsets.UTF_8));
    }

    /** Writes a region's file, or deletes it when the region is empty. */
    public void writeRegion(String worldDir, long regionKey, Map<Integer, ChunkHits> region, List<Layer> layers)
            throws IOException {
        Path file = regionFile(worldDir, regionKey);
        if (region.isEmpty()) {
            Files.deleteIfExists(file);
            return;
        }
        StringBuilder sb = new StringBuilder(1024).append('{');
        boolean firstLayer = true;
        for (Layer layer : layers) {
            boolean first = true;
            for (ChunkHits chunk : region.values()) {
                for (int v : chunk.layer(layer.index())) {
                    if (first) {
                        sb.append(firstLayer ? "" : ",").append('"').append(layer.id()).append("\":[");
                        first = firstLayer = false;
                    } else {
                        sb.append(',');
                    }
                    sb.append(v);
                }
            }
            if (!first) sb.append(']');
        }
        sb.append('}');
        Files.createDirectories(file.getParent());
        writeAtomic(file, sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** @param versions region key → version the client appends to region URLs to bypass caches */
    public void writeIndex(String worldDir, Map<Long, Long> versions) throws IOException {
        JsonObject regions = new JsonObject();
        versions.forEach((key, v) -> regions.addProperty(WorldIndex.keyX(key) + "," + WorldIndex.keyZ(key), v));
        JsonObject json = new JsonObject();
        json.add("regions", regions);
        Path file = base.resolve("worlds").resolve(worldDir).resolve("index.json");
        Files.createDirectories(file.getParent());
        writeAtomic(file, GSON.toJson(json).getBytes(StandardCharsets.UTF_8));
    }

    /** Region key → version, from a previous run's index; empty when there is none. */
    public Map<Long, Long> readIndex(String worldDir) throws IOException {
        Path file = base.resolve("worlds").resolve(worldDir).resolve("index.json");
        Map<Long, Long> out = new HashMap<>();
        if (!Files.isRegularFile(file)) return out;
        try (Reader reader = Files.newBufferedReader(file)) {
            JsonObject regions = JsonParser.parseReader(reader).getAsJsonObject().getAsJsonObject("regions");
            for (Map.Entry<String, JsonElement> e : regions.entrySet()) {
                String[] xz = e.getKey().split(",");
                out.put(WorldIndex.key(Integer.parseInt(xz[0]), Integer.parseInt(xz[1])), e.getValue().getAsLong());
            }
        }
        return out;
    }

    /** Layer id → flat xyz of a region written by a previous run. */
    public Map<String, int[]> readRegion(String worldDir, long regionKey) throws IOException {
        Map<String, int[]> out = new HashMap<>();
        Path file = regionFile(worldDir, regionKey);
        if (!Files.isRegularFile(file)) return out;
        try (Reader reader = Files.newBufferedReader(file)) {
            for (Map.Entry<String, JsonElement> e : JsonParser.parseReader(reader).getAsJsonObject().entrySet()) {
                JsonArray a = e.getValue().getAsJsonArray();
                int[] xyz = new int[a.size()];
                for (int i = 0; i < xyz.length; i++) xyz[i] = a.get(i).getAsInt();
                out.put(e.getKey(), xyz);
            }
        }
        return out;
    }

    public void deleteWorld(String worldDir) throws IOException {
        Path dir = base.resolve("worlds").resolve(worldDir);
        if (!Files.isDirectory(dir)) return;
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path p : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }

    private Path regionFile(String worldDir, long regionKey) {
        return base.resolve("worlds").resolve(worldDir)
                .resolve("r." + WorldIndex.keyX(regionKey) + "." + WorldIndex.keyZ(regionKey) + ".json");
    }

    private static void writeAtomic(Path file, byte[] data) throws IOException {
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.write(tmp, data);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
