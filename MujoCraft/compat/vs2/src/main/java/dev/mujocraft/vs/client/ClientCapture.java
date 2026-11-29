package dev.mujocraft.vs.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mujocraft.vs.DemoScenes;
import dev.mujocraft.vs.MujoCraftVs;
import dev.mujocraft.vs.ProbeDisplays;
import dev.mujocraft.vs.VsContactAttachment;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.entity.Entity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;
import org.valkyrienskies.core.api.ships.LoadedServerShip;
import org.valkyrienskies.mod.common.VSGameUtilsKt;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.function.Function;

/** Explicitly enabled (-Dmujocraft.vs.clientCapture) scripted demo verification in the real client. */
final class ClientCapture {
    private final JsonObject receipt = new JsonObject();
    private final JsonArray screenshots = new JsonArray();
    private boolean initialized, finished;
    private int t, pendingShots;
    private FrameProbe probe;
    private Vec3d sledBefore, bodyBefore;
    private String bodyHitbox;
    private long sledShip = -1;
    private int impactTick = -1;
    private double sledPeakSpeed, seesawMin = Double.MAX_VALUE, seesawMax = -Double.MAX_VALUE;

    void beforeWorld(MinecraftClient client) {
        if (initialized) return;
        initialized = true;
        client.options.pauseOnLostFocus = false;
        // Render into the real framebuffer without taking the user's keyboard/mouse focus.
        GLFW.glfwHideWindow(client.getWindow().getHandle());
        client.options.hudHidden = true;
        WorldRenderEvents.END.register(context -> { if (probe != null) probe.frame(client, context.tickDelta()); });
    }

    void tick(MinecraftClient client) {
        if (finished) return;
        try {
            // Timeline in server ticks since the demo command (the integrated server can lag the client,
            // e.g. while generating a new world). Every step fires exactly once, in order.
            int serverAge = DemoScenes.sites().stream().mapToInt(site -> site.age).max().orElse(0);
            while (t < serverAge && !finished) step(client, ++t);
        }
        catch (Exception failure) {
            MujoCraftVs.LOGGER.error("Client capture failed at t={}", t, failure);
            receipt.addProperty("status", "failed");
            receipt.addProperty("error", failure.toString());
            finish(client);
        }
    }

