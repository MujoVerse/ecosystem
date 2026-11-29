package dev.mujocraft.client;

import com.google.gson.*;
import dev.mujocraft.MujoCraft;
import dev.mujocraft.collision.EntityCollisions;
import dev.mujocraft.entity.StructureEntity;
import dev.mujocraft.physics.Frames;
import dev.mujocraft.world.AssemblyService;
import dev.mujocraft.world.PhysicsWorld;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.Perspective;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.passive.PigEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.GameMode;
import org.joml.Vector3f;
import org.lwjgl.glfw.GLFW;

import java.nio.file.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Opt-in rendered acceptance fixture. Refuses all but a dedicated, independently copied world. */
final class EntityCollisionProof {
    private final AtomicInteger tick = new AtomicInteger();
    private final JsonObject checks = new JsonObject();
    private final JsonArray samples = new JsonArray(), frames = new JsonArray();
    private final Path output;
    private boolean initialized, finished, written;
    private long lastFrame;
    private int frame;
    private ServerWorld world;
    private ServerPlayerEntity player;
    private StructureEntity body;
    private PigEntity pig;
    private AutoCloseable driver;
    private Vec3d platformOrigin, frozenPosition;
    private double driveStart = Double.NaN, frozenAngle, cubeStart, pigStart;
    private volatile String screenshot;
    private volatile boolean readyToStop;
    private volatile Vec3d clientVelocity = Vec3d.ZERO;

