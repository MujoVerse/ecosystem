package dev.minearena.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.minearena.arena.ArenaLayout;
import dev.mujobots.api.PhysicalRobot;
import net.minecraft.entity.Entity;
import dev.minearena.football.FootballTask;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.block.Blocks;
import net.minecraft.block.SlabBlock;
import net.minecraft.block.enums.SlabType;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.text.Text;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

/** Actual-client football acceptance and a separate interactive demo, each in its own save. */
public final class FootballClient {
    private static final Logger LOGGER = LoggerFactory.getLogger("MujoBots Football");
    private static final int MAX_VIDEO_FRAMES = 1100;
    private record Sample(String robotUuid, String ballUuid, String state, double elapsed,
                          Vec3d robot, Vec3d ball, BlockPos center, long physicsSteps,
                          long walkInferences, long shootInferences, boolean shooting,
                          JsonObject task, JsonObject map) {}
    private final String mode;
    private final boolean record = Boolean.getBoolean("mujobots.football.record");
    private final Set<String> requested = new HashSet<>(), saved = new HashSet<>();
    private final JsonArray frames = new JsonArray();
    private volatile Sample latest;
    private volatile String serverFailure;
    private volatile boolean sampleQueued, scanned;
    private int startup, ticks, firstSampleTick = -1, goalTick = -1, frameCount, pendingCaptures;
    private boolean initialized, checkedWorld, startRequested, finished;
    private IOException captureFailure;
    private JsonObject previous;
    private String camera = "overview", demoState = "";
    private double nextFrameTime, videoTime;
    private long reloadInitialPhysicsSteps=-1;

    private FootballClient(String mode) {
        if (!Set.of("verify","reload","demo").contains(mode)) throw new IllegalArgumentException("Unknown football mode: "+mode);
        this.mode = mode;
    }
    public static void install(String mode) { ClientTickEvents.END_CLIENT_TICK.register(new FootballClient(mode)::tick); }

