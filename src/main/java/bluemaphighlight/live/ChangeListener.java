package bluemaphighlight.live;

import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.StructureGrowEvent;

/**
 * Marks chunks dirty on the common ways blocks change. Anything without an event (WorldEdit, other plugins) is caught
 * when the chunk unloads, which scans it from a snapshot right away.
 */
public final class ChangeListener implements Listener {

    private final DirtyChunks dirty;
    private final Set<String> excludedWorlds;
    private final Consumer<Chunk> scanNow;

    public ChangeListener(DirtyChunks dirty, Set<String> excludedWorlds, Consumer<Chunk> scanNow) {
        this.dirty = dirty;
        this.excludedWorlds = excludedWorlds;
        this.scanNow = scanNow;
    }

    private void mark(Block block) {
        World world = block.getWorld();
        if (!excludedWorlds.contains(world.getName())) dirty.markBlock(world, block.getX(), block.getZ());
    }

    private void markAll(List<Block> blocks) {
        blocks.forEach(this::mark);
    }

    private void markStates(List<BlockState> states) {
        states.forEach(s -> mark(s.getBlock()));
    }

    // moved blocks land one step along or against the reported direction, depending on extend/retract
    private void markMoved(List<Block> blocks, BlockFace direction) {
        for (Block b : blocks) {
            mark(b);
            mark(b.getRelative(direction));
            mark(b.getRelative(direction.getOppositeFace()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void on(BlockPlaceEvent e) {
        mark(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void on(BlockMultiPlaceEvent e) {
        markStates(e.getReplacedBlockStates());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void on(BlockBreakEvent e) {
        mark(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void on(BlockBurnEvent e) {
        mark(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void on(BlockFadeEvent e) {
        mark(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void on(BlockFormEvent e) {
        mark(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void on(BlockGrowEvent e) {
        mark(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void on(BlockFromToEvent e) {
        mark(e.getToBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void on(LeavesDecayEvent e) {
        mark(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void on(BlockExplodeEvent e) {
        mark(e.getBlock());
        markAll(e.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void on(EntityExplodeEvent e) {
        markAll(e.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void on(EntityChangeBlockEvent e) {
        mark(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void on(StructureGrowEvent e) {
        markStates(e.getBlocks());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void on(BlockPistonExtendEvent e) {
        markMoved(e.getBlocks(), e.getDirection());
        mark(e.getBlock().getRelative(e.getDirection()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void on(BlockPistonRetractEvent e) {
        markMoved(e.getBlocks(), e.getDirection());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void on(ChunkLoadEvent e) {
        if (e.isNewChunk()) dirty.mark(e.getWorld(), e.getChunk().getX(), e.getChunk().getZ());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void on(ChunkUnloadEvent e) {
        if (!excludedWorlds.contains(e.getWorld().getName())) scanNow.accept(e.getChunk());
    }
}
