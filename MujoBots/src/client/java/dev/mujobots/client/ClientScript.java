package dev.mujobots.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mujobots.script.StepScheduler;
import dev.mujobots.script.InputSteps;
import dev.mujobots.client.mixin.KeyBindingAccessor;
import dev.mujobots.client.mixin.MouseAccessor;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.util.WorldSavePath;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Opt-in scripted client for acceptance screenshots and video shots.
 * Enabled only with {@code -Dmujobots.clientScript=<steps.json>}; it refuses to
 * act unless the loaded save folder equals the script's {@code "world"} field.
 *
 * <pre>{"world": "Exhibit Verification", "steps": [
 *   {"tick": 5,  "command": "time set noon"},
 *   {"tick": 20, "camera": [x, y, z, yaw, pitch]},
 *   {"tick": 60, "screenshot": "gallery.png"},
 *   {"tick": 70, "follow": {"entity": "mujobots:football", "offset": [0, 6, 10], "seconds": 20}},
 *   {"tick": 80, "exit": true}]}</pre>
 */
public final class ClientScript {
    private static final Logger LOGGER = LoggerFactory.getLogger("MujoBots/ClientScript");
    private static ClientScript active;
    private final Path script;
    private final String world;
    private final StepScheduler<JsonObject> steps;
    private final boolean hasInput;
    private final int observeEvery;
    private final JsonArray observations = new JsonArray();
    private final JsonArray stateKeyEvents = new JsonArray();
    private final JsonArray frameProbes = new JsonArray();
    private final List<Long> frameIntervals = new ArrayList<>();
    private String probeLabel;
    private int probeEnd;
    private long previousFrame;
    private JsonObject latestObservation;
    private JsonObject stateKey;
    private int stateKeyArmed;
    private long stateKeySince = -1;
    private final List<Path> queuedScreenshots = new ArrayList<>();
    private final List<String> screenshots = new ArrayList<>();
    private final List<String> errors = new ArrayList<>();
    private boolean started, finished, hud;
    private int waiting, tick, pendingShots;
    private final InputSteps.HeldKeys heldKeys = new InputSteps.HeldKeys();
    private InputSteps.Look look;
    private InputSteps.Angles previousLook;
    private int lookStartTick;

    private ClientScript(Path script) throws IOException {
        this.script = script;
        JsonObject root = JsonParser.parseString(Files.readString(script, StandardCharsets.UTF_8)).getAsJsonObject();
        world = root.get("world").getAsString();
        List<JsonObject> ordered = new ArrayList<>();
        for (var step : root.getAsJsonArray("steps")) ordered.add(step.getAsJsonObject());
        hasInput = ordered.stream().anyMatch(step -> step.has("key") || step.has("look")
            || step.has("keyWhen") || step.has("pointer") || step.has("screenKey") || step.has("screenText"));
        observeEvery = root.has("observeEvery") ? Math.max(1, root.get("observeEvery").getAsInt()) : 0;
        steps = new StepScheduler<>(ordered, step -> step.get("tick").getAsInt());
        hud = root.has("hud") && root.get("hud").getAsBoolean();
    }

    static void install(String path) {
        try {
            ClientScript runner = new ClientScript(Path.of(path).toAbsolutePath());
            active = runner;
            ClientTickEvents.END_CLIENT_TICK.register(runner::tick);
        } catch (IOException | RuntimeException failure) {
            LOGGER.error("Cannot read client script {}", path, failure);
        }
    }

    /** Backing query for the public client API; camera-only scripts do not acquire input focus. */
    public static boolean inputActive() {
        ClientScript runner = active;
        return runner != null && runner.started && !runner.finished && runner.hasInput;
    }

    /** Called once per completed frame by MinecraftClientMixin, before the final blit. */
    public static void captureFrame(MinecraftClient client) {
        ClientScript runner = active;
        if (runner == null || !runner.started || runner.finished || client.world == null || client.skipGameRender) return;
        try {
            runner.measureFrame();
            runner.afterFrame(client, client.getRenderTickCounter().getTickDelta(true));
        } catch (IOException | RuntimeException failure) {
            runner.errors.add(failure.toString());
            LOGGER.error("Client script capture failed", failure);
            runner.finish(client, "failed");
        }
    }

