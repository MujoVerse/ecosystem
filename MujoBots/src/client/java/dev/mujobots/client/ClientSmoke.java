package dev.mujobots.client;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mujobots.entity.RobotEntity;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

/** Opt-in real-client acceptance; never acts in a normal user world. */
final class ClientSmoke {
    private record Sample(String uuid, double x, double y, double z, long physicsSteps,
                          long policySteps, double upright, int nativeBytes, String controller) {}
    private final String mode;
    private volatile Sample latest;
    private volatile String serverFailure;
    private int ticks, startup;
    private boolean initialized, checkedWorld, finished, screenshotSaved;
    private IOException screenshotFailure;
    private Sample baseline;
    private JsonObject prior;

    private ClientSmoke(String mode) {
        if (!mode.equals("create") && !mode.equals("reload")) throw new IllegalArgumentException("Invalid smoke mode");
        this.mode = mode;
    }
    static void install(String mode) { ClientTickEvents.END_CLIENT_TICK.register(new ClientSmoke(mode)::tick); }

    private void tick(MinecraftClient client) {
        if (finished) return;
        try {
            if (!initialized) {
                client.options.pauseOnLostFocus = false;
                client.getWindow().setTitle("MujoBots WALK verification — " + mode);
                GLFW.glfwHideWindow(client.getWindow().getHandle());
                initialized = true;
            }
            if (client.world == null || client.player == null || client.getServer() == null) {
                if (startup == 100) {
                    org.slf4j.LoggerFactory.getLogger("MujoBots").info("Verification startup screen: {}",
                        client.currentScreen == null ? "none" : client.currentScreen.getClass().getName());
                    ScreenshotRecorder.saveScreenshot(client.runDirectory, "mujobots-startup.png", client.getFramebuffer(), ignored -> {});
                }
                if (++startup > 1800) throw new IllegalStateException("Verification world did not load");
                return;
            }
            if (!checkedWorld) {
                Path expected = client.runDirectory.toPath().resolve("saves/MujoBots Verification").toAbsolutePath().normalize();
                Path actual = client.getServer().getSavePath(WorldSavePath.ROOT).toAbsolutePath().normalize();
                if (!expected.equals(actual)) throw new IllegalStateException("Refusing smoke actions outside dedicated fixture: " + actual);
                if (mode.equals("reload")) prior = JsonParser.parseString(Files.readString(
                    client.runDirectory.toPath().resolve("client-smoke-create.json"))).getAsJsonObject();
                client.setScreen(null);
                checkedWorld = true;
            }
            ticks++;
            if (mode.equals("create")) {
                if (ticks == 10) command(client, "tp @s 18.5 -60 8.5 -90 10");
                if (ticks == 25) command(client, "mujobots spawn t2 20.5 -60 5.5 -90");
                if (ticks == 55) command(client, "mujobots walk 0.35 0 0");
            }
            requestSample(client);
            if (serverFailure != null) throw new IllegalStateException(serverFailure);
            Sample sample = latest;
            if (sample != null && ticks >= (mode.equals("create") ? 50 : 5)) {
                if (baseline == null) {
                    baseline = sample;
                    if (prior != null) {
                        if (!prior.get("uuid").getAsString().equals(sample.uuid)) throw new IllegalStateException("Robot identity did not survive reload");
                        if (sample.physicsSteps < prior.get("physicsSteps").getAsLong()
                            || sample.policySteps < prior.get("policySteps").getAsLong()) {
                            throw new IllegalStateException("Native/controller counters reset during save/reload");
                        }
                        if (Math.hypot(sample.x-prior.get("x").getAsDouble(), sample.z-prior.get("z").getAsDouble()) > 1) {
                            throw new IllegalStateException("Saved robot position changed by more than continued motion can explain");
                        }
                    }
                }
                if (!Double.isFinite(sample.x + sample.y + sample.z) || sample.upright < .65 || sample.y < -59.5) {
                    throw new IllegalStateException("Robot fell or has invalid state: " + sample);
                }
                if (ticks % 40 == 0) command(client, "tp @s " + (sample.x-2.5) + " -60 " + (sample.z+3.5));
                RobotEntity visible = clientRobot(client);
                Vec3d target = visible.getPos().add(0, .05, 0).subtract(client.player.getEyePos());
                client.player.setYaw((float)Math.toDegrees(Math.atan2(-target.x, target.z)));
                client.player.setPitch((float)-Math.toDegrees(Math.atan2(target.y, Math.hypot(target.x, target.z))));
            }
            if (ticks == 120) {
                if (latest == null) throw new IllegalStateException("No server robot sample received");
                client.options.hudHidden = true;
                capture(client);
            }
            if (screenshotFailure != null) throw screenshotFailure;
            if (ticks >= 190 && screenshotSaved && sample != null) {
                if (baseline == null || Math.hypot(sample.x-baseline.x, sample.z-baseline.z) < .5) {
                    throw new IllegalStateException("WALK did not produce at least 0.5 m real displacement");
                }
                if (sample.policySteps <= baseline.policySteps || sample.nativeBytes == 0) {
                    throw new IllegalStateException("Policy inference or native persistence did not advance");
                }
                if (Math.abs(sample.policySteps - (sample.physicsSteps+9)/10) > 1) {
                    throw new IllegalStateException("Policy rate is not 50 Hz at 500 Hz physics");
                }
                JsonObject receipt = receipt(sample);
                receipt.addProperty("displacement", Math.hypot(sample.x-baseline.x, sample.z-baseline.z));
                receipt.addProperty("screenshot", "screenshots/mujobots-" + mode + ".png");
                Files.writeString(receiptPath(client), receipt.toString());
                finished = true;
                client.scheduleStop();
            }
            if (ticks > 300) throw new IllegalStateException("Client verification did not finish");
        } catch (Exception failure) {
            finished = true;
            JsonObject receipt = new JsonObject();
            receipt.addProperty("status", "failed"); receipt.addProperty("mode", mode);
            receipt.addProperty("error", failure.toString());
            if (latest != null) receipt.add("sample", receipt(latest));
            try { Files.writeString(receiptPath(client), receipt.toString()); }
            catch (IOException writeFailure) { failure.addSuppressed(writeFailure); }
            org.slf4j.LoggerFactory.getLogger("MujoBots").error("Client verification failed", failure);
            client.scheduleStop();
        }
    }