    private void step(MinecraftClient client, int t) throws IOException {
        if (t == 5) command(client, "item replace entity @s weapon.mainhand with mujocraft_vs:physics_hammer");
        if (t == 60) look(client, new Vec3d(0.5, -47, 16), new Vec3d(0, -57, -12));
        if (t == 70) shot(client, "01-overview-bodies-placed");
        // Display smoothness A/B/C on a block riding the 16 RPM turntable (same camera, 3 s each).
        if (t == 100) look(client, new Vec3d(-9.5, -54.5, -5.5), new Vec3d(-13.5, -57.8, -11.5));
        if (t == 125 || t == 195 || t == 265) startProbe(client);
        if (t == 185) endProbe(client, "displayInterpolated2Ticks", 0);
        if (t == 255) endProbe(client, "displaySnapping", 1);
        if (t == 325) endProbe(client, "displayInterpolated1Tick", ProbeDisplays.interpolationTicksDefault());
        if (t == 330) shot(client, "02-turntable-16rpm");
        if (t == 370) look(client, new Vec3d(17.5, -56.5, -2.5), new Vec3d(15.5, -59.5, -11.5));
        if (t == 385) { sledBefore = sledPosition(client); shot(client, "03-sled-before-impact"); }
        if (t > 385 && t < 460) {
            double[] v = sledVelocity(client);
            double speed = Math.hypot(v[0], v[2]);
            if (speed > 0.2 && impactTick < 0) { impactTick = t; shot(client, "04-crate-hits-sled"); }
            sledPeakSpeed = Math.max(sledPeakSpeed, speed);
        }
        if (t >= 470 && t <= 540) {
            double tilt = seesawTilt(client);
            seesawMin = Math.min(seesawMin, tilt);
            seesawMax = Math.max(seesawMax, tilt);
        }
        if (t == 460) {
            Vec3d after = sledPosition(client);
            JsonObject sled = new JsonObject();
            sled.addProperty("shipId", sledShip);
            sled.addProperty("displacementMetres", after.distanceTo(sledBefore));
            sled.addProperty("displacementX", after.x - sledBefore.x);
            sled.addProperty("peakHorizontalSpeedAfterImpact", sledPeakSpeed);
            sled.addProperty("impactDetectedAtCaptureTick", impactTick);
            if (impactTick < 0) throw new IllegalStateException("MuJoCo crate did not set the sled ship moving");
            receipt.add("sledPushedByMuJoCoCrate", sled);
            shot(client, "05-sled-after-impact");
        }
        if (t == 480) look(client, new Vec3d(0.5, -53.5, -3.5), new Vec3d(0.5, -55.8, -14));
        if (t == 492) shot(client, "06-seesaw-tilt-a");
        if (t == 520) shot(client, "07-seesaw-tilt-b");
        if (t == 540) look(client, new Vec3d(-13.5, -51.5, 1.5), new Vec3d(-13.5, -58.5, -11.5));
        if (t == 555) shot(client, "08-turntable-32rpm");
        if (t == 570) aimAtBody(client);
        if (t == 576) hammerBody(client);
        if (t == 579) shot(client, "09-hammer-hits-body");
        if (t == 592) recordBodyAfterHammer(client);
        if (t == 600) look(client, sledPosition(client).add(-4.2, -0.5, 0.5), sledPosition(client).add(0, 0.1, 0.5));
        if (t == 606) hammerShip(client);
        if (t == 609) recordShipAfterHammer(client);
        if (t == 614) shot(client, "10-hammer-hits-sled");
        if (t == 640) {
            JsonObject seesaw = new JsonObject();
            seesaw.addProperty("minTiltDegrees", Math.toDegrees(seesawMin));
            seesaw.addProperty("maxTiltDegrees", Math.toDegrees(seesawMax));
            receipt.add("seesawRockingDuring3_5s", seesaw);
            summarize(client);
            receipt.addProperty("status", "passed");
        }
        if (t >= 640 && pendingShots == 0) finish(client);
        if (t > 1000) throw new IOException("Screenshots did not finish saving");
    }

    private void startProbe(MinecraftClient client) {
        DemoScenes.Site turntable = site(DemoScenes.Kind.TURNTABLE);
        // Body 1 was placed 1.4 m from the axis: at 16 RPM it rides on the deck (a = 4 m/s^2 < mu g).
        VsContactAttachment.Body body = server(client, world -> attachment(world, turntable.shipId).body(1));
        probe = new FrameProbe(UUID.fromString(body.displayUuid), turntable.shipId, body.halfExtent);
    }

    /** Store the window's statistics and switch the server's display mode for the next window. */
    private void endProbe(MinecraftClient client, String key, int nextInterpolationTicks) {
        JsonObject summary = probe.summary();
        summary.addProperty("interpolationTicks", ProbeDisplays.interpolate ? ProbeDisplays.interpolationTicks : 0);
        receipt.add(key, summary);
        probe = null;
        command(client, "mujocraft_vs interpolation " + nextInterpolationTicks);
    }

    private void aimAtBody(MinecraftClient client) {
        DemoScenes.Site turntable = site(DemoScenes.Kind.TURNTABLE);
        // Prefer a body that was flung off and now rests on the ground (easy to see it fly again).
        Object[] chosen = server(client, world -> {
            VsContactAttachment a = attachment(world, turntable.shipId);
            int best = 0;
            for (int i = 0; i < a.bodies.size(); i++) {
                if (ProbeDisplays.center(a, a.body(i)).y < ProbeDisplays.center(a, a.body(best)).y) best = i;
            }
            return new Object[] {a.body(best).hitboxUuid, ProbeDisplays.center(a, a.body(best))};
        });
        bodyHitbox = (String) chosen[0];
        bodyBefore = (Vec3d) chosen[1];
        Vec3d eye = bodyBefore.add(0, 1.0, 3.0);
        look(client, eye.subtract(0, client.player.getStandingEyeHeight(), 0), bodyBefore);
    }

