package bluemaphighlight;

import java.util.List;
import java.util.function.Consumer;

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.java.JavaPlugin;

import de.bluecolored.bluemap.api.BlueMapAPI;

import bluemaphighlight.config.HighlightConfig;
import bluemaphighlight.config.Layer;
import bluemaphighlight.live.ChangeListener;
import bluemaphighlight.live.DirtyChunks;
import bluemaphighlight.live.SnapshotScanner;

public final class HighlightPlugin extends JavaPlugin {

    private HighlightService service;
    private final Consumer<BlueMapAPI> onEnable = api -> getServer().getScheduler().runTask(this, () -> attach(api));
    private final Consumer<BlueMapAPI> onDisable = api -> {
        if (service != null) service.detach();
    };

    @Override
    public void onEnable() {
        saveDefaultConfig();
        String error = startService();
        // stays enabled so /bmhighlight reload can pick up the fix
        if (error != null) getLogger().severe(error + ". Highlighting is off until /bmhighlight reload.");
        BlueMapAPI.onEnable(onEnable);
        BlueMapAPI.onDisable(onDisable);
    }

    @Override
    public void onDisable() {
        BlueMapAPI.unregisterListener(onEnable);
        BlueMapAPI.unregisterListener(onDisable);
        stopService();
    }

    /** Reads config.yml and starts scanning and listening; returns an error message instead when it is invalid. */
    private String startService() {
        reloadConfig();
        HighlightConfig config;
        try {
            config = HighlightConfig.load(getConfig());
        } catch (IllegalArgumentException e) {
            return "Invalid config.yml: " + e.getMessage();
        }
        if (config.layers().isEmpty()) {
            getLogger().info("No layers enabled: enable one in config.yml, then run /bmhighlight reload.");
        }
        warnUnknownBlocks(config.layers());
        service = new HighlightService(config, getLogger(), getDataFolder().toPath().resolve("state"));
        DirtyChunks dirty = new DirtyChunks(config.rescanDelaySeconds(), service::scanChunk);
        getServer().getPluginManager().registerEvents(new ChangeListener(dirty, config.excludedWorlds(),
                service::chunkUnloaded, service.snapshots, service.stats), this);
        getServer().getScheduler().runTaskTimer(this, dirty::tick, 1, 1);
        return null;
    }

    /** Unregisters listeners and tasks and waits for the last write. */
    private void stopService() {
        HandlerList.unregisterAll(this);
        getServer().getScheduler().cancelTasks(this);
        if (service != null) service.shutdown();
        service = null;
    }

    private void attach(BlueMapAPI api) {
        if (service == null) return;
        service.attach(api, getResource("web/highlight.js"));
    }

    private String reload() {
        stopService();
        String error = startService();
        if (error != null) return error + "; highlighting is off until it is fixed and reloaded.";
        BlueMapAPI.getInstance().ifPresent(this::attach);
        return "Reloaded config.yml; layer changes rescan all region files (see /bmhighlight status).";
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
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String sub = args.length == 0 ? "status" : args[0].toLowerCase();
        if (sub.equals("reload")) {
            sender.sendMessage(reload());
            return true;
        }
        if (service == null) {
            sender.sendMessage("BlueMapHighlight is disabled (see the server log); fix config.yml and run /"
                    + label + " reload.");
            return true;
        }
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
        return args.length == 1 ? List.of("reload", "scan", "status") : List.of();
    }
}
