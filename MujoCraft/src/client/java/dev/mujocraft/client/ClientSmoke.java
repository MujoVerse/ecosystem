package dev.mujocraft.client;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mujocraft.MujoCraft;
import dev.mujocraft.entity.StructureEntity;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Explicitly enabled development check; refuses every world except the dedicated fixture. */
final class ClientSmoke {
    private final String mode;
    private int startupTicks;
    private int ticks;
    private boolean initialized;
    private boolean checkedWorld;
    private boolean finished;
    private boolean screenshotSaved;
    private IOException screenshotFailure;

    private ClientSmoke(String mode) {
        if (!mode.equals("create") && !mode.equals("reload")) throw new IllegalArgumentException("Unknown client smoke mode");
        this.mode = mode;
    }

    static void install(String mode) {
        ClientSmoke check = new ClientSmoke(mode);
        ClientTickEvents.END_CLIENT_TICK.register(check::tick);
    }

    private void tick(MinecraftClient client) {
        if (finished) return;
        try {
            if (!initialized) {
                client.options.pauseOnLostFocus = false;
                client.getWindow().setTitle("MujoCraft automated verification — " + mode);
                // Draw into the real client's framebuffer without taking input from the user's play window.
                GLFW.glfwHideWindow(client.getWindow().getHandle());
                initialized = true;
            }
            if (client.world == null || client.player == null || client.getServer() == null) {
                if (++startupTicks > 1200) throw new IllegalStateException("Dedicated verification world did not load");
                return;
            }
            if (!checkedWorld) {
                Path expected = client.runDirectory.toPath().resolve("saves/MujoCraft Verification").toAbsolutePath().normalize();
                Path actual = client.getServer().getSavePath(WorldSavePath.ROOT).toAbsolutePath().normalize();
                if (!expected.equals(actual)) throw new IllegalStateException("Refusing smoke actions in a non-fixture world: " + actual);
                checkedWorld = true;
                client.setScreen(null);
            }
            ticks++;
            if (mode.equals("create")) {
                if (ticks == 20) command(client, "tp @s 0.5 -60 5.5 -90 10");
                if (ticks == 25) command(client, "setblock 3 -60 5 minecraft:stone");
                if (ticks == 30) command(client, "mujocraft demo");
                if (ticks == 70) command(client, "mujocraft impulse 0 1000 0");
                if (ticks == 80) command(client, "mujocraft list");
                if (ticks == 85) command(client, "tp @s 0.5 -60 10.5");
            }
            if (ticks >= 100) {
                StructureEntity body = body(client);
                Vec3d target = body.getPos().subtract(client.player.getEyePos());
                client.player.setYaw((float) Math.toDegrees(Math.atan2(-target.x, target.z)));
                client.player.setPitch((float) -Math.toDegrees(Math.atan2(target.y, Math.hypot(target.x, target.z))));
            }
            if (ticks == 110) client.options.hudHidden = true;
            if (ticks == 115) capture(client, body(client));
            if (screenshotFailure != null) throw screenshotFailure;
            if (ticks >= 145 && screenshotSaved) {
                finished = true;
                client.options.hudHidden = false;
                client.scheduleStop();
            }
            if (ticks > 240) throw new IOException("Screenshot save did not complete");
        } catch (Exception failure) {
            finished = true;
            MujoCraft.LOGGER.error("Client smoke failed", failure);
            JsonObject receipt = new JsonObject();
            receipt.addProperty("status", "failed"); receipt.addProperty("error", failure.toString());
            try { Files.writeString(receiptPath(client), receipt.toString()); }
            catch (IOException writeFailure) { MujoCraft.LOGGER.error("Cannot save client smoke failure", writeFailure); }
            client.scheduleStop();
        }
    }

    private static void command(MinecraftClient client, String command) {
        client.player.networkHandler.sendChatCommand(command);
    }

    private static StructureEntity body(MinecraftClient client) {
        var bodies = client.world.getEntitiesByClass(StructureEntity.class, client.player.getBoundingBox().expand(64), ignored -> true);
        if (bodies.size() != 1) throw new IllegalStateException("Expected exactly one synchronized fixture body; got " + bodies.size());
        StructureEntity body = bodies.getFirst();
        if (body.definition() == null || body.definition().cells().size() != 3) {
            throw new IllegalStateException("Client did not receive the complete three-block definition");
        }
        if (!Double.isFinite(body.getX()) || !Double.isFinite(body.getY()) || !Double.isFinite(body.getZ())) {
            throw new IllegalStateException("Client received a non-finite body pose");
        }
        var q = body.rotation();
        if (!Float.isFinite(q.x) || !Float.isFinite(q.y) || !Float.isFinite(q.z) || !Float.isFinite(q.w) || q.lengthSquared() == 0) {
            throw new IllegalStateException("Client received an invalid body rotation");
        }
        return body;
    }

    private Path receiptPath(MinecraftClient client) { return client.runDirectory.toPath().resolve("client-smoke-" + mode + ".json"); }

    private void capture(MinecraftClient client, StructureEntity body) throws IOException {
        if (mode.equals("reload")) {
            JsonObject original = JsonParser.parseString(Files.readString(client.runDirectory.toPath().resolve("client-smoke-create.json"))).getAsJsonObject();
            if (!original.get("uuid").getAsString().equals(body.getUuidAsString())) throw new IllegalStateException("Saved body identity was not restored");
            Vec3d originalPosition = new Vec3d(original.get("x").getAsDouble(), original.get("y").getAsDouble(), original.get("z").getAsDouble());
            if (originalPosition.distanceTo(body.getPos()) > .05) throw new IllegalStateException("Saved resting position was not restored within 5 cm");
            var savedRotation = new org.joml.Quaternionf(original.get("qx").getAsFloat(), original.get("qy").getAsFloat(),
                original.get("qz").getAsFloat(), original.get("qw").getAsFloat()).normalize();
            if (1 - Math.abs(savedRotation.dot(body.rotation().normalize())) > 1e-4) {
                throw new IllegalStateException("Saved resting rotation was not restored");
            }
        }
        JsonObject receipt = new JsonObject();
        receipt.addProperty("status", "passed"); receipt.addProperty("mode", mode);
        receipt.addProperty("uuid", body.getUuidAsString()); receipt.addProperty("blocks", body.definition().cells().size());
        receipt.addProperty("x", body.getX()); receipt.addProperty("y", body.getY()); receipt.addProperty("z", body.getZ());
        receipt.addProperty("rotation", body.rotation().toString());
        var q = body.rotation();
        receipt.addProperty("qx", q.x); receipt.addProperty("qy", q.y); receipt.addProperty("qz", q.z); receipt.addProperty("qw", q.w);
        Path screenshot = client.runDirectory.toPath().resolve("screenshots/mujocraft-" + mode + ".png");
        Files.deleteIfExists(screenshot);
        ScreenshotRecorder.saveScreenshot(client.runDirectory, "mujocraft-" + mode + ".png", client.getFramebuffer(),
            text -> client.execute(() -> {
                if (finished) return;
                try {
                    if (!Files.isRegularFile(screenshot) || Files.size(screenshot) == 0) throw new IOException("Client screenshot was not saved: " + text.getString());
                    Files.writeString(receiptPath(client), receipt.toString());
                    screenshotSaved = true;
                    MujoCraft.LOGGER.info("Client smoke {} passed: {}", mode, receipt);
                } catch (IOException failure) { screenshotFailure = failure; }
            }));
    }
}