    private void measureFrame() {
        if (probeLabel == null) return;
        long now = System.nanoTime();
        if (previousFrame != 0) frameIntervals.add(now - previousFrame);
        previousFrame = now;
        if (tick < probeEnd) return;
        if (frameIntervals.isEmpty()) throw new IllegalStateException("No frames measured for " + probeLabel);
        long elapsed = frameIntervals.stream().mapToLong(Long::longValue).sum();
        frameIntervals.sort(Long::compareTo);
        var sample = new JsonObject();
        sample.addProperty("label", probeLabel);
        sample.addProperty("frames", frameIntervals.size());
        sample.addProperty("fps", 1e9 * frameIntervals.size() / elapsed);
        sample.addProperty("p95Ms", frameIntervals.get((int) Math.ceil(.95 * frameIntervals.size()) - 1) / 1e6);
        sample.addProperty("maxMs", frameIntervals.getLast() / 1e6);
        frameProbes.add(sample);
        frameIntervals.clear();
        probeLabel = null;
        previousFrame = 0;
    }

    private void tick(MinecraftClient client) {
        if (finished) return;
        try {
            if (client.world == null || client.player == null || client.getServer() == null) {
                if (started) throw new IllegalStateException("Script world disconnected");
                client.options.pauseOnLostFocus = false;
                if (++waiting > 2400) throw new IllegalStateException("Script save did not load");
                return;
            }
            if (!started) {
                Path expected = client.runDirectory.toPath().resolve("saves").resolve(world).toAbsolutePath().normalize();
                Path actual = client.getServer().getSavePath(WorldSavePath.ROOT).toAbsolutePath().normalize();
                if (!expected.equals(actual)) throw new IllegalStateException("Refusing script actions in " + actual);
                client.setScreen(null);
                client.options.hudHidden = !hud;
                started = true;
            }
            // Several client ticks can precede one render. A requested view must
            // render before a later step is allowed to replace its camera.
            if (!queuedScreenshots.isEmpty()) return;
            tick++;
            if (observeEvery > 0 && tick % observeEvery == 0 && !steps.finished()) observe(client, tick);
            JsonObject step;
            while ((step = steps.poll(tick)) != null) {
                run(client, step);
                if (!queuedScreenshots.isEmpty()) break;
            }
            advanceLook(client);
            advanceStateKey(client);
            CinematicCamera.tickFollow();
            if (CinematicCamera.active()) {
                if (dev.mujobots.api.client.RobotViewHooks.playerCameraActive())
                    throw new IllegalStateException("Release player control before using a cinematic path; use film duration to capture the pilot view");
                // keep the player (chunk loading, entity tracking) with the camera
                var pose = CinematicCamera.pose(0);
                if (pose != null) followPose(client, pose);
            }
            if (steps.finished() && queuedScreenshots.isEmpty() && pendingShots == 0 && !CinematicCamera.active() && film == null && look == null && stateKey == null)
                finish(client, "passed");
        } catch (IOException | RuntimeException failure) {
            errors.add(failure.toString());
            LOGGER.error("Client script failed", failure);
            finish(client, "failed");
        }
    }