    private void tick(MinecraftClient client) {
        if (finished) return;
        try {
            if (!initialized) {
                client.options.pauseOnLostFocus = false;
                client.getWindow().setTitle("MujoBots RoboCup — "+mode);
                if (!mode.equals("demo") && !Boolean.getBoolean("mujobots.football.show")) GLFW.glfwHideWindow(client.getWindow().getHandle());
                initialized = true;
            }
            if (client.world==null || client.player==null || client.getServer()==null) {
                if (++startup==100) {
                    LOGGER.info("Football startup screen: {}",client.currentScreen==null?"none":client.currentScreen.getClass().getName());
                    ScreenshotRecorder.saveScreenshot(client.runDirectory,"football-startup.png",client.getFramebuffer(),ignored->{});
                }
                if (startup>1800) throw new IllegalStateException("Dedicated football world did not load");
                return;
            }
            if (!checkedWorld) {
                String worldName = mode.equals("demo")?"RoboCup Arena":"RoboCup Football Verification";
                Path expected=client.runDirectory.toPath().resolve("saves").resolve(worldName).toAbsolutePath().normalize();
                Path actual=client.getServer().getSavePath(WorldSavePath.ROOT).toAbsolutePath().normalize();
                if (!expected.equals(actual)) throw new IllegalStateException("Refusing football actions in a different save: "+actual);
                if (mode.equals("reload")) previous=JsonParser.parseString(Files.readString(receiptPath(client,"verify"))).getAsJsonObject();
                client.setScreen(null);
                client.options.hudHidden=!mode.equals("demo");
                command(client,"gamemode spectator");
                command(client,"gamerule sendCommandFeedback false");
                checkedWorld=true;
            }
            ticks++;
            if (ticks%3==0) requestSample(client);
            if (serverFailure!=null) throw new IllegalStateException(serverFailure);
            if (captureFailure!=null) throw captureFailure;
            if (!startRequested && !mode.equals("reload") && ticks>=20 && scanned) {
                startRequested=true;
                if (mode.equals("demo") && latest!=null) command(client,"minearena demo 0 -60 0");
                else command(client,"minearena demo 0 -60 0");
                setCamera(client,"overview",new BlockPos(0,-60,0));
            }
            if (mode.equals("demo")) {
                // One initial view only. The normal Minecraft controls remain the user's.
                if (ticks>=35 && ticks<=45) aim(client,new Vec3d(.5,-59.4,.5));
                if (ticks>=50 && latest!=null && !latest.state.equals(demoState)) {
                    demoState=latest.state;
                    String label=switch (demoState) {
                        case "SETTLE_START" -> "角点准备";
                        case "APPROACH" -> "前往中场";
                        case "FINE_ALIGN" -> "调整射门站位";
                        case "SETTLE_SHOT" -> "准备射门";
                        case "SHOOT" -> "射门";
                        case "FOLLOW_BALL" -> "观察球的运动";
                        case "GOAL" -> "进球";
                        case "FAILED" -> "本次未完成，可用 /minearena demo 0 -60 0 重试";
                        case "CANCELLED" -> "已停止";
                        default -> demoState;
                    };
                    client.player.sendMessage(Text.literal("T2 球场演示："+label),true);
                }
                return;
            }
            Sample sample=latest;
            if (sample==null) {
                if (ticks>600) throw new IllegalStateException("Football scenario did not produce a robot and ball");
                return;
            }
            if (firstSampleTick<0) firstSampleTick=ticks;
            if (sample.state.equals("FAILED") || sample.state.equals("CANCELLED")) throw new IllegalStateException("Football task "+sample.state+": "+sample.task);
            if (sample.elapsed>100 || ticks>5000) throw new IllegalStateException("Football acceptance exceeded the bounded run");

            if (mode.equals("reload")) {
                verifyReload(sample);
                if (ticks==firstSampleTick) {
                    reloadInitialPhysicsSteps=sample.physicsSteps;
                    setCamera(client,"goal",sample.center);
                }
                aimCamera(client,sample);
                if (ticks-firstSampleTick>=8) capture(client,"reload",sample,false);
                if (ticks-firstSampleTick>=35 && saved.contains("reload") && pendingCaptures==0) finish(client,sample);
                return;
            }
            if (ticks-firstSampleTick>=20) capture(client,"overview",sample,false);
            boolean nearShot = Set.of("FINE_ALIGN","SETTLE_SHOT","SHOOT","FOLLOW_BALL").contains(sample.state);
            if (nearShot && camera.equals("overview") && saved.contains("overview")) setCamera(client,"shot",sample.center);
            double ballMoved=Math.hypot(sample.ball.x-(sample.center.getX()+.5),sample.ball.z-(sample.center.getZ()+.5));
            if ((sample.shooting || sample.shootInferences>0) && ballMoved>.15 && !sample.state.equals("GOAL")) capture(client,"shot",sample,false);
            if (sample.state.equals("GOAL")) {
                validateGoal(sample.task);
                if (goalTick<0) { goalTick=ticks; setCamera(client,"goal",sample.center); }
                if (ticks-goalTick>=5) capture(client,"goal",sample,false);
            }
            aimCamera(client,sample);
            videoTime=sample.elapsed+(goalTick<0?0:(ticks-goalTick)/20.);
            if (record && (goalTick<0 || ticks-goalTick<=20) && videoTime>=nextFrameTime && frameCount<MAX_VIDEO_FRAMES && pendingCaptures<2) {
                nextFrameTime=videoTime+.1;
                capture(client,String.format(java.util.Locale.ROOT,"frame-%05d",frameCount++),sample,true);
            }
            if (goalTick>=0 && ticks-goalTick>=25 && pendingCaptures==0
                && saved.containsAll(Set.of("overview","shot","goal"))) finish(client,sample);
            if (goalTick>=0 && ticks-goalTick>100) throw new IllegalStateException("Goal was scored but required real keyframes were not saved");
        } catch (Exception failure) {
            LOGGER.error("Football client verification failed",failure);
            JsonObject receipt=new JsonObject(); receipt.addProperty("status","failed"); receipt.addProperty("mode",mode);
            receipt.addProperty("error",failure.toString());
            if (latest!=null) receipt.add("task",latest.task.deepCopy());
            try { Files.writeString(receiptPath(client,mode),receipt.toString()); }
            catch (IOException writeFailure) { LOGGER.error("Cannot write football failure receipt",writeFailure); }
            finished=true;
            if (mode.equals("demo")) client.player.sendMessage(Text.literal("Football demo: "+failure.getMessage()),false);
            else client.scheduleStop();
        }
    }

