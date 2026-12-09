package bluemaphighlight;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.World;

import de.bluecolored.bluemap.api.BlueMapAPI;
import de.bluecolored.bluemap.api.BlueMapMap;
import de.bluecolored.bluemap.api.BlueMapWorld;

import bluemaphighlight.config.HighlightConfig;
import bluemaphighlight.live.LiveStats;
import bluemaphighlight.live.SnapshotScanner;
import bluemaphighlight.match.BlockMatcher;
import bluemaphighlight.model.RegionSummary;
import bluemaphighlight.region.ChunkNbtScanner;
import bluemaphighlight.region.RegionDirs;
import bluemaphighlight.region.RegionScanner;
import bluemaphighlight.region.RegionScanner.RegionPath;
import bluemaphighlight.store.WebStore;
import bluemaphighlight.web.RegionDots;

/**
 * Threads: the server thread takes chunk snapshots; one worker thread owns every {@link WorldState} and does all
 * file output; one scan thread reads region files and hands results to the worker.
 */
final class HighlightService {

    private static final long FLUSH_SECONDS = 3;
    private static final long SAVED_SCAN_SECONDS = 20;

    private final HighlightConfig config;
    private final Logger log;
    private final Path stateFolder;
    final SnapshotScanner snapshots;
    private final RegionScanner regions;
    private final RegionDots dots;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
            r -> new Thread(r, "BlueMapHighlight-worker"));
    private final ExecutorService scanner = Executors.newSingleThreadExecutor(
            r -> new Thread(r, "BlueMapHighlight-scan"));
    private final Map<UUID, WorldState> worlds = new ConcurrentHashMap<>();
    private final AtomicInteger pendingRegions = new AtomicInteger();
    private final Consumer<String> warn;
    final LiveStats stats = new LiveStats();
    private volatile boolean closed;
    private WebStore store;

    HighlightService(HighlightConfig config, Logger log, Path stateFolder) {
        this.config = config;
        this.log = log;
        this.warn = log::warning;
        this.stateFolder = stateFolder;
        BlockMatcher matcher = new BlockMatcher(config.layers());
        this.snapshots = new SnapshotScanner(matcher, config.layers().size());
        this.regions = new RegionScanner(new ChunkNbtScanner(matcher, config.layers().size()));
        this.dots = new RegionDots(config.layers(), config.outlineDistance());
        worker.scheduleWithFixedDelay(this::flush, FLUSH_SECONDS, FLUSH_SECONDS, TimeUnit.SECONDS);
        worker.scheduleWithFixedDelay(this::scanSaved, SAVED_SCAN_SECONDS, SAVED_SCAN_SECONDS, TimeUnit.SECONDS);
    }

    /** Server thread. Installs the web client, creates the marker sets and (first time) loads and scans worlds. */
    void attach(BlueMapAPI api, InputStream script) {
        Map<UUID, List<BlueMapMap>> mapsByWorld = new HashMap<>();
        Map<String, String> mapDirs = new HashMap<>();
        List<WorldState> fresh = new ArrayList<>();
        for (World world : Bukkit.getWorlds()) {
            if (config.excludedWorlds().contains(world.getName())) continue;
            List<BlueMapMap> maps = api.getWorld(world).map(BlueMapWorld::getMaps).map(List::copyOf).orElse(List.of());
            mapsByWorld.put(world.getUID(), maps);
            maps.forEach(m -> mapDirs.put(m.getId(), WebStore.worldDir(world.getName())));
            if (!worlds.containsKey(world.getUID())) {
                WorldState ws = new WorldState(world.getUID(), world.getName(), RegionDirs.find(world),
                        world.getMinHeight(), world.getMaxHeight(), config.layers(), stateFolder);
                // registered now so chunk events count; the worker runs start() before any of their scans
                worlds.put(ws.uid, ws);
                fresh.add(ws);
            }
        }
        Path webRoot = api.getWebApp().getWebRoot();
        worker.execute(() -> {
            try (script) {
                store = new WebStore(webRoot);
                store.installClient(script, config, mapDirs);
            } catch (IOException e) {
                log.log(Level.SEVERE, "Could not install the web client into " + webRoot, e);
                return;
            }
            for (WorldState ws : fresh) start(ws);
            for (WorldState ws : worlds.values()) {
                ws.maps = mapsByWorld.getOrDefault(ws.uid, List.of());
                dots.createSets(ws.maps);
                for (long key : ws.index.regionKeys()) dots.update(ws.maps, key, summary(ws, key));
            }
        });
        api.getWebApp().registerScript(WebStore.SCRIPT_URL);
    }

    /** BlueMap is going away (reload/shutdown): stop writing until the next {@link #attach}. */
    void detach() {
        worker.execute(() -> {
            flush();
            store = null;
            worlds.values().forEach(ws -> ws.maps = List.of());
        });
    }

    private void start(WorldState ws) {
        try {
            List<RegionPath> changed = ws.restore(store, config.scanFingerprint(), config.layers(), warn);
            if (config.layers().isEmpty()) return;
            changed.forEach(file -> queueScan(ws, file, RegionScanner.ALL));
            if (!changed.isEmpty()) log.info("Scanning " + changed.size() + " region files of '" + ws.name + "'");
        } catch (IOException | RuntimeException e) {
            log.log(Level.SEVERE, "Could not load highlights of world '" + ws.name + "'", e);
        }
    }

    /** Worker thread. Reads the chunks of {@code file} saved since {@code sinceMillis} on the scan thread. */
    private void queueScan(WorldState ws, RegionPath file, long sinceMillis) {
        if (!ws.queued.add(file.fileName())) return;
        pendingRegions.incrementAndGet();
        scanner.execute(() -> {
            RegionScanner.RegionResult result = null;
            try {
                result = regions.scan(file, sinceMillis, () -> closed);
            } catch (IOException e) {
                log.warning("Could not read " + file.path() + ": " + e.getMessage());
            } finally {
                pendingRegions.decrementAndGet();
            }
            RegionScanner.RegionResult done = result;
            worker.execute(() -> {
                ws.queued.remove(file.fileName());
                if (done != null) ws.apply(done, warn);
            });
        });
    }

    /** Worker thread: picks up chunks the server saved since their last scan, whatever changed them. */
    private void scanSaved() {
        if (config.layers().isEmpty()) return;
        for (WorldState ws : worlds.values()) {
            try {
                for (RegionPath file : ws.changedFiles()) queueScan(ws, file, ws.scannedAt(file));
            } catch (IOException | RuntimeException e) {
                log.warning("Could not list region files of '" + ws.name + "': " + e.getMessage());
            }
        }
    }

    /** Server thread: the chunk's next save is newer than any live scan of it, so let that through. */
    void chunkUnloaded(Chunk chunk) {
        WorldState ws = worlds.get(chunk.getWorld().getUID());
        if (ws == null || closed) return;
        int x = chunk.getX(), z = chunk.getZ();
        worker.execute(() -> ws.index.forgetLive(x, z));
    }

    /** Server thread: snapshot a chunk now and rescan it on the worker. */
    void scanChunk(Chunk chunk) {
        WorldState ws = worlds.get(chunk.getWorld().getUID());
        if (ws == null || closed) return;
        long t0 = System.nanoTime();
        ChunkSnapshot snapshot = chunk.getChunkSnapshot(false, false, false);
        stats.snapshot(System.nanoTime() - t0);
        worker.execute(() -> ws.index.putLive(snapshot.getX(), snapshot.getZ(),
                snapshots.scan(snapshot, ws.minY, ws.maxY), warn));
    }

    /** Rescans every region file of every world, e.g. after editing worlds offline. */
    void rescanAll() {
        worker.execute(() -> worlds.values().forEach(ws -> {
            try {
                for (RegionPath file : RegionScanner.list(ws.regionDir)) queueScan(ws, file, RegionScanner.ALL);
            } catch (IOException e) {
                log.warning("Could not list region files of '" + ws.name + "': " + e.getMessage());
            }
        }));
    }

    List<String> status() {
        List<String> lines = new ArrayList<>();
        lines.add("Region files waiting to be scanned: " + pendingRegions.get());
        lines.add(stats.summary());
        for (WorldState ws : worlds.values()) {
            StringBuilder sb = new StringBuilder(ws.name).append(':');
            config.layers().forEach(l -> sb.append(' ').append(l.id()).append('=').append(ws.index.total(l.index())));
            lines.add(sb.toString());
        }
        return lines;
    }

    private RegionSummary summary(WorldState ws, long regionKey) {
        return RegionSummary.of(ws.index.region(regionKey), config.layers().size());
    }

    private void flush() {
        if (store == null) return;
        for (WorldState ws : worlds.values()) {
            try {
                Set<Long> dirty = ws.index.drainDirtyRegions();
                for (long key : dirty) {
                    store.writeRegion(ws.dir, key, ws.index.region(key), config.layers());
                    if (ws.index.region(key).isEmpty()) ws.versions.remove(key);
                    else ws.versions.put(key, System.currentTimeMillis());
                    dots.update(ws.maps, key, summary(ws, key));
                }
                if (!dirty.isEmpty()) store.writeIndex(ws.dir, ws.versions);
                if (ws.scanStateDirty) {
                    ws.scanState.write(ws.scanStateFile);
                    ws.scanStateDirty = false;
                }
            } catch (IOException | RuntimeException e) {
                log.log(Level.WARNING, "Could not write highlights of world '" + ws.name + "'", e);
            }
        }
    }

    void shutdown() {
        closed = true;
        scanner.shutdownNow();
        worker.execute(this::flush);
        worker.shutdown();
        try {
            if (!worker.awaitTermination(10, TimeUnit.SECONDS)) log.warning("Gave up waiting for the last write");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