    private void run(MinecraftClient client, JsonObject step) throws IOException {
        if (step.has("command")) command(client, step.get("command").getAsString());
        if (step.has("camera")) {
            look = null;
            if (CinematicCamera.active()) endPath(client);
            JsonArray c = step.getAsJsonArray("camera");
            double x = c.get(0).getAsDouble(), y = c.get(1).getAsDouble(), z = c.get(2).getAsDouble();
            double yaw, pitch;
            if (step.has("lookAt")) {
                // Feet position given; aim from the eye to the target point.
                JsonArray t = step.getAsJsonArray("lookAt");
                double dx = t.get(0).getAsDouble() - x, dy = t.get(1).getAsDouble() - (y + client.player.getStandingEyeHeight()),
                    dz = t.get(2).getAsDouble() - z;
                yaw = Math.toDegrees(Math.atan2(-dx, dz));
                pitch = -Math.toDegrees(Math.atan2(dy, Math.hypot(dx, dz)));
            } else {
                yaw = c.get(3).getAsDouble();
                pitch = c.get(4).getAsDouble();
            }
            client.player.refreshPositionAndAngles(x, y, z, (float) yaw, (float) pitch);
            command(client, String.format(java.util.Locale.ROOT, "tp @s %f %f %f %f %f", x, y, z, yaw, pitch));
        }
        if (step.has("hud")) client.options.hudHidden = !step.get("hud").getAsBoolean();
        if (step.has("fly")) { client.player.getAbilities().flying = step.get("fly").getAsBoolean(); client.player.sendAbilitiesUpdate(); }
        if (step.has("sneak")) client.player.setSneaking(step.get("sneak").getAsBoolean());
        if (step.has("key")) heldKeys.apply(InputSteps.Key.parse(step), (key, down) -> key(client, key, down));
        if (step.has("pointer")) {
            if (client.currentScreen == null) throw new IllegalStateException("Pointer input requires an open game screen");
            var point = step.getAsJsonObject("pointer");
            double x = point.get("x").getAsDouble(), y = point.get("y").getAsDouble();
            if (!Double.isFinite(x) || !Double.isFinite(y) || x < 0 || x > 1 || y < 0 || y > 1)
                throw new IllegalArgumentException("Pointer coordinates must be fractions within the game window");
            ((MouseAccessor) client.mouse).mujobots$cursor(client.getWindow().getHandle(),
                x * client.getWindow().getWidth(), y * client.getWindow().getHeight());
        }
        if (step.has("screenKey")) {
            if (client.currentScreen == null) throw new IllegalStateException("Screen key requires an open game screen");
            int code = net.minecraft.client.util.InputUtil.fromTranslationKey(step.get("screenKey").getAsString()).getCode();
            var screen = client.currentScreen;
            screen.keyPressed(code, 0, 0);
            screen.keyReleased(code, 0, 0);
        }
        if (step.has("screenText")) {
            if (client.currentScreen == null) throw new IllegalStateException("Screen text requires an open game screen");
            for (char character : step.get("screenText").getAsString().toCharArray()) client.currentScreen.charTyped(character, 0);
        }
        if (step.has("keyWhen")) {
            if (observeEvery == 0 || stateKey != null)
                throw new IllegalStateException("A state key requires observations and no other pending state key");
            stateKey = step.getAsJsonObject("keyWhen");
            stateKeyArmed = tick;
            stateKeySince = -1;
        }
        if (step.has("path")) { look = null; startPath(step.getAsJsonArray("path")); }
        if (step.has("follow")) { look = null; startFollow(client, step.getAsJsonObject("follow")); }
        if (step.has("look")) {
            if (CinematicCamera.active()) throw new IllegalStateException("Player look cannot run during a camera path");
            previousLook = new InputSteps.Angles(client.player.getYaw(), client.player.getPitch());
            look = InputSteps.Look.parse(step.get("look"), previousLook);
            lookStartTick = tick;
        }
        if (step.has("film")) startFilm(client, step.getAsJsonObject("film"));
        if (step.has("frameProbe")) {
            var probe = step.getAsJsonObject("frameProbe");
            int duration = probe.get("ticks").getAsInt();
            if (probeLabel != null || duration < 2 || duration > 1200) {
                throw new IllegalArgumentException("Invalid or overlapping frame probe");
            }
            probeLabel = probe.get("label").getAsString();
            probeEnd = tick + duration;
        }
        if (step.has("use")) client.interactionManager.interactItem(client.player, net.minecraft.util.Hand.MAIN_HAND);
        if (step.has("attack")) {
            // Same path as a left click: the crosshair entity through the interaction manager.
            if (client.crosshairTarget instanceof net.minecraft.util.hit.EntityHitResult hit) {
                client.interactionManager.attackEntity(client.player, hit.getEntity());
                client.player.swingHand(net.minecraft.util.Hand.MAIN_HAND);
            } else errors.add("attack at tick " + tick + ": no entity under the crosshair (" + client.crosshairTarget + ")");
        }
        if (step.has("screenshot")) screenshot(client, step.get("screenshot").getAsString());
        if (step.has("exit")) { look = null; steps.stop(); }
    }

    private static void key(MinecraftClient client, String translation, boolean down) {
        var binding = java.util.Arrays.stream(client.options.allKeys).filter(k -> k.getTranslationKey().equals(translation))
            .findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown KeyBinding " + translation));
        var bound = net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper.getBoundKeyOf(binding);
        if (bound.getCategory() == net.minecraft.client.util.InputUtil.Type.MOUSE) {
            // Mouse mods often intercept this callback before it reaches KeyBinding (e.g. ground targeting).
            ((MouseAccessor) client.mouse).mujobots$button(client.getWindow().getHandle(), bound.getCode(),
                down ? org.lwjgl.glfw.GLFW.GLFW_PRESS : org.lwjgl.glfw.GLFW.GLFW_RELEASE, 0);
        } else {
            var presses = (KeyBindingAccessor) binding;
            // Scripted holds have explicit up/down semantics even for toggle sprint/sneak.
            // StickyKeyBinding ignores setPressed(false), so release the base binding state.
            if (down) { if (!binding.isPressed()) binding.setPressed(true); }
            else presses.mujobots$pressed(false);
            if (down) {
                // onKeyPressed increments this exact counter. Address the requested binding directly,
                // including unbound bindings and several bindings sharing the same physical key.
                presses.mujobots$presses(presses.mujobots$presses() + 1);
            }
        }
    }