    private void hammerBody(MinecraftClient client) {
        for (Entity entity : client.world.getEntities()) {
            if (entity.getUuidAsString().equals(bodyHitbox)) {
                // The real client attack path: packet -> server -> Fabric AttackEntityCallback -> hammer.
                client.interactionManager.attackEntity(client.player, entity);
                client.player.swingHand(net.minecraft.util.Hand.MAIN_HAND);
                return;
            }
        }
        throw new IllegalStateException("Hitbox entity of the chosen MuJoCo body is not on the client");
    }

    private void recordBodyAfterHammer(MinecraftClient client) {
        Vec3d after = server(client, world -> {
            for (LoadedServerShip ship : VSGameUtilsKt.getShipObjectWorld(world).getLoadedShips()) {
                VsContactAttachment a = ship.getAttachment(VsContactAttachment.class);
                if (a == null) continue;
                for (VsContactAttachment.Body b : a.bodies) if (bodyHitbox.equals(b.hitboxUuid)) return ProbeDisplays.center(a, b);
            }
            return null;
        });
        JsonObject hit = new JsonObject();
        hit.addProperty("displacementMetresAfter16Ticks", after.distanceTo(bodyBefore));
        hit.addProperty("before", bodyBefore.toString());
        hit.addProperty("after", after.toString());
        receipt.add("hammerOnMuJoCoBody", hit);
    }

    private double[] shipVelocityBefore;

    private void hammerShip(MinecraftClient client) {
        if (!(client.crosshairTarget instanceof BlockHitResult hit) || hit.getType() != BlockHitResult.Type.BLOCK) {
            throw new IllegalStateException("Sled ship block is not under the crosshair: " + client.crosshairTarget);
        }
        shipVelocityBefore = sledVelocity(client);
        client.interactionManager.attackBlock(hit.getBlockPos(), hit.getSide());
        client.player.swingHand(net.minecraft.util.Hand.MAIN_HAND);
    }

    private void recordShipAfterHammer(MinecraftClient client) {
        double[] after = sledVelocity(client);
        JsonObject hit = new JsonObject();
        hit.addProperty("api", "PhysShip.applyWorldForce(J / delta, hitPoint) for one VS physics frame");
        hit.addProperty("velocityBefore", java.util.Arrays.toString(shipVelocityBefore));
        hit.addProperty("velocityAfter", java.util.Arrays.toString(after));
        double dx = after[0] - shipVelocityBefore[0], dy = after[1] - shipVelocityBefore[1], dz = after[2] - shipVelocityBefore[2];
        hit.addProperty("deltaSpeed", Math.sqrt(dx * dx + dy * dy + dz * dz));
        receipt.add("hammerOnVsShip", hit);
    }

    private void summarize(MinecraftClient client) {
        JsonArray sites = new JsonArray();
        for (DemoScenes.Site site : DemoScenes.sites()) {
            JsonObject entry = server(client, world -> {
                JsonObject s = new JsonObject();
                s.addProperty("scene", site.kind.name());
                s.addProperty("shipId", site.shipId);
                VsContactAttachment a = attachment(world, site.shipId);
                s.addProperty("bodies", a.bodies.size());
                s.addProperty("physicsSteps", a.physicsSteps);
                s.addProperty("simulationSeconds", a.simulationSeconds);
                s.addProperty("failure", String.valueOf(a.failure));
                if (a.failure != null) throw new IllegalStateException("Contact scene failed: " + a.failure);
                return s;
            });
            sites.add(entry);
        }
        receipt.add("scenes", sites);
        receipt.add("screenshots", screenshots);
    }

