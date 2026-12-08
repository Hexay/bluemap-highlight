package bluemaphighlight;

import java.util.List;
import java.util.function.Consumer;

import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

import de.bluecolored.bluemap.api.BlueMapAPI;

import bluemaphighlight.config.HighlightConfig;
import bluemaphighlight.config.Layer;
import bluemaphighlight.live.ChangeListener;
import bluemaphighlight.live.DirtyChunks;
import bluemaphighlight.live.SnapshotScanner;

public final class HighlightPlugin extends JavaPlugin {

    private HighlightService service;
    private DirtyChunks dirty;
    private final Consumer<BlueMapAPI> onEnable = api -> getServer().getScheduler().runTask(this, () -> attach(api));
    private final Consumer<BlueMapAPI> onDisable = api -> {
        if (service != null) service.detach();
    };

    @Override
    public void onEnable() {
        saveDefaultConfig();
        HighlightConfig config;
        try {
            config = HighlightConfig.load(getConfig());
        } catch (IllegalArgumentException e) {
            getLogger().severe("Invalid config.yml: " + e.getMessage() + ". BlueMapHighlight stays disabled.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        warnUnknownBlocks(config.layers());
        service = new HighlightService(config, getLogger(), getDataFolder().toPath().resolve("state"));
        dirty = new DirtyChunks(config.rescanDelaySeconds(), service::scanChunk);
        getServer().getPluginManager().registerEvents(
                new ChangeListener(dirty, config.excludedWorlds(), service::scanChunk), this);
        getServer().getScheduler().runTaskTimer(this, dirty::tick, 1, 1);
        BlueMapAPI.onEnable(onEnable);
        BlueMapAPI.onDisable(onDisable);
    }

    private void attach(BlueMapAPI api) {
        if (service == null) return;
        service.attach(api, getResource("web/highlight.js"), this::markLoadedChunks);
    }

    private void markLoadedChunks(World world) {
        if (world == null) return;
        for (Chunk chunk : world.getLoadedChunks()) dirty.mark(world, chunk.getX(), chunk.getZ());
    }

    private void warnUnknownBlocks(List<Layer> layers) {
        for (Layer layer : layers) {
            for (String block : layer.blocks()) {
                if (!SnapshotScanner.isKnownBlock(block)) {
                    getLogger().warning("Layer '" + layer.id() + "': '" + block + "' is not a block on this server;"
                            + " it can still match saved chunks, but not loaded ones.");
                }
            }
        }
    }

    @Override
    public void onDisable() {
        BlueMapAPI.unregisterListener(onEnable);
        BlueMapAPI.unregisterListener(onDisable);
        if (service != null) service.shutdown();
        service = null;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (service == null) {
            sender.sendMessage("BlueMapHighlight is disabled (see the server log).");
            return true;
        }
        String sub = args.length == 0 ? "status" : args[0].toLowerCase();
        switch (sub) {
            case "scan" -> {
                service.rescanAll();
                sender.sendMessage("Rescanning all region files; see /" + label + " status.");
            }
            case "status" -> service.status().forEach(sender::sendMessage);
            default -> {
                return false;
            }
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return args.length == 1 ? List.of("scan", "status") : List.of();
    }
}