    private void advanceLook(MinecraftClient client) {
        if (look == null) return;
        double elapsed = (tick - lookStartTick) / 20.0;
        var angles = look.sample(elapsed);
        double yaw = InputSteps.wrap(angles.yaw() - previousLook.yaw()), pitch = angles.pitch() - previousLook.pitch();
        var mouse = (MouseAccessor) client.mouse;
        double sensitivity = client.options.getMouseSensitivity().getValue() * (double) .6f + (double) .2f;
        double scale = sensitivity * sensitivity * sensitivity * 8 * .15;
        if (client.options.getPerspective().isFirstPerson() && client.player.isUsingSpyglass()) scale /= 8;
        boolean smooth = client.options.smoothCameraEnabled;
        try {
            // Keyframes supply their own easing. Vanilla sensitivity/inversion is converted back
            // to raw input; installed Mouse hooks still receive normal pointer deltas.
            client.options.smoothCameraEnabled = false;
            mouse.mujobots$deltaX(mouse.mujobots$deltaX() + yaw / scale);
            mouse.mujobots$deltaY(mouse.mujobots$deltaY() + pitch / scale * (client.options.getInvertYMouse().getValue() ? -1 : 1));
            mouse.mujobots$update(.05);
        } finally {
            mouse.mujobots$deltaX(0); mouse.mujobots$deltaY(0);
            client.options.smoothCameraEnabled = smooth;
        }
        previousLook = angles;
        if (elapsed >= look.duration()) look = null;
    }

    private void advanceStateKey(MinecraftClient client) {
        if (stateKey == null) return;
        int timeout = stateKey.has("timeoutTicks") ? stateKey.get("timeoutTicks").getAsInt() : 600;
        if (tick - stateKeyArmed > timeout) throw new IllegalStateException("State key timed out: " + stateKey);
        if (latestObservation == null) return;
        String robot = stateKey.get("robot").getAsString(), recovery = stateKey.get("recovery").getAsString();
        boolean matches = false;
        for (var value : latestObservation.getAsJsonArray("entities")) {
            var entity = value.getAsJsonObject();
            if (entity.has("robot") && robot.equals(entity.get("robot").getAsString())
                && recovery.equals(entity.get("recovery").getAsString())
                && (!stateKey.has("maximumUpright")
                    || entity.get("upright").getAsDouble() <= stateKey.get("maximumUpright").getAsDouble())
                && (!stateKey.has("maximumSpeed")
                    || Math.hypot(entity.get("vx").getAsDouble(), entity.get("vy").getAsDouble())
                        <= stateKey.get("maximumSpeed").getAsDouble())) matches = true;
        }
        if (!matches) { stateKeySince = -1; return; }
        if (stateKeySince < 0) stateKeySince = latestObservation.get("worldTick").getAsLong();
        int delay = stateKey.has("delayTicks") ? stateKey.get("delayTicks").getAsInt() : 0;
        if (client.world.getTime() - stateKeySince < delay) return;
        String binding = stateKey.get("key").getAsString();
        key(client, binding, true);
        key(client, binding, false);
        var event = stateKey.deepCopy();
        event.addProperty("conditionWorldTick", stateKeySince);
        event.addProperty("pressedWorldTick", client.world.getTime());
        event.addProperty("pressedScriptTick", tick);
        stateKeyEvents.add(event);
        stateKey = null;
    }

    // ------------------------------------------------------------ cinematic path + film
    private Film film;
    private record Film(Path directory, double fps, int tickRate, double duration, double startTicks) {}
    private int filmIndex, filmFrames, filmDuplicates;
    private final java.util.concurrent.ExecutorService writer = java.util.concurrent.Executors.newSingleThreadExecutor();