    private Vec3d sledPosition(MinecraftClient client) {
        DemoScenes.Site sled = site(DemoScenes.Kind.SLED);
        sledShip = sled.shipId;
        return server(client, world -> {
            var p = ship(world, sled.shipId).getTransform().getPositionInWorld();
            return new Vec3d(p.x(), p.y(), p.z());
        });
    }

    /** Deck roll (rad) of the seesaw ship: elevation of its local X axis. */
    private double seesawTilt(MinecraftClient client) {
        long id = site(DemoScenes.Kind.SEESAW).shipId;
        return server(client, world -> {
            var axis = ship(world, id).getTransform().getShipToWorldRotation().transform(new org.joml.Vector3d(1, 0, 0));
            return Math.asin(Math.max(-1, Math.min(1, axis.y)));
        });
    }

    private double[] sledVelocity(MinecraftClient client) {
        long id = site(DemoScenes.Kind.SLED).shipId;
        return server(client, world -> { var v = ship(world, id).getVelocity(); return new double[] {v.x(), v.y(), v.z()}; });
    }

    private static DemoScenes.Site site(DemoScenes.Kind kind) {
        return DemoScenes.sites().stream().filter(s -> s.kind == kind && s.shipId >= 0).findFirst()
            .orElseThrow(() -> new IllegalStateException("Demo scene not ready: " + kind));
    }

    private static LoadedServerShip ship(ServerWorld world, long id) {
        LoadedServerShip ship = VSGameUtilsKt.getShipObjectWorld(world).getLoadedShips().getById(id);
        if (ship == null) throw new IllegalStateException("VS ship not loaded: " + id);
        return ship;
    }

    private static VsContactAttachment attachment(ServerWorld world, long id) {
        VsContactAttachment a = ship(world, id).getAttachment(VsContactAttachment.class);
        if (a == null) throw new IllegalStateException("No MuJoCo scene on ship " + id);
        return a;
    }

    /** Read server state on the integrated server thread. */
    private static <T> T server(MinecraftClient client, Function<ServerWorld, T> query) {
        return client.getServer().submit(() -> query.apply(client.getServer().getOverworld())).join();
    }

    private static void command(MinecraftClient client, String command) { client.player.networkHandler.sendChatCommand(command); }

    private static void look(MinecraftClient client, Vec3d feet, Vec3d target) {
        client.player.getAbilities().flying = true;
        client.player.sendAbilitiesUpdate();
        Vec3d eye = feet.add(0, client.player.getStandingEyeHeight(), 0);
        Vec3d d = target.subtract(eye);
        float yaw = (float) Math.toDegrees(Math.atan2(-d.x, d.z));
        float pitch = (float) -Math.toDegrees(Math.atan2(d.y, Math.hypot(d.x, d.z)));
        command(client, String.format(java.util.Locale.ROOT, "tp @s %.3f %.3f %.3f %.2f %.2f", feet.x, feet.y, feet.z, yaw, pitch));
    }

    private void shot(MinecraftClient client, String name) throws IOException {
        String file = name + ".png";
        Path path = client.runDirectory.toPath().resolve("screenshots").resolve(file);
        Files.deleteIfExists(path);
        client.getToastManager().clear();
        pendingShots++;
        ScreenshotRecorder.saveScreenshot(client.runDirectory, file, client.getFramebuffer(), text -> client.execute(() -> pendingShots--));
        screenshots.add(file);
    }

    private void finish(MinecraftClient client) {
        finished = true;
        client.options.hudHidden = false;
        try { Files.writeString(client.runDirectory.toPath().resolve("client-capture.json"), receipt.toString()); }
        catch (IOException failure) { MujoCraftVs.LOGGER.error("Cannot write client capture receipt", failure); }
        MujoCraftVs.LOGGER.info("Client capture finished: {}", receipt);
        client.scheduleStop();
    }
}
