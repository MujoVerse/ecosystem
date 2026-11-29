package dev.mujocraft.vs;

import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.item.ItemStack;
import net.minecraft.item.ItemUsageContext;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.state.property.Properties;
import net.minecraft.test.GameTest;
import net.minecraft.test.TestContext;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import org.valkyrienskies.core.api.ships.LoadedServerShip;
import org.valkyrienskies.mod.common.VSGameUtilsKt;

/** Real Clockwork block interactions and Create motors; no custom assembler or emulated ship. */
public final class VsBridgeGameTests implements FabricGameTest {
    @GameTest(templateName = FabricGameTest.EMPTY_STRUCTURE, batchId = "mujocraft_vs", tickLimit = 1200)
    public void existingToolAssemblyDriveAndReciprocalContact(TestContext test) {
        if (!FabricLoader.getInstance().isModLoaded("vs_clockwork") || !FabricLoader.getInstance().isModLoaded("create")) {
            test.throwGameTestException("Run the pinned production ecosystem fixture; Clockwork and Create are required");
        }
        if (System.getProperty("mujocraft.vs.phase", "create").equals("reload")) {
            VsAcceptancePersistence.runReload(test);
            return;
        }
        Block motor = Registries.BLOCK.get(new Identifier("create", "creative_motor"));
        Block bearing = Registries.BLOCK.get(new Identifier("vs_clockwork", "phys_bearing"));
        // Outside the empty GameTest template, so placing the template on reboot cannot replace the fixtures.
        BlockPos[] bearings = {new BlockPos(16, 13, 16), new BlockPos(24, 29, 16), new BlockPos(32, 29, 16)};
        for (BlockPos pos : bearings) {
            BlockPos absolute = test.getAbsolutePos(pos);
            test.getWorld().setChunkForced(absolute.getX() >> 4, absolute.getZ() >> 4, true);
            test.setBlockState(pos.down(), facing(motor.getDefaultState(), Direction.UP));
            test.setBlockState(pos, facing(bearing.getDefaultState(), Direction.UP));
            test.setBlockState(pos.up(), net.minecraft.block.Blocks.STONE);
        }
        ServerPlayerEntity player = test.createMockCreativeServerPlayerInWorld();
        player.setStackInHand(Hand.MAIN_HAND, ItemStack.EMPTY);
        test.runAtTick(20, () -> {
            for (BlockPos pos : bearings) {
                selectSpeedDrivenMode(test, pos);
                test.useBlock(pos, player);
            }
        });
        long[] ticks = {0};
        long[] releaseTick = {-1};
        VsContactAttachment[] mainProbe = {null};
        VsContactAttachment[] impactProbe = {null};
        LoadedServerShip[] ships = new LoadedServerShip[3];
        double[] maximumAngularVelocity = {0};
        double[] initialVelocityDifference = {0};
        double[] measuredRecoilDelta = {0};
        boolean[] checkpointStarted = {false};
        long[] tickDeadline = {System.nanoTime()};
        test.runAtEveryTick(() -> {
            paceAcceptanceTick(tickDeadline);
            ticks[0]++;
            if (ticks[0] < 25 || checkpointStarted[0]) return;
            for (int index = 0; index < ships.length; index++) {
                if (ships[index] == null) ships[index] = assembledShip(test, bearings[index]);
                if (ships[index] == null) return;
            }
            LoadedServerShip main = ships[0];
            maximumAngularVelocity[0] = Math.max(maximumAngularVelocity[0], main.getAngularVelocity().length());
            if (mainProbe[0] == null) mainProbe[0] = useProbe(test, player, main);
            if (mainProbe[0].failure != null) test.throwGameTestException(mainProbe[0].failure);

            // Two initially matched real VS ships form a causal response comparison. Break their
            // existing bearings after proving the motor path, then impact only the first ship.
            // Main fixture stays driven for the save/reload acceptance.
            // VS's normal five-second ship-load freeze must finish before the free-body comparison.
            if (releaseTick[0] < 0 && ticks[0] >= 160 && maximumAngularVelocity[0] > 0.1) {
                test.removeBlock(bearings[1]);
                test.removeBlock(bearings[2]);
                releaseTick[0] = ticks[0];
            }
            if (releaseTick[0] >= 0 && ticks[0] >= releaseTick[0] + 6 && impactProbe[0] == null) {
                initialVelocityDifference[0] = ships[1].getVelocity().y() - ships[2].getVelocity().y();
                impactProbe[0] = useProbe(test, player, ships[1]);
                double[] impactState = impactProbe[0].body(0).state.clone();
                impactState[9] = ships[1].getVelocity().y() - 3.0; // MJ world Z is MC world Y.
                impactProbe[0].resetBody(0, impactState);
            }
            if (impactProbe[0] != null) {
                if (impactProbe[0].failure != null) test.throwGameTestException(impactProbe[0].failure);
                // Compare only the early impact window; later terrain landings are a different effect.
                if (impactProbe[0].simulationSeconds <= 0.6 && impactProbe[0].accumulatedImpulse[1] < -20) {
                    double difference = ships[1].getVelocity().y() - ships[2].getVelocity().y() - initialVelocityDifference[0];
                    measuredRecoilDelta[0] = Math.min(measuredRecoilDelta[0], difference);
                }
            }
            if (ticks[0] < 240) return;
            if (maximumAngularVelocity[0] < 0.1) test.throwGameTestException("Create motor did not physically rotate the Clockwork-assembled VS ship");
            if (mainProbe[0].physicsSteps < 100) test.throwGameTestException("VS physics callback did not advance MuJoCo");
            if (!(mainProbe[0].accumulatedImpulse[1] < -20)) test.throwGameTestException("No downward reciprocal contact impulse on main VS ship: " + mainProbe[0].accumulatedImpulse[1]);
            if (impactProbe[0] == null || !(impactProbe[0].accumulatedImpulse[1] < -20)) test.throwGameTestException("Impact probe did not physically contact released VS ship");
            if (!(measuredRecoilDelta[0] < -0.01)) test.throwGameTestException("VS body did not respond relative to unprobed control; deltaVy=" + measuredRecoilDelta[0]);
            MujoCraftVs.LOGGER.info("Real VS contact response: drivenShip={}, omegaMax={}, impulseY={}, impactShip={}, controlShip={}, deltaVy={}",
                main.getId(), maximumAngularVelocity[0], mainProbe[0].accumulatedImpulse[1], ships[1].getId(), ships[2].getId(), measuredRecoilDelta[0]);
            checkpointStarted[0] = true;
            VsAcceptancePersistence.checkpoint(test, main, mainProbe[0], test.getAbsolutePos(bearings[0]),
                maximumAngularVelocity[0], measuredRecoilDelta[0]);
        });
    }