    private static void startPath(JsonArray keys) {
        List<CinematicCamera.Key> path = new ArrayList<>();
        for (var element : keys) {
            JsonObject key = element.getAsJsonObject();
            JsonArray p = key.getAsJsonArray("pos"), l = key.getAsJsonArray("lookAt");
            path.add(new CinematicCamera.Key(key.get("t").getAsDouble(),
                new net.minecraft.util.math.Vec3d(p.get(0).getAsDouble(), p.get(1).getAsDouble(), p.get(2).getAsDouble()),
                new net.minecraft.util.math.Vec3d(l.get(0).getAsDouble(), l.get(1).getAsDouble(), l.get(2).getAsDouble())));
        }
        CinematicCamera.start(path);
    }

    /**
     * {"follow": {"entity": "mujobots:football", "offset": [0, 6, 10], "aim": [0, 0.3, 0],
     *  "lag": 0.6, "seconds": 20}}: follow the nearest entity of that type to the player.
     */
    private static void startFollow(MinecraftClient client, JsonObject spec) {
        var type = net.minecraft.registry.Registries.ENTITY_TYPE.get(
            net.minecraft.util.Identifier.of(spec.get("entity").getAsString()));
        int[] id = {-1};
        java.util.function.Supplier<net.minecraft.util.math.Vec3d> source = () -> {
            var world = client.world;
            if (world == null) return null;
            var tracked = id[0] < 0 ? null : world.getEntityById(id[0]);
            if (tracked == null || tracked.isRemoved() || tracked.getType() != type) {
                tracked = null;
                double best = Double.MAX_VALUE;
                for (var entity : world.getEntities()) {
                    if (entity.getType() != type) continue;
                    double d = entity.squaredDistanceTo(client.player);
                    if (d < best) { best = d; tracked = entity; }
                }
                if (tracked == null) return null;
                id[0] = tracked.getId();
            }
            return tracked.getPos();
        };
        CinematicCamera.startFollow(new CinematicCamera.Follow(source, vector(spec, "offset", 0, 6, 10),
            vector(spec, "aim", 0, .3, 0), spec.has("lag") ? spec.get("lag").getAsDouble() : .6,
            spec.get("seconds").getAsDouble()));
    }

    private static net.minecraft.util.math.Vec3d vector(JsonObject spec, String name, double x, double y, double z) {
        if (!spec.has(name)) return new net.minecraft.util.math.Vec3d(x, y, z);
        JsonArray v = spec.getAsJsonArray(name);
        return new net.minecraft.util.math.Vec3d(v.get(0).getAsDouble(), v.get(1).getAsDouble(), v.get(2).getAsDouble());
    }

    /** Frames at fixed world-time steps; optional `/tick rate` slow-down keeps every frame on time. */
    private void startFilm(MinecraftClient client, JsonObject spec) throws IOException {
        double duration = spec.has("duration") ? spec.get("duration").getAsDouble() : -1;
        if (spec.has("duration") && (!Double.isFinite(duration) || duration <= 0))
            throw new IOException("Film duration must be a positive number of seconds");
        Path directory = client.runDirectory.toPath().resolve("film").resolve(spec.get("name").getAsString());
        if (Files.exists(directory)) try (var files = Files.list(directory)) { for (Path f : files.toList()) Files.delete(f); }
        Files.createDirectories(directory);
        int tickRate = spec.has("tickRate") ? spec.get("tickRate").getAsInt() : 20;
        film = new Film(directory, spec.has("fps") ? spec.get("fps").getAsDouble() : 30, tickRate,
            duration, client.world.getTime() + client.getRenderTickCounter().getTickDelta(true));
        filmIndex = filmFrames = filmDuplicates = 0;
        if (tickRate != 20) command(client, "tick rate " + tickRate);
    }

    private void afterFrame(MinecraftClient client, float tickDelta) throws IOException {
        for (Path path : queuedScreenshots) {
            Files.createDirectories(path.getParent());
            writeImage(client, ScreenshotRecorder.takeScreenshot(client.getFramebuffer()), path, true);
        }
        queuedScreenshots.clear();
        captureFilm(client, tickDelta);
        // Retain the path through its last rendered frame, even when ticks catch
        // up before rendering; this also lets the film duplicate overdue frames.
        if (CinematicCamera.active() && CinematicCamera.elapsed(tickDelta) > CinematicCamera.duration() + .25)
            endPath(client);
    }

