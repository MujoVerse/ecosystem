package dev.mujobots.exhibit;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.state.StateManager;
import net.minecraft.state.property.BooleanProperty;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.world.World;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Robot pedestal: a redstone rising edge restarts every exhibit standing on this
 * pedestal and on all horizontally connected pedestals, in the same tick, so
 * side-by-side exhibits (e.g. reference vs executed motion) stay in sync.
 * Works with any button, lever, pressure plate or circuit in normal play.
 */
public final class PedestalBlock extends Block {
    public static final BooleanProperty POWERED = Properties.POWERED;
    private static final int MAX_LINKED = 64;

    public PedestalBlock(Settings settings) {
        super(settings);
        setDefaultState(getDefaultState().with(POWERED, false));
    }

    @Override protected void appendProperties(StateManager.Builder<Block, BlockState> builder) { builder.add(POWERED); }

    @Override protected void neighborUpdate(BlockState state, World world, BlockPos pos, Block source, BlockPos sourcePos, boolean notify) {
        if (world.isClient) return;
        boolean powered = world.isReceivingRedstonePower(pos);
        if (powered == state.get(POWERED)) return;
        world.setBlockState(pos, state.with(POWERED, powered), Block.NOTIFY_LISTENERS);
        if (powered) linkedExhibits(world, pos).forEach(ExhibitEntity::restart);
    }

    /** Exhibits standing on the connected pedestal group (flood fill over horizontal neighbours). */
    public static List<ExhibitEntity> linkedExhibits(World world, BlockPos start) {
        Set<BlockPos> group = new HashSet<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        queue.add(start);
        while (!queue.isEmpty() && group.size() < MAX_LINKED) {
            BlockPos pos = queue.poll();
            if (!group.add(pos)) continue;
            for (Direction direction : Direction.Type.HORIZONTAL) {
                BlockPos next = pos.offset(direction);
                if (!group.contains(next) && world.getBlockState(next).getBlock() instanceof PedestalBlock) queue.add(next);
            }
        }
        Box area = null;
        for (BlockPos pos : group) {
            Box above = new Box(pos.up()).stretch(0, 2, 0);
            area = area == null ? above : area.union(above);
        }
        return world.getEntitiesByClass(ExhibitEntity.class, area, exhibit ->
            group.contains(BlockPos.ofFloored(exhibit.getX(), exhibit.getY() - .5, exhibit.getZ())));
    }
}
