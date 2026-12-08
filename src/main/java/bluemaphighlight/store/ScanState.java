package bluemaphighlight.store;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Which region files a world's stored results came from: the config fingerprint they were scanned with and each
 * region file's mtime. Kept in the plugin folder, not the webroot.
 */
public final class ScanState {

    public final String fingerprint;
    /** Region file name → mtime (ms) at scan time. */
    public final Map<String, Long> mtimes;

    public ScanState(String fingerprint, Map<String, Long> mtimes) {
        this.fingerprint = fingerprint;
        this.mtimes = mtimes;
    }

    public static ScanState read(Path file) throws IOException {
        if (!Files.isRegularFile(file)) return new ScanState("", new HashMap<>());
        try (Reader reader = Files.newBufferedReader(file)) {
            JsonObject json = JsonParser.parseReader(reader).getAsJsonObject();
            Map<String, Long> mtimes = new HashMap<>();
            for (Map.Entry<String, JsonElement> e : json.getAsJsonObject("mtimes").entrySet()) {
                mtimes.put(e.getKey(), e.getValue().getAsLong());
            }
            return new ScanState(json.get("fingerprint").getAsString(), mtimes);
        }
    }

    public void write(Path file) throws IOException {
        JsonObject json = new JsonObject();
        json.addProperty("fingerprint", fingerprint);
        JsonObject m = new JsonObject();
        mtimes.forEach(m::addProperty);
        json.add("mtimes", m);
        Files.createDirectories(file.getParent());
        Files.writeString(file, json.toString(), StandardCharsets.UTF_8);
    }
}