    private void requestSample(MinecraftClient client) {
        if (sampleQueued) return;
        sampleQueued=true;
        var server=client.getServer(); var dimension=client.world.getRegistryKey();
        server.execute(()->{
            try {
                var world=server.getWorld(dimension);
                var robots=new ArrayList<Entity>();
                for (var entity:world.iterateEntities()) if (entity instanceof PhysicalRobot && FootballTask.get(entity)!=null) robots.add(entity);
                if (robots.isEmpty()) { scanned=true; return; }
                if (robots.size()!=1) throw new IllegalStateException("Expected one football mission, got "+robots.size());
                Entity robot=robots.getFirst(); PhysicalRobot body=(PhysicalRobot)robot; FootballTask task=FootballTask.get(robot);
                var ball=world.getEntity(task.ballId());
                if (ball==null) return;
                JsonObject summary=task.receipt().deepCopy(); summary.remove("trace50Hz");
                JsonObject map=mapCheck(world,task.center());
                latest=new Sample(robot.getUuidAsString(),ball.getUuidAsString(),task.state().name(),task.elapsed(),
                    // Non-ball-skill inferences: WALK, plus GET_UP if a recovery occurred.
                    robot.getPos(),ball.getPos(),task.center(),body.physicsSteps(),body.policySteps()-body.ballSkillPolicySteps(),
                    body.ballSkillPolicySteps(),body.ballSkillActive(),summary,map);
                scanned=true;
            } catch (Exception failure) { serverFailure=failure.toString(); }
            finally { sampleQueued=false; }
        });
    }

    private static JsonObject mapCheck(net.minecraft.server.world.ServerWorld world,BlockPos center) {
        JsonObject result=new JsonObject();
        result.addProperty("whiteCenter",world.getBlockState(center.down()).isOf(Blocks.WHITE_CONCRETE));
        result.addProperty("post",world.getBlockState(center.add(11,0,2)).isOf(Blocks.QUARTZ_BLOCK));
        var bar=world.getBlockState(center.add(11,1,0));
        result.addProperty("topSlabCrossbar",bar.isOf(Blocks.QUARTZ_SLAB)&&bar.get(SlabBlock.TYPE)==SlabType.TOP);
        result.addProperty("backNet",world.getBlockState(center.add(12,0,0)).isOf(Blocks.IRON_BARS));
        result.addProperty("roof",world.getBlockState(center.add(0,11,0)).isOf(Blocks.LIGHT_GRAY_CONCRETE));
        result.addProperty("light",world.getBlockState(center.add(0,8,0)).isOf(Blocks.SEA_LANTERN));
        result.addProperty("ordinarySavedBlocksOnly",true);
        return result;
    }
    private static void validateGoal(JsonObject task) {
        if (!task.get("status").getAsString().equals("passed") || !task.has("goalCrossing")
            || !task.get("genuineFootContactAfterShoot").getAsBoolean() || task.get("shotFootContactImpulse").getAsDouble()<=0
            || task.get("robotPathMetres").getAsDouble()<10) throw new IllegalStateException("Goal lacks actual corner-to-ball/contact/crossing evidence");
        if (!task.getAsJsonObject("goalCrossing").get("afterGenuineShootFootContact").getAsBoolean()) throw new IllegalStateException("Goal crossing preceded physical shooting contact");
    }
    private void verifyReload(Sample sample) {
        if (!sample.state.equals("GOAL")) throw new IllegalStateException("Saved completed task restarted or changed state");
        if (!previous.get("robotUuid").getAsString().equals(sample.robotUuid) || !previous.get("ballUuid").getAsString().equals(sample.ballUuid)) {
            throw new IllegalStateException("Football entities did not keep their UUIDs");
        }
        if (sample.physicsSteps<previous.get("physicsSteps").getAsLong()) throw new IllegalStateException("Robot physics counter reset on reload");
        if (!sample.task.get("runId").equals(previous.getAsJsonObject("task").get("runId"))) throw new IllegalStateException("A different mission replaced the saved goal");
        validateGoal(sample.task);
        if (!sample.task.get("goalCrossing").equals(previous.getAsJsonObject("task").get("goalCrossing"))) throw new IllegalStateException("Saved crossing receipt changed");
    }
    private void finish(MinecraftClient client,Sample sample) throws IOException {
        for (var entry:sample.map.entrySet()) if (!entry.getValue().getAsBoolean()) throw new IllegalStateException("Map did not persist/build: "+entry.getKey());
        if (mode.equals("reload") && sample.physicsSteps<=reloadInitialPhysicsSteps) {
            throw new IllegalStateException("Native physics did not advance after the first sample of this reload process");
        }
        JsonObject receipt=new JsonObject(); receipt.addProperty("status","passed"); receipt.addProperty("mode",mode);
        receipt.addProperty("robotUuid",sample.robotUuid); receipt.addProperty("ballUuid",sample.ballUuid);
        receipt.addProperty("physicsSteps",sample.physicsSteps); receipt.addProperty("walkPolicySteps",sample.walkInferences);
        receipt.addProperty("shootPolicySteps",sample.shootInferences); receipt.add("task",sample.task.deepCopy());
        if (mode.equals("reload")) receipt.addProperty("reloadInitialPhysicsSteps",reloadInitialPhysicsSteps);
        receipt.add("mapBlocks",sample.map.deepCopy()); receipt.add("videoFrames",frames.deepCopy());
        JsonArray keys=new JsonArray(); for (String key:saved) if (!key.startsWith("frame-")) keys.add(key);
        receipt.add("keyframes",keys); receipt.addProperty("normalSaveOnExit",true);
        Files.writeString(receiptPath(client,mode),receipt.toString());
        LOGGER.info("Football client {} passed, task elapsed {}s",mode,sample.elapsed);
        finished=true; client.scheduleStop();
    }

