package bluemaphighlight;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import de.bluecolored.bluemap.api.BlueMapMap;

import bluemaphighlight.config.Layer;
import bluemaphighlight.model.ChunkHits;
import bluemaphighlight.model.WorldIndex;
import bluemaphighlight.region.RegionScanner;
import bluemaphighlight.region.RegionScanner.RegionPath;
import bluemaphighlight.region.RegionScanner.RegionResult;
import bluemaphighlight.store.ScanState;
import bluemaphighlight.store.WebStore;

/** One world's index plus where it is stored. Worker thread only, except the immutable fields. */
final class WorldState {

    final UUID uid;
    final String name;
    final String dir;
    final Path regionDir;
    final int minY, maxY;
    final WorldIndex index;
    final Path scanStateFile;
    final Map<Long, Long> versions = new HashMap<>();
    /** Region files waiting for or in a scan. */
    final Set<String> queued = new HashSet<>();
    Collection<BlueMapMap> maps = List.of();
    ScanState scanState;
    boolean scanStateDirty;

    WorldState(UUID uid, String name, Path regionDir, int minY, int maxY, List<Layer> layers, Path stateFolder) {
        this.uid = uid;
        this.name = name;
        this.dir = WebStore.worldDir(name);
        this.regionDir = regionDir;
        this.minY = minY;
        this.maxY = maxY;
        this.index = new WorldIndex(name, layers);
        this.scanStateFile = stateFolder.resolve(dir + ".json");
    }

    /**
     * Loads the previous run's results when they were scanned with the same config, else wipes them.
     *
     * @return region files that changed since they were scanned (all of them after a wipe)
     */
    List<RegionPath> restore(WebStore store, String fingerprint, List<Layer> layers, Consumer<String> warn)
            throws IOException {
        scanState = ScanState.read(scanStateFile);
        if (!scanState.fingerprint.equals(fingerprint)) {
            store.deleteWorld(dir);
            scanState = new ScanState(fingerprint, new HashMap<>());
            scanStateDirty = true;
        } else {
            versions.putAll(store.readIndex(dir));
            for (long regionKey : versions.keySet()) restoreRegion(store, regionKey, layers, warn);
            // already on disk as loaded; only what changes from here on needs writing
            index.drainDirtyRegions();
        }
        List<RegionPath> files = RegionScanner.list(regionDir);
        Map<Long, RegionPath> byKey = new HashMap<>();
        for (RegionPath f : files) byKey.put(WorldIndex.key(f.x(), f.z()), f);
        for (long regionKey : List.copyOf(index.regionKeys())) {
            if (!byKey.containsKey(regionKey)) clearRegion(regionKey, warn);
        }
        Set<String> names = files.stream().map(RegionPath::fileName).collect(Collectors.toSet());
        if (scanState.mtimes.keySet().retainAll(names)) scanStateDirty = true;
        return files.stream().filter(f -> !Long.valueOf(f.mtime()).equals(scanState.mtimes.get(f.fileName()))).toList();
    }

    private void restoreRegion(WebStore store, long regionKey, List<Layer> layers, Consumer<String> warn)
            throws IOException {
        Map<String, int[]> stored = store.readRegion(dir, regionKey);
        Map<Long, ChunkHits.Builder> chunks = new HashMap<>();
        for (Layer layer : layers) {
            int[] xyz = stored.getOrDefault(layer.id(), new int[0]);
            for (int i = 0; i + 2 < xyz.length; i += 3) {
                chunks.computeIfAbsent(WorldIndex.key(xyz[i] >> 4, xyz[i + 2] >> 4),
                        k -> new ChunkHits.Builder(layers.size())).add(1L << layer.index(), xyz[i], xyz[i + 1], xyz[i + 2]);
            }
        }
        chunks.forEach((key, hits) -> index.putSaved(WorldIndex.keyX(key), WorldIndex.keyZ(key), hits.build(), warn));
    }

    private void clearRegion(long regionKey, Consumer<String> warn) {
        int baseX = WorldIndex.keyX(regionKey) * 32, baseZ = WorldIndex.keyZ(regionKey) * 32;
        for (int i = 0; i < 1024; i++) index.putSaved(baseX + (i & 31), baseZ + (i >> 5), ChunkHits.EMPTY, warn);
    }

    /** Region files written since their last scan; empty before {@link #restore}. */
    List<RegionPath> changedFiles() throws IOException {
        if (scanState == null) return List.of();
        return RegionScanner.list(regionDir).stream()
                .filter(f -> !Long.valueOf(f.mtime()).equals(scanState.mtimes.get(f.fileName()))).toList();
    }

    /** When {@code file} was last scanned completely (its mtime then), or {@link RegionScanner#ALL} if never. */
    long scannedAt(RegionPath file) {
        Long mtime = scanState.mtimes.get(file.fileName());
        return mtime == null ? RegionScanner.ALL : mtime;
    }

    void apply(RegionResult result, Consumer<String> warn) {
        RegionPath region = result.region();
        for (int i = 0; i < 1024; i++) {
            ChunkHits hits = result.hits()[i];
            if (hits != null) index.putSaved(region.x() * 32 + (i & 31), region.z() * 32 + (i >> 5), hits, warn);
        }
        // a region with unreadable chunks is read whole on the next pass
        if (result.errors() == 0) scanState.mtimes.put(region.fileName(), region.mtime());
        else scanState.mtimes.remove(region.fileName());
        scanStateDirty = true;
    }
}
