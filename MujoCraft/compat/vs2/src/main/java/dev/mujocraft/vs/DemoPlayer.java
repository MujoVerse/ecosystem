package dev.mujocraft.vs;

import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.ItemUsageContext;
import net.minecraft.registry.Registries;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3d;
import org.valkyrienskies.core.api.ships.LoadedServerShip;

/** Fabric API FakePlayer driving the normal item/block handlers for the scripted demo. */
final class DemoPlayer {
    private DemoPlayer() {}

    static FakePlayer emptyHanded(ServerWorld world, BlockPos near) {
        FakePlayer player = FakePlayer.get(world);
        player.refreshPositionAndAngles(near.getX() + .5, near.getY() + 2, near.getZ() + .5, 0, 90);
        player.setStackInHand(Hand.MAIN_HAND, ItemStack.EMPTY);
        return player;
    }

    /** Use the MuJoCo contact probe item on the ship block that was built at {@code worldBlock}. */
    static void useProbe(ServerWorld world, LoadedServerShip ship, BlockPos worldBlock) {
        Vector3d local = ship.getTransform().getWorldToShip().transformPosition(center(worldBlock));
        BlockPos shipBlock = BlockPos.ofFloored(local.x, local.y, local.z);
        FakePlayer player = emptyHanded(world, worldBlock);
        player.setStackInHand(Hand.MAIN_HAND, new ItemStack(MujoCraftVs.CONTACT_PROBE));
        ActionResult result = MujoCraftVs.CONTACT_PROBE.useOnBlock(new ItemUsageContext(player, Hand.MAIN_HAND,
            new BlockHitResult(Vec3d.ofCenter(shipBlock).add(0, .5, 0), Direction.UP, shipBlock, false)));
        player.setStackInHand(Hand.MAIN_HAND, ItemStack.EMPTY);
        if (!result.isAccepted()) throw new IllegalStateException("Contact probe was rejected at " + shipBlock + ": " + result);
    }

    /** Two uses of VS2's own Area Assembler with one stack: first corner, then second corner assembles. */
    static void areaAssemble(ServerWorld world, BlockPos first, BlockPos second) {
        Item assembler = Registries.ITEM.get(new Identifier("valkyrienskies", "area_assembler"));
        FakePlayer player = emptyHanded(world, first);
        player.setStackInHand(Hand.MAIN_HAND, new ItemStack(assembler));
        for (BlockPos corner : new BlockPos[] {first, second}) {
            assembler.useOnBlock(new ItemUsageContext(player, Hand.MAIN_HAND,
                new BlockHitResult(Vec3d.ofCenter(corner).add(0, .5, 0), Direction.UP, corner, false)));
        }
        player.setStackInHand(Hand.MAIN_HAND, ItemStack.EMPTY);
    }

    private static Vector3d center(BlockPos pos) { return new Vector3d(pos.getX() + .5, pos.getY() + .5, pos.getZ() + .5); }
}