    private void captureFilm(MinecraftClient client, float tickDelta) {
        if (film == null) return;
        boolean currentView = film.duration() > 0;
        if (!currentView && !CinematicCamera.active()) return;
        double t = currentView ? (client.world.getTime() + tickDelta - film.startTicks()) / 20.0
            : CinematicCamera.elapsed(tickDelta);
        double duration = currentView ? film.duration() : CinematicCamera.duration();
        if (currentView && t > duration + .25) {
            finishFilm(client);
            return;
        }
        if (t < (double) filmIndex / film.fps()) return;
        net.minecraft.client.texture.NativeImage image = ScreenshotRecorder.takeScreenshot(client.getFramebuffer());
        int copies = 0;
        while (t >= (double) filmIndex / film.fps() && filmIndex / film.fps() <= duration) {
            Path file = film.directory().resolve(String.format(java.util.Locale.ROOT, "%05d.png", filmIndex++));
            copies++;
            if (copies == 1) {
                writeImage(client, image, file, false);
            } else {
                filmDuplicates++;
                Path source = film.directory().resolve(String.format(java.util.Locale.ROOT, "%05d.png", filmIndex - copies));
                pendingShots++;
                writer.submit(() -> {
                    try { Files.copy(source, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING); }
                    catch (IOException failure) { client.execute(() -> errors.add(failure.toString())); }
                    finally { client.execute(() -> pendingShots--); }
                });
            }
        }
        if (copies == 0) image.close();
        filmFrames++;
    }

    private void writeImage(MinecraftClient client, net.minecraft.client.texture.NativeImage image, Path path, boolean screenshot) {
        pendingShots++;
        writer.submit(() -> {
            try {
                image.writeTo(path);
                if (screenshot) client.execute(() -> screenshots.add("screenshots/" +
                    client.runDirectory.toPath().resolve("screenshots").relativize(path)));
            } catch (IOException | RuntimeException failure) {
                client.execute(() -> errors.add(failure.toString()));
            } finally {
                image.close();
                client.execute(() -> pendingShots--);
            }
        });
    }

    private static void followPose(MinecraftClient client, CinematicCamera.Pose pose) {
        if (client.player.hasVehicle()) return;
        var feet = pose.position().subtract(0, client.player.getStandingEyeHeight(), 0);
        client.player.refreshPositionAndAngles(feet.x, feet.y, feet.z, pose.yaw(), pose.pitch());
    }

    private void endPath(MinecraftClient client) {
        var pose = CinematicCamera.pose(0);
        if (pose != null) followPose(client, pose);
        CinematicCamera.stop();
        finishFilm(client);
    }

    private void finishFilm(MinecraftClient client) {
        if (film != null) {
            if (film.tickRate() != 20) command(client, "tick rate 20");
            LOGGER.info("Film {}: {} frames at {} fps, {} rendered captures, {} duplicated (late) frames",
                film.directory().getFileName(), filmIndex, film.fps(), filmFrames, filmDuplicates);
            filmSummary.add(film.directory().getFileName() + ": " + filmIndex + " frames, " + filmDuplicates + " duplicated");
            film = null;
        }
    }

    private final List<String> filmSummary = new ArrayList<>();

    private void screenshot(MinecraftClient client, String name) throws IOException {
        Path path = client.runDirectory.toPath().resolve("screenshots").resolve(name);
        Files.deleteIfExists(path);
        queuedScreenshots.add(path);
    }

    private static void command(MinecraftClient client, String command) {
        var server = client.getServer();
        var player = client.player.getUuid();
        server.execute(() -> server.getCommandManager().executeWithPrefix(
            server.getPlayerManager().getPlayer(player).getCommandSource(), command));
    }