    private static LoadedServerShip assembledShip(TestContext test, BlockPos relativeBearing) {
        Object bearing = test.getBlockEntity(relativeBearing);
        try {
            if (!(boolean) bearing.getClass().getMethod("isRunning").invoke(bearing)) return null;
            long id = (long) bearing.getClass().getMethod("getShiptraptionID").invoke(bearing);
            return VSGameUtilsKt.getShipObjectWorld(test.getWorld()).getLoadedShips().getById(id);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Pinned Clockwork fixture API differs from published binary", failure);
        }
    }

    /** The existing wrench UI exposes the same ScrollOptionBehaviour value change. */
    private static void selectSpeedDrivenMode(TestContext test, BlockPos relativeBearing) {
        Object bearing = test.getBlockEntity(relativeBearing);
        try {
            Object mode = bearing.getClass().getMethod("getMovementMode").invoke(bearing);
            Class<?> modes = Class.forName("org.valkyrienskies.clockwork.platform.api.ContraptionController$LockedMode");
            Object unlocked = modes.getField("UNLOCKED").get(null);
            int ordinal = ((Enum<?>) unlocked).ordinal();
            mode.getClass().getMethod("setValue", int.class).invoke(mode, ordinal);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot select existing Clockwork speed-driven mode", failure);
        }
    }

    private static VsContactAttachment useProbe(TestContext test, ServerPlayerEntity player, LoadedServerShip ship) {
        var bounds = ship.getShipAABB();
        if (bounds == null) throw new IllegalStateException("Assembled ship has no collision bounds");
        BlockPos local = new BlockPos(bounds.minX(), bounds.minY(), bounds.minZ());
        player.setStackInHand(Hand.MAIN_HAND, new ItemStack(MujoCraftVs.CONTACT_PROBE));
        ItemUsageContext context = new ItemUsageContext(player, Hand.MAIN_HAND,
            new BlockHitResult(Vec3d.ofCenter(local).add(0, 0.5, 0), Direction.UP, local, false));
        var result = MujoCraftVs.CONTACT_PROBE.useOnBlock(context);
        VsContactAttachment probe = ship.getAttachment(VsContactAttachment.class);
        if (probe == null) test.throwGameTestException("Probe item did not attach: result=" + result +
            ", clicked=" + local + ", block=" + test.getWorld().getBlockState(local));
        return probe;
    }

    private static BlockState facing(BlockState state, Direction direction) { return state.with(Properties.FACING, direction); }

    /** GameTest otherwise runs game ticks faster than VS's wall-clock physics pipeline. */
    static void paceAcceptanceTick(long[] deadline) {
        deadline[0] = Math.max(deadline[0] + 50_000_000L, System.nanoTime());
        long remaining;
        while ((remaining = deadline[0] - System.nanoTime()) > 0) {
            java.util.concurrent.locks.LockSupport.parkNanos(remaining);
        }
    }
}