    private EntityCollisionProof(Path output) { this.output = output; }
    static void install(String path) {
        var proof = new EntityCollisionProof(Path.of(path).toAbsolutePath().normalize());
        ClientTickEvents.END_CLIENT_TICK.register(proof::clientTick);
        ServerTickEvents.END_WORLD_TICK.register(proof::serverTick);
        WorldRenderEvents.END.register(context -> proof.render(MinecraftClient.getInstance()));
    }
    private void clientTick(MinecraftClient client) {
        if (finished) return;
        try {
            if (!initialized) {
                if (client.world == null || client.player == null || client.getServer() == null) return;
                Path expected = client.runDirectory.toPath().resolve("saves/Entity Collision Proof").toAbsolutePath().normalize();
                Path actual = client.getServer().getSavePath(WorldSavePath.ROOT).toAbsolutePath().normalize();
                if (!expected.equals(actual)) throw new IllegalStateException("Refusing entity proof in "+actual);
                if (Files.exists(output.resolve("receipt.json"))) throw new IllegalStateException("Preserving prior proof output");
                Files.createDirectories(output.resolve("frames")); Files.createDirectories(output.resolve("screenshots"));
                client.options.pauseOnLostFocus = false;
                client.options.setPerspective(Perspective.THIRD_PERSON_BACK);
                client.options.hudHidden = true;
                GLFW.glfwHideWindow(client.getWindow().getHandle());
                client.setScreen(null);
                initialized = true;
                client.getServer().execute(() -> {
                    try {
                        world = client.getServer().getOverworld();
                        player = client.getServer().getPlayerManager().getPlayer(client.player.getUuid());
                        setupCube();
                    } catch (Exception failure) { fail(client, failure); }
                });
            }
            int t = tick.get();
            client.options.setPerspective(t < 160 ? Perspective.FIRST_PERSON : Perspective.THIRD_PERSON_BACK);
            clientVelocity = client.player.getVelocity();
            client.options.forwardKey.setPressed((t >= 30 && t < 90) || (t >= 360 && t < 402));
            client.options.jumpKey.setPressed(t >= 275 && t < 279);
            client.options.sneakKey.setPressed(t >= 360 && t < 404);
            if (t >= 115 && t < 160 && body != null) {
                Vec3d target = body.getPos().subtract(client.player.getEyePos());
                client.player.setYaw((float) Math.toDegrees(Math.atan2(-target.x, target.z)));
                client.player.setPitch((float) -Math.toDegrees(Math.atan2(target.y, Math.hypot(target.x,target.z))));
            }
            if (readyToStop && !written) {
                written = true;
                var local = EntityCollisions.get(client.world);
                checks.addProperty("client_received_collision_geometry", local != null && !local.space().isEmpty());
                boolean passed = true;
                for (var check : checks.entrySet()) passed &= check.getValue().getAsBoolean();
                JsonObject receipt = new JsonObject();
                receipt.addProperty("status", passed ? "passed" : "failed");
                receipt.add("checks", checks); receipt.add("samples", samples); receipt.add("frames", frames);
                Files.writeString(output.resolve("receipt.json"), new GsonBuilder().setPrettyPrinting().create().toJson(receipt));
                MujoCraft.LOGGER.info("Entity collision rendered acceptance: {}", checks);
                finished = true;
                client.options.forwardKey.setPressed(false); client.options.sneakKey.setPressed(false); client.options.jumpKey.setPressed(false);
                client.scheduleStop();
            }
        } catch (Exception failure) { fail(client, failure); }
    }
    private void setupCube() {
        for (int x=-12;x<=24;x++) for (int z=-10;z<=12;z++) {
            world.setBlockState(new BlockPos(x,-61,z), (x%5 == 0 || z%5 == 0 ? Blocks.WHITE_CONCRETE : Blocks.STONE).getDefaultState());
            for (int y=-60;y<=-48;y++) world.setBlockState(new BlockPos(x,y,z), Blocks.AIR.getDefaultState());
        }
        world.setTimeOfDay(6000);
        world.getGameRules().get(net.minecraft.world.GameRules.DO_DAYLIGHT_CYCLE).set(false, world.getServer());
        world.getGameRules().get(net.minecraft.world.GameRules.DO_MOB_SPAWNING).set(false, world.getServer());
        player.changeGameMode(GameMode.SURVIVAL); player.getAbilities().invulnerable = true; player.sendAbilitiesUpdate();
        player.networkHandler.requestTeleport(-3.5,-60,.5,-90,35);
        player.setVelocity(Vec3d.ZERO); player.velocityModified = true;
        BlockPos block = new BlockPos(0,-60,0);
        world.setBlockState(block, Blocks.LIME_CONCRETE.getDefaultState());
        body = AssemblyService.assemble(world, block, block);
        cubeStart = body.getX();
        pig = spawnPig(new Vec3d(4,-60,.5));
        pigStart = pig.getX();
        PhysicsWorld.get(world).prepareScene();
    }
    private PigEntity spawnPig(Vec3d position) {
        PigEntity result = EntityType.PIG.create(world);
        if (result == null) throw new IllegalStateException("No fixture mob");
        result.setAiDisabled(true); result.setPosition(position); world.spawnEntity(result); return result;
    }
    private void serverTick(ServerWorld candidate) {
        if (finished || candidate != world || player == null) return;
        try {
            int t = tick.incrementAndGet();
            if (t%5 == 0) {
                JsonObject sample = new JsonObject(); sample.addProperty("tick", t);
                sample.add("player", vector(player.getPos())); sample.addProperty("supported", EntityCollisions.supported(player));
                sample.add("client_velocity",vector(clientVelocity));
                if (body != null) { sample.add("body",vector(body.getPos())); sample.addProperty("body_speed_x",body.physicalVelocity().x); }
                sample.addProperty("scene_builds",PhysicsWorld.get(world).rebuilds());
                if (platformOrigin != null) {
                    Vector3f local = platformLocal(player.getPos());
                    sample.add("platform_local_player",vector(new Vec3d(local.x,local.y,local.z)));
                }
                if (pig != null) sample.add("mob",vector(pig.getPos()));
                samples.add(sample);
            }
            if (t == 85) {
                checks.addProperty("player_pushed_native_body",body.getX() > cubeStart+.025);
                checks.addProperty("player_did_not_walk_through_cube", player.getBoundingBox().maxX <= body.getBoundingBox().maxX+.05);
                screenshot = "01-player-push.png";
            }
            if (t == 115) {
                player.changeGameMode(GameMode.CREATIVE); player.getAbilities().flying = true; player.sendAbilitiesUpdate();
                player.networkHandler.requestTeleport(2,-57,5.5,180,25);
                PhysicsWorld.get(world).impulse(body,new Vec3d(5600,0,0));
                screenshot = "02-cube-before-mob.png";
            }
            if (t == 132) screenshot = "03-native-body-pushing-mob.png";
            if (t == 155) checks.addProperty("native_body_pushed_mob",pig.getX() > pigStart+.2);
            if (t == 160) setupPlatform();
            if (t == 205) screenshot = "04-standing-platform.png";
            if (t == 260) {
                Vector3f relative = platformLocal(player.getPos());
                checks.addProperty("standing_player_kept_local_point",relative.distance(new Vector3f(.8f,.5f,0)) < .22);
                checks.addProperty("standing_player_supported",EntityCollisions.supported(player));
                checks.addProperty("platform_translated_and_lifted",body.getX() > platformOrigin.x+3 && body.getY() > platformOrigin.y+.5);
                screenshot = "05-rotated-raised-platform.png";
            }
            if (t == 285) {
                checks.addProperty("jump_detached_player",!EntityCollisions.supported(player) && player.getY() > body.getY()+.8);
                screenshot = "06-player-jumping.png";
            }
            if (t == 350) {
                frozenPosition = body.getPos();
                var rotation = body.rotation(); frozenAngle = 2*Math.atan2(rotation.y,rotation.w);
                Vector3f edge = new Vector3f(1.8f,.5f,0), direction = new Vector3f(1,0,0);
                rotation.transform(edge); rotation.transform(direction);
                Vec3d target = body.getPos().add(edge.x,edge.y,edge.z);
                player.networkHandler.requestTeleport(target.x,target.y,target.z,
                    (float) Math.toDegrees(Math.atan2(-direction.x,direction.z)),20);
                player.setVelocity(Vec3d.ZERO);
                player.velocityModified = true;
            }
            if (t == 400) {
                Vector3f relative = platformLocal(player.getPos());
                double extent = .3*(Math.abs(Math.cos(frozenAngle))+Math.abs(Math.sin(frozenAngle)));
                checks.addProperty("crouch_stopped_at_rotated_edge",EntityCollisions.supported(player) && relative.x > 2.2 && relative.x < 2.5+extent+.01);
                screenshot = "07-crouching-at-edge.png";
            }
            if (t == 420) {
                checks.addProperty("native_recovery_not_needed",PhysicsWorld.get(world).nativeErrors() == 0);
                if (driver != null) driver.close();
                readyToStop = true;
            }
        } catch (Exception failure) { fail(MinecraftClient.getInstance(),failure); }
    }
    private void setupPlatform() {
        body.discard(); pig.discard();
        BlockPos first = new BlockPos(-2,-59,-2);
        for (int x=0;x<5;x++) for (int z=0;z<5;z++)
            world.setBlockState(first.add(x,0,z), (x == 2 || z == 2 ? Blocks.YELLOW_CONCRETE : Blocks.CYAN_CONCRETE).getDefaultState());
        body = AssemblyService.assemble(world,first,first.add(4,0,4));
        platformOrigin = body.getPos(); frozenPosition = null;
        pig = spawnPig(platformOrigin.add(-.8,.5,.7));
        player.changeGameMode(GameMode.SURVIVAL); player.getAbilities().flying = false; player.getAbilities().invulnerable = true; player.sendAbilitiesUpdate();
        player.networkHandler.requestTeleport(platformOrigin.x+.8,platformOrigin.y+.5,platformOrigin.z,-90,20);
        player.setVelocity(Vec3d.ZERO);
        player.velocityModified = true;
        PhysicsWorld physics = PhysicsWorld.get(world); physics.prepareScene();
        driver = PhysicsWorld.addStepListener((owning,backend,index,time) -> {
            if (owning != world || body == null || body.isRemoved()) return;
            if (Double.isNaN(driveStart)) driveStart = time;
            double elapsed = time-driveStart, angle = frozenPosition == null ? .25*elapsed : frozenAngle;
            Vec3d target = frozenPosition == null ? platformOrigin.add(.8*elapsed,.16*elapsed,0) : frozenPosition;
            double[] p = Frames.toMujoco(target.x-physics.anchor().x,target.y-physics.anchor().y,target.z-physics.anchor().z);
            double[] q = Frames.quaternionToMujoco(Math.cos(angle/2),0,Math.sin(angle/2),0);
            double vx = frozenPosition == null ? .8 : 0, vz = frozenPosition == null ? .16 : 0, spin = frozenPosition == null ? .25 : 0;
            backend.setState(body.bodyName(),new double[]{p[0],p[1],p[2],q[0],q[1],q[2],q[3],vx,0,vz,0,0,spin});
        });
    }
    private Vector3f platformLocal(Vec3d point) {
        Vec3d offset = point.subtract(body.getPos());
        Vector3f local = new Vector3f((float)offset.x,(float)offset.y,(float)offset.z);
        body.rotation().conjugate().transform(local); return local;
    }
    private void render(MinecraftClient client) {
        if (!initialized || finished || client.world == null || tick.get() < 10) return;
        try {
            String capture = screenshot;
            long now = System.nanoTime();
            boolean video = now-lastFrame >= 100_000_000;
            if (!video && capture == null) return;
            try (NativeImage image = ScreenshotRecorder.takeScreenshot(client.getFramebuffer())) {
                if (video) {
                    lastFrame = now;
                    String filename = String.format(java.util.Locale.ROOT,"frame-%05d.png",frame++);
                    image.writeTo(output.resolve("frames").resolve(filename));
                    JsonObject record = new JsonObject(); record.addProperty("file",filename); record.addProperty("tick",tick.get()); record.addProperty("nanos",now);
                    frames.add(record);
                }
                if (capture != null) { image.writeTo(output.resolve("screenshots").resolve(capture)); screenshot = null; }
            }
        } catch (Exception failure) { fail(client,failure); }
    }
    private void fail(MinecraftClient client, Exception failure) {
        if (finished) return;
        finished = true; MujoCraft.LOGGER.error("Entity collision proof failed",failure);
        try {
            Files.createDirectories(output);
            JsonObject result = new JsonObject(); result.addProperty("status","failed"); result.addProperty("error",failure.toString());
            Files.writeString(output.resolve("receipt.json"),result.toString());
        } catch (Exception ignored) { }
        client.execute(client::scheduleStop);
    }
    private static JsonArray vector(Vec3d vector) {
        JsonArray result = new JsonArray(); result.add(vector.x); result.add(vector.y); result.add(vector.z); return result;
    }
}
