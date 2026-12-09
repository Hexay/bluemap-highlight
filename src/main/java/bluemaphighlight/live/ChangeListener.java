package bluemaphighlight.live;

import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import org.bukkit.Chunk;
import org.bukkit.Material;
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
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.StructureGrowEvent;

/**
 * Marks a chunk dirty when an event replaces a highlighted block or creates one; every other block change is ignored.
 * Changes without an event (WorldEdit, /fill, other plugins) and new chunks are read from the region file once the
 * server saves them (README "How it finds blocks").
 */
public final class ChangeListener implements Listener {

    private final DirtyChunks dirty;
    private final Set<String> excludedWorlds;
    private final Consumer<Chunk> unloaded;
    private final SnapshotScanner blocks;
    private final LiveStats stats;

    public ChangeListener(DirtyChunks dirty, Set<String> excludedWorlds, Consumer<Chunk> unloaded,
                          SnapshotScanner blocks, LiveStats stats) {
        this.dirty = dirty;
        this.excludedWorlds = excludedWorlds;
        this.unloaded = unloaded;
        this.blocks = blocks;
        this.stats = stats;
    }

    /** Marks {@code block}'s chunk if its current type or {@code other} (what it was or becomes) is highlighted. */
    private void mark(Block block, Material other) {
        stats.events++;
        if (!blocks.matches(block.getType()) && (other == null || !blocks.matches(other))) return;
        World world = block.getWorld();
        if (excludedWorlds.contains(world.getName())) return;
        stats.marked++;
        dirty.markBlock(world, block.getX(), block.getZ());
    }

    private void mark(Block block) {
        mark(block, null);
    }

    private void markAll(List<Block> list) {
        for (Block b : list) mark(b);
    }

    /** {@code states} hold the new blocks; their positions still hold the old ones (or the reverse). */
    private void markStates(List<BlockState> states) {
        for (BlockState s : states) mark(s.getBlock(), s.getType());
    }

    // a moved block lands one step along or against the reported direction, depending on extend/retract
    private void markMoved(Block piston, List<Block> moved, BlockFace direction) {
        mark(piston.getRelative(direction), piston.getType());
        for (Block b : moved) {
            if (!blocks.matches(b.getType())) continue;
            mark(b);
            mark(b.getRelative(direction), b.getType());
            mark(b.getRelative(direction.getOppositeFace()), b.getType());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void on(BlockPlaceEvent e) {
        mark(e.getBlock(), e.getBlockReplacedState().getType());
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
        mark(e.getBlock(), e.getNewState().getType());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void on(BlockFormEvent e) {
        mark(e.getBlock(), e.getNewState().getType());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void on(BlockGrowEvent e) {
        mark(e.getBlock(), e.getNewState().getType());
    }

    // also the dragon egg teleporting: then the source block changes too
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void on(BlockFromToEvent e) {
        Material from = e.getBlock().getType();
        mark(e.getToBlock(), from);
        if (blocks.matches(from)) mark(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void on(LeavesDecayEvent e) {
        mark(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void on(BlockExplodeEvent e) {
        BlockState exploded = e.getExplodedBlockState();
        mark(e.getBlock(), exploded == null ? null : exploded.getType());
        markAll(e.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void on(EntityExplodeEvent e) {
        markAll(e.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void on(EntityChangeBlockEvent e) {
        mark(e.getBlock(), e.getTo());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void on(StructureGrowEvent e) {
        markStates(e.getBlocks());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void on(BlockPistonExtendEvent e) {
        markMoved(e.getBlock(), e.getBlocks(), e.getDirection());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void on(BlockPistonRetractEvent e) {
        markMoved(e.getBlock(), e.getBlocks(), e.getDirection());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void on(ChunkUnloadEvent e) {
        if (!excludedWorlds.contains(e.getWorld().getName())) unloaded.accept(e.getChunk());
    }
}