    private void setCamera(MinecraftClient client,String view,BlockPos center) {
        camera=view;
        double x=center.getX()+.5,y=center.getY(),z=center.getZ()+.5;
        if (view.equals("overview")) { x+=17; y+=8; z+=15; }
        else if (view.equals("shot")) { x+=5; y+=5; z+=9; }
        else { x+=8; }
        command(client,String.format(java.util.Locale.ROOT,"tp @s %.5f %.5f %.5f",x,y,z));
    }
    private void aimCamera(MinecraftClient client,Sample sample) {
        Vec3d center=new ArenaLayout(sample.center).centerTop();
        if (camera.equals("overview")) aim(client,center.add(0,.6,0));
        else if (camera.equals("shot")) aim(client,center.add(5,.7,0));
        else aim(client,center.add(12,.3,0));
    }
    private static void aim(MinecraftClient client,Vec3d target) {
        Vec3d direction=target.subtract(client.player.getEyePos());
        client.player.setYaw((float)Math.toDegrees(Math.atan2(-direction.x,direction.z)));
        client.player.setPitch((float)-Math.toDegrees(Math.atan2(direction.y,Math.hypot(direction.x,direction.z))));
    }
    private void capture(MinecraftClient client,String key,Sample sample,boolean video) {
        if (!requested.add(key)) return;
        pendingCaptures++;
        double capturedVideoTime=videoTime;
        String filename="football-"+key+".png";
        Path output=client.runDirectory.toPath().resolve("screenshots").resolve(filename);
        try { Files.deleteIfExists(output); }
        catch (IOException failure) {captureFailure=failure;pendingCaptures--;return;}
        ScreenshotRecorder.saveScreenshot(client.runDirectory,filename,client.getFramebuffer(),text->client.execute(()->{
            try {
                if (!Files.isRegularFile(output)||Files.size(output)==0) throw new IOException("Framebuffer screenshot missing: "+text.getString());
                saved.add(key);
                if (video) {
                    JsonObject frame=new JsonObject();frame.addProperty("file",filename);frame.addProperty("elapsedSeconds",capturedVideoTime);
                    frame.addProperty("taskElapsedSeconds",sample.elapsed);frame.addProperty("physicsSteps",sample.physicsSteps);frames.add(frame);
                }
            } catch (IOException failure) {captureFailure=failure;}
            finally {pendingCaptures--;}
        }));
    }
    private static void command(MinecraftClient client,String command) {client.player.networkHandler.sendChatCommand(command);}
    private static Path receiptPath(MinecraftClient client,String mode) {return client.runDirectory.toPath().resolve("football-client-"+mode+".json");}
}
