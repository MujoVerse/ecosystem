package dev.mujocraft.vs;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.entity.decoration.DisplayEntity;
import net.minecraft.registry.Registries;
import net.minecraft.test.TestContext;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockPos;
import org.valkyrienskies.core.api.ships.LoadedServerShip;
import org.valkyrienskies.mod.common.VSGameUtilsKt;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

/** Explicitly enabled two-process fixture; uses actual VS world and attachment persistence. */
public final class VsAcceptancePersistence {
    private VsAcceptancePersistence() {}

    public static void checkpoint(TestContext test, LoadedServerShip ship, VsContactAttachment probe,
                                  BlockPos bearing, double omega, double recoilDelta) {
        requireEnabled();
        probe.pause();
        int[] ticks = {0};
        boolean[] finished = {false};
        test.runAtEveryTick(() -> {
            if (finished[0] || ++ticks[0] < 20) return;
            finished[0] = true;
            JsonObject receipt;
            synchronized (probe) {
                if (probe.failure != null) throw new IllegalStateException(probe.failure);
                if (probe.integrationState == null || probe.physicsSteps == 0) throw new IllegalStateException("No native state to persist");
                receipt = state(test, ship, probe, "create");
                receipt.addProperty("bearingX", bearing.getX());
                receipt.addProperty("bearingY", bearing.getY());
                receipt.addProperty("bearingZ", bearing.getZ());
                receipt.addProperty("maximumDrivenAngularVelocity", omega);
                receipt.addProperty("measuredRecoilVelocityDelta", recoilDelta);
                receipt.addProperty("checkpointMode", "native attachment paused for byte-exact verification; VS machinery remains dynamic");
            }
            // The separate process subsequently proves these fields were serialized by VS,
            // rather than restoring this JSON into the attachment itself.
            test.getWorld().getServer().save(false, true, true);
            write(receipt, "create");
            MujoCraftVs.LOGGER.info("VS acceptance create checkpoint passed: {}", receipt);
            test.complete();
        });
    }

