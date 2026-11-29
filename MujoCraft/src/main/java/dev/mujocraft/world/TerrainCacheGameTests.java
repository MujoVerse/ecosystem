package dev.mujocraft.world;

import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.test.GameTest;
import net.minecraft.test.TestContext;
import net.minecraft.util.math.*;

public final class TerrainCacheGameTests implements FabricGameTest {
    @GameTest(templateName="mujocraft:test_room", tickLimit=40)
    public void animatedCollisionShapeIsResampledWithoutBlockStateMutation(TestContext context) {
        var world=context.getWorld(); var pos=context.getAbsolutePos(new BlockPos(2,2,2));
        world.setBlockState(pos,Blocks.SHULKER_BOX.getDefaultState());
        var collector=new TerrainCollector();
        var bounds=java.util.List.of(new Box(pos));
        var closed=collector.collect(world,bounds,Vec3d.ZERO);
        var original=world.getBlockState(pos);
        var box=(ShulkerBoxBlockEntity)world.getBlockEntity(pos);
        box.onSyncedBlockEvent(1,1);
        context.waitAndRun(6,()->{
            context.assertTrue(original==world.getBlockState(pos),"Opening does not change the block state");
            var opened=collector.collect(world,bounds,Vec3d.ZERO);
            context.assertTrue(!closed.equals(opened),"Animated collision bounds must not come from the stable terrain cache");
            box.onSyncedBlockEvent(1,0);
            context.complete();
        });
    }
}