    private void requestSample(MinecraftClient client) {
        var key = client.world.getRegistryKey();
        client.getServer().execute(() -> {
            try {
                var world = client.getServer().getWorld(key);
                var found = new ArrayList<RobotEntity>();
                for (var entity : world.iterateEntities()) if (entity instanceof RobotEntity robot && robot.robotId().equals("t2")) found.add(robot);
                if (found.isEmpty()) return;
                if (found.size() != 1) throw new IllegalStateException("Expected exactly one fixture robot, got " + found.size());
                RobotEntity robot = found.getFirst();
                latest = new Sample(robot.getUuidAsString(), robot.getX(), robot.getY(), robot.getZ(),
                    robot.physicsSteps(), robot.policySteps(), robot.uprightCosine(), robot.nativeSnapshot().length,
                    robot.controllerState().toString());
            } catch (Exception failure) { serverFailure = failure.toString(); }
        });
    }

    private static RobotEntity clientRobot(MinecraftClient client) {
        var robots = client.world.getEntitiesByClass(RobotEntity.class, client.player.getBoundingBox().expand(128), r -> r.robotId().equals("t2"));
        if (robots.size() != 1) throw new IllegalStateException("Expected one synchronized client robot, got " + robots.size());
        return robots.getFirst();
    }
    private static void command(MinecraftClient client, String text) { client.player.networkHandler.sendChatCommand(text); }
    private Path receiptPath(MinecraftClient client) { return client.runDirectory.toPath().resolve("client-smoke-"+mode+".json"); }
    private JsonObject receipt(Sample sample) {
        JsonObject result = new JsonObject();
        result.addProperty("status", "passed"); result.addProperty("mode", mode); result.addProperty("uuid", sample.uuid);
        result.addProperty("x", sample.x); result.addProperty("y", sample.y); result.addProperty("z", sample.z);
        result.addProperty("physicsSteps", sample.physicsSteps); result.addProperty("policySteps", sample.policySteps);
        result.addProperty("uprightCosine", sample.upright); result.addProperty("nativeSnapshotBytes", sample.nativeBytes);
        result.addProperty("controller", sample.controller);
        result.addProperty("appearance", "silver_graphite_v3_continuous");
        return result;
    }
    private void capture(MinecraftClient client) throws IOException {
        Path screenshot = client.runDirectory.toPath().resolve("screenshots/mujobots-"+mode+".png");
        Files.deleteIfExists(screenshot);
        ScreenshotRecorder.saveScreenshot(client.runDirectory, "mujobots-"+mode+".png", client.getFramebuffer(),
            message -> client.execute(() -> {
                try {
                    if (!Files.isRegularFile(screenshot) || Files.size(screenshot) == 0) throw new IOException("Screenshot missing: "+message.getString());
                    screenshotSaved = true;
                } catch (IOException failure) { screenshotFailure = failure; }
            }));
    }
}