    public static void runReload(TestContext test) {
        requireEnabled();
        JsonObject original = read("create");
        String actualWorld = test.getWorld().getServer().getSavePath(WorldSavePath.ROOT).toAbsolutePath().normalize().toString();
        if (!actualWorld.equals(original.get("worldPath").getAsString())) throw new IllegalStateException("Reload opened a different world");
        long id = original.get("shipId").getAsLong();
        BlockPos bearing = new BlockPos(original.get("bearingX").getAsInt(), original.get("bearingY").getAsInt(), original.get("bearingZ").getAsInt());
        test.getWorld().setChunkForced(bearing.getX() >> 4, bearing.getZ() >> 4, true);
        var player = test.createMockCreativeServerPlayerInWorld();
        player.refreshPositionAndAngles(bearing.getX() + .5, bearing.getY() + 2, bearing.getZ() + .5, 0, 0);
        int[] ticks = {0}, resumedAt = {-1}, reversedAt = {-1}, motorBefore = {0};
        boolean[] finished = {false};
        long[] initialSteps = {0};
        double[] initialImpulse = {0}, maximumOmega = {0}, maximumForce = {0};
        double[] omegaBeforeReverse = {0}, maximumOppositeOmega = {0};
        long[] deadline = {System.nanoTime()};
        test.runAtEveryTick(() -> {
            if (finished[0]) return;
            VsBridgeGameTests.paceAcceptanceTick(deadline);
            ticks[0]++;
            LoadedServerShip ship = VSGameUtilsKt.getShipObjectWorld(test.getWorld()).getLoadedShips().getById(id);
            if (ship == null) {
                if (ticks[0] > 600) throw new IllegalStateException("Persisted VS ship did not load: " + id);
                return;
            }
            VsContactAttachment probe = ship.getAttachment(VsContactAttachment.class);
            if (probe == null) throw new IllegalStateException("VS did not restore the registered MuJoCo attachment");
            if (probe.failure != null) throw new IllegalStateException(probe.failure);
            if (resumedAt[0] < 0) {
                var display = test.getWorld().getEntity(UUID.fromString(probe.body(0).displayUuid));
                if (display == null) {
                    if (ticks[0] > 600) throw new IllegalStateException("Saved probe display entity did not load");
                    return;
                }
                if (!(display instanceof DisplayEntity.BlockDisplayEntity)) throw new IllegalStateException("Saved display UUID refers to a different entity type");
                synchronized (probe) {
                    if (!probe.paused) throw new IllegalStateException("Saved pause flag was not restored");
                    if (probe.physicsSteps != original.get("physicsSteps").getAsLong()) throw new IllegalStateException("Native counters changed before reload verification");
                    if (Double.doubleToLongBits(probe.simulationSeconds) != Double.doubleToLongBits(original.get("simulationSeconds").getAsDouble())) {
                        throw new IllegalStateException("Native simulation clock was not restored");
                    }
                    if (!original.get("displayUuid").getAsString().equals(probe.body(0).displayUuid)) throw new IllegalStateException("Probe display UUID changed");
                    if (!original.get("integrationSha256").getAsString().equals(digest(probe.integrationState))) throw new IllegalStateException("Serialized native integration state changed");
                    JsonArray saved = original.getAsJsonArray("probeState");
                    if (probe.body(0).state == null || saved.size() != probe.body(0).state.length) throw new IllegalStateException("Probe state shape changed");
                    for (int i = 0; i < saved.size(); i++) {
                        if (Double.doubleToLongBits(saved.get(i).getAsDouble()) != Double.doubleToLongBits(probe.body(0).state[i])) {
                            throw new IllegalStateException("Probe dynamic state component was not restored: " + i);
                        }
                    }
                    checkBearing(test, bearing, id);
                    initialSteps[0] = probe.physicsSteps;
                    initialImpulse[0] = probe.accumulatedImpulse[1];
                    resumedAt[0] = ticks[0];
                    probe.resume();
                }
                return;
            }
            maximumOmega[0] = Math.max(maximumOmega[0], ship.getAngularVelocity().length());
            double omegaY = ship.getAngularVelocity().y();
            // VS normally freezes loaded ships briefly. Wait for actual powered motion
            // before changing the existing Create speed setting, then require reversal.
            if (reversedAt[0] < 0 && ticks[0] - resumedAt[0] >= 120 && Math.abs(omegaY) > .2) {
                motorBefore[0] = reverseMotor(test, bearing);
                omegaBeforeReverse[0] = omegaY;
                reversedAt[0] = ticks[0];
            }
            if (reversedAt[0] >= 0) {
                maximumOppositeOmega[0] = Math.max(maximumOppositeOmega[0], -Math.signum(omegaBeforeReverse[0]) * omegaY);
            }
            double[] force = probe.lastForce;
            maximumForce[0] = Math.max(maximumForce[0], Math.sqrt(force[0]*force[0] + force[1]*force[1] + force[2]*force[2]));
            if (ticks[0] - resumedAt[0] < 300) return;
            if (maximumOmega[0] < .1) throw new IllegalStateException("Saved Create/Clockwork machinery did not resume rotation");
            if (reversedAt[0] < 0 || maximumOppositeOmega[0] < .1) {
                throw new IllegalStateException("Saved machinery did not physically reverse after the normal Create motor setting changed");
            }
            if (probe.physicsSteps < initialSteps[0] + 100) throw new IllegalStateException("Native physics did not continue after restart");
            if (maximumForce[0] < 1 || Math.abs(probe.accumulatedImpulse[1] - initialImpulse[0]) < 20) {
                throw new IllegalStateException("No fresh reciprocal contact after restart");
            }
            checkBearing(test, bearing, id);
            probe.pause();
            JsonObject receipt;
            synchronized (probe) {
                receipt = state(test, ship, probe, "reload");
                receipt.addProperty("originalPhysicsSteps", initialSteps[0]);
                receipt.addProperty("maximumDrivenAngularVelocity", maximumOmega[0]);
                receipt.addProperty("maximumFreshContactForce", maximumForce[0]);
                receipt.addProperty("freshReactionImpulseY", probe.accumulatedImpulse[1] - initialImpulse[0]);
                receipt.addProperty("exactNativeStateBeforeResume", true);
                receipt.addProperty("sameDisplayUuid", true);
                receipt.addProperty("motorSpeedBeforeReversal", motorBefore[0]);
                receipt.addProperty("motorSpeedAfterReversal", -motorBefore[0]);
                receipt.addProperty("angularVelocityBeforeReversal", omegaBeforeReverse[0]);
                receipt.addProperty("oppositeAngularVelocityObserved", maximumOppositeOmega[0]);
                receipt.addProperty("createMeasuredRecoilVelocityDelta", original.get("measuredRecoilVelocityDelta").getAsDouble());
            }
            finished[0] = true;
            test.getWorld().getServer().save(false, true, true);
            write(receipt, "reload");
            MujoCraftVs.LOGGER.info("VS acceptance reload passed: {}", receipt);
            test.complete();
        });
    }

