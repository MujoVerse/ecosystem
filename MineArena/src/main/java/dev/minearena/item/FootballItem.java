package dev.minearena.item;

import dev.mujobots.MujoBots;
import dev.mujobots.entity.FootballBallEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemUsageContext;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.ActionResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.event.GameEvent;

/** Places the shared physical ball without starting a scenario or changing terrain. */
public final class FootballItem extends Item {
    public FootballItem(Settings settings) {
        super(settings);
    }

    @Override public ActionResult useOnBlock(ItemUsageContext context) {
        var world = context.getWorld();
        var player = context.getPlayer();
        var stack = context.getStack();
        var center = context.getHitPos().add(Vec3d.of(context.getSide().getVector())
            .multiply(FootballBallEntity.RADIUS + .001));
        if (stack.isEmpty() || player != null && (!world.canPlayerModifyAt(player, context.getBlockPos())
            || !player.canPlaceOn(BlockPos.ofFloored(center), context.getSide(), stack))) return ActionResult.FAIL;

        var ball = new FootballBallEntity(MujoBots.BALL, world);
        ball.setPosition(center);
        var bounds = ball.physicsBounds();
        if (bounds.minY < world.getBottomY() || bounds.maxY > world.getTopY()
            || !world.getWorldBorder().contains(bounds) || !world.isSpaceEmpty(ball, bounds)) return ActionResult.FAIL;
        if (world instanceof ServerWorld server) {
            if (!server.spawnEntity(ball)) return ActionResult.FAIL;
            if (player == null || !player.isCreative()) stack.decrement(1);
            server.emitGameEvent(player, GameEvent.ENTITY_PLACE, center);
        }
        return ActionResult.success(world.isClient);
    }
}