    private void observe(MinecraftClient client, int scriptTick) {
        var world = client.getServer().getWorld(client.world.getRegistryKey());
        var playerId = client.player.getUuid();
        var remoteView=client.currentScreen instanceof RobotRemoteScreen remote?remote.sensorObservation():null;
        var extensions=dev.mujobots.api.client.ScriptedInput.observations(client);
        client.getServer().execute(() -> {
            var row = new JsonObject();
            row.addProperty("scriptTick", scriptTick);
            row.addProperty("worldTick", world.getTime());
            if(remoteView!=null)row.add("remoteView",remoteView);
            if(!extensions.isEmpty())row.add("clientObservations",extensions);
            var player = client.getServer().getPlayerManager().getPlayer(playerId);
            if (player != null) {
                var stack = player.getMainHandStack();
                row.addProperty("mainHand", net.minecraft.registry.Registries.ITEM.getId(stack.getItem()).toString());
                row.addProperty("capsuleRobot", stack.getOrDefault(dev.mujobots.item.RobotItems.ROBOT_ID, ""));
            }
            var entities = new JsonArray();
            for (var entity : world.iterateEntities()) {
                if (!(entity instanceof dev.mujobots.entity.RobotEntity)
                    && !(entity instanceof dev.mujobots.entity.FootballBallEntity)
                    && !(entity instanceof dev.mujobots.drone.DroneEntity)) continue;
                var item = new JsonObject();
                item.addProperty("uuid", entity.getUuidAsString());
                item.addProperty("x", entity.getX());
                item.addProperty("y", entity.getY());
                item.addProperty("z", entity.getZ());
                if (entity instanceof dev.mujobots.entity.RobotEntity robot && robot.packAvailable()) {
                    var state = robot.observation();
                    item.addProperty("robot", robot.robotId());
                    item.addProperty("controlSource", robot.controlSource()==null?"":robot.controlSource().getClass().getSimpleName());
                    item.addProperty("headYaw", state.headYaw());
                    item.addProperty("headPitch", state.headPitch());
                    item.addProperty("ballSkillActive",robot.ballSkillActive());
                    if(robot.controlSource() instanceof dev.mujobots.remote.RobotRemote remote) {
                        var remoteState=remote.snapshot();
                        item.addProperty("remoteResult",remoteState.getString("result"));
                        item.addProperty("remoteConnected",remoteState.getBoolean("connected"));
                    }
                    item.addProperty("upright", state.upright());
                    item.addProperty("yaw", state.yaw());
                    item.addProperty("vx", state.localVx());
                    item.addProperty("vy", state.localVy());
                    item.addProperty("physicsSteps", state.physicsSteps());
                    item.addProperty("recovery", state.recovery().state().name());
                    item.addProperty("recoverySteps", state.recovery().policySteps());
                    item.addProperty("recoveryMessage", state.recovery().message());
                    item.addProperty("passengers", robot.getPassengerList().size());
                } else if (entity instanceof dev.mujobots.entity.FootballBallEntity ball) {
                    item.addProperty("ball", true);
                    item.addProperty("footImpulse", ball.footImpulse());
                    item.addProperty("maximumFootForce", ball.maximumFootForce());
                    item.addProperty("firstFootContactTime", ball.firstFootContactTime());
                    item.addProperty("lastFootContactTime", ball.lastFootContactSolveTime());
                } else if (entity instanceof dev.mujobots.drone.DroneEntity drone) {
                    var state = drone.nativeState();
                    item.addProperty("drone", true);
                    item.addProperty("flightMode", drone.mode().name());
                    item.addProperty("linked", drone.linked());
                    item.addProperty("recording", drone.recording());
                    item.addProperty("bodyRightUp", 2 * (state[4] * state[6] - state[3] * state[5]));
                }
                entities.add(item);
            }
            row.add("entities", entities);
            client.execute(() -> { if (!finished) { observations.add(row); latestObservation = row; } });
        });
    }

    private void finish(MinecraftClient client, String status) {
        heldKeys.releaseAll((key, down) -> key(client, key, down));
        look = null;
        finished = true;
        active = null;
        CinematicCamera.stop();
        writer.shutdown();
        JsonObject out = new JsonObject();
        out.addProperty("status", errors.isEmpty() ? status : "failed");
        out.addProperty("script", script.toString());
        out.addProperty("world", world);
        out.addProperty("ticks", tick);
        JsonArray shots = new JsonArray();
        screenshots.forEach(shots::add);
        out.add("screenshots", shots);
        JsonArray failures = new JsonArray();
        errors.forEach(failures::add);
        out.add("errors", failures);
        JsonArray films = new JsonArray();
        filmSummary.forEach(films::add);
        out.add("films", films);
        out.add("observations", observations);
        out.add("stateKeyEvents", stateKeyEvents);
        if (!frameProbes.isEmpty()) out.add("frameProbes", frameProbes);
        try {
            Files.writeString(client.runDirectory.toPath().resolve("client-script-receipt.json"), out.toString());
        } catch (IOException failure) { LOGGER.error("Cannot write client script receipt", failure); }
        client.scheduleStop();
    }
}