    private static void checkBearing(TestContext test, BlockPos absolute, long expectedShip) {
        Object bearing = test.getWorld().getBlockEntity(absolute);
        if (bearing == null) throw new IllegalStateException("Saved Clockwork bearing block entity is missing");
        if (!Registries.BLOCK.getId(test.getWorld().getBlockState(absolute.down()).getBlock()).toString().equals("create:creative_motor")) {
            throw new IllegalStateException("Saved Create creative motor is missing");
        }
        try {
            Object mode = bearing.getClass().getMethod("getMovementMode").invoke(bearing);
            Object selected = mode.getClass().getMethod("get").invoke(mode);
            if (!(selected instanceof Enum<?> value) || !value.name().equals("UNLOCKED")) {
                throw new IllegalStateException("Fixture requires Clockwork's existing continuous-speed UNLOCKED mode");
            }
            if (!(boolean) bearing.getClass().getMethod("isRunning").invoke(bearing)
                || (long) bearing.getClass().getMethod("getShiptraptionID").invoke(bearing) != expectedShip) {
                throw new IllegalStateException("Saved bearing lost its running ship linkage");
            }
            if (Math.abs(((Number) bearing.getClass().getMethod("getRealisticAngularSpeed").invoke(bearing)).doubleValue()) < .01) {
                throw new IllegalStateException("Saved Create drive no longer supplies a nonzero bearing target");
            }
        } catch (ReflectiveOperationException failure) { throw new IllegalStateException("Pinned Clockwork API changed", failure); }
    }

    private static int reverseMotor(TestContext test, BlockPos bearing) {
        Object motor = test.getWorld().getBlockEntity(bearing.down());
        try {
            Object speed = motor.getClass().getField("generatedSpeed").get(motor);
            int current = ((Number) speed.getClass().getMethod("getValue").invoke(speed)).intValue();
            if (current == 0) throw new IllegalStateException("Create motor has no powered speed setting");
            speed.getClass().getMethod("setValue", int.class).invoke(speed, -current);
            return current;
        } catch (ReflectiveOperationException failure) { throw new IllegalStateException("Pinned Create speed-setting API changed", failure); }
    }

    private static JsonObject state(TestContext test, LoadedServerShip ship, VsContactAttachment probe, String phase) {
        JsonObject receipt = new JsonObject();
        receipt.addProperty("status", "passed"); receipt.addProperty("phase", phase);
        receipt.addProperty("worldPath", test.getWorld().getServer().getSavePath(WorldSavePath.ROOT).toAbsolutePath().normalize().toString());
        receipt.addProperty("shipId", ship.getId()); receipt.addProperty("displayUuid", probe.body(0).displayUuid);
        receipt.addProperty("physicsSteps", probe.physicsSteps); receipt.addProperty("simulationSeconds", probe.simulationSeconds);
        receipt.addProperty("integrationSha256", digest(probe.integrationState));
        JsonArray state = new JsonArray(); for (double value : probe.body(0).state) state.add(value);
        receipt.add("probeState", state);
        JsonArray impulse = new JsonArray(); for (double value : probe.accumulatedImpulse) impulse.add(value);
        receipt.add("accumulatedImpulse", impulse);
        return receipt;
    }
    private static void requireEnabled() {
        if (!Boolean.getBoolean("mujocraft.vs.acceptance")) throw new IllegalStateException("Persistence fixture requires explicit acceptance mode");
    }
    private static Path receiptPath(String phase) { return FabricLoader.getInstance().getGameDir().resolve("acceptance-" + phase + ".json"); }
    private static JsonObject read(String phase) {
        try { return JsonParser.parseString(Files.readString(receiptPath(phase))).getAsJsonObject(); }
        catch (IOException failure) { throw new IllegalStateException("Missing previous-process receipt", failure); }
    }
    private static void write(JsonObject receipt, String phase) {
        try { Files.writeString(receiptPath(phase), receipt.toString()); }
        catch (IOException failure) { throw new IllegalStateException("Cannot write acceptance receipt", failure); }
    }
    private static String digest(byte[] data) {
        if (data == null) throw new IllegalStateException("Missing native integration snapshot");
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
