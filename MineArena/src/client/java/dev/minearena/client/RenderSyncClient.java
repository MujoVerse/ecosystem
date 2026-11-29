package dev.minearena.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mujobots.entity.FootballBallEntity;
import dev.mujobots.api.PhysicalRobot;
import net.minecraft.entity.Entity;
import dev.mujobots.client.RobotRenderer;
import dev.minearena.football.FootballTask;
import dev.mujobots.render.PhysicsPoseFrame;
import dev.mujobots.render.PoseTimeline;
import dev.mujocraft.world.PhysicsWorld;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Opt-in actual-render probe. Only the spectator camera is positioned by this harness. */
public final class RenderSyncClient {
    private static final Logger LOGGER=LoggerFactory.getLogger("MujoBots Render Check");
    private static final Set<String> VIDEO_PHASES=Set.of("STAND","WALK","SHOOT","GOAL");
    private static final int MAX_RENDER_SAMPLES=18000, MAX_NATIVE_SAMPLES=12000, MAX_PHASE_PNGS=90;
    private static final long CAPTURE_INTERVAL_NANOS=1_000_000_000L/30;
    private record ServerSample(UUID robot,UUID ball,String state,double elapsed,JsonObject task,
                                long sceneRebuilds,double physicsTickMillis,double terrainPrepareMillis) {}
    private record RenderSample(PoseTimeline.Sample robot,PoseTimeline.Sample ball,String phase,
                                ServerSample server,long wallNanos,float delta,Vec3d vanillaRobotRoot,
                                double clientWorldTimePlusDelta,long latestRobotFrameStep,long latestBallFrameStep) {}
    private final JsonArray renders=new JsonArray(), nativeRobotFrames=new JsonArray(), nativeBallFrames=new JsonArray(), captures=new JsonArray();
    private final Map<String,Integer> captureCounts=new HashMap<>();
    private final Map<String,Long> phaseStarted=new HashMap<>(), nextCapture=new HashMap<>();
    private volatile ServerSample serverSample;
    private volatile String failure;
    private volatile boolean serverQueued;
    private boolean initialized,checkedWorld,finished;
    private volatile boolean startRequested;
    private volatile String replacedRun="";
    private String runId="";
    private int startup,ticks,pendingCaptures,leftFoot=-1,rightFoot=-1,missingSamples;
    private long firstRenderNano,previousWall=-1,lastRobotNative=Long.MIN_VALUE,lastBallNative=Long.MIN_VALUE,goalSeenNano=-1;
    private double previousStep=Double.NaN,maxStepDifference,minStepAdvance=Double.POSITIVE_INFINITY;
    private int regressions,stepMismatches;
    private RenderSample rendering;

    private RenderSyncClient(String mode) {
        if(!"verify".equals(mode)) throw new IllegalArgumentException("Render probe mode must be verify");
    }
    public static void install(String mode) {
        RenderSyncClient probe=new RenderSyncClient(mode);
        ClientTickEvents.END_CLIENT_TICK.register(probe::tick);
        WorldRenderEvents.START.register(probe::beforeRender);
        WorldRenderEvents.END.register(probe::afterRender);
    }

    private void tick(MinecraftClient client) {
        if(finished)return;
        try {
            if(!initialized) {
                client.options.pauseOnLostFocus=false;
                client.getWindow().setTitle("MujoBots — continuous render verification");
                if(!Boolean.getBoolean("mujobots.renderCheck.show"))GLFW.glfwHideWindow(client.getWindow().getHandle());
                initialized=true;
            }
            if(client.world==null||client.player==null||client.getServer()==null) {
                if(++startup>1800)throw new IllegalStateException("Dedicated render world did not load");
                return;
            }
            if(!checkedWorld) {
                Path expected=client.runDirectory.toPath().resolve("saves/MujoBots Render Verification").toAbsolutePath().normalize();
                Path actual=client.getServer().getSavePath(WorldSavePath.ROOT).toAbsolutePath().normalize();
                if(!expected.equals(actual))throw new IllegalStateException("Render probe refuses a different save");
                client.options.hudHidden=true;client.setScreen(null);
                RobotRenderer.preloadMeshes();
                command(client,"gamemode spectator");command(client,"gamerule sendCommandFeedback false");
                command(client,"tp @s -10.5 -60 -3.0 180 12");
                checkedWorld=true;
            }
            ticks++;
            requestServerSample(client);
            // The seed contract includes the previous accepted mission. Do not
            // replace it until its actual ID is known, including a cold load.
            if(!startRequested&&ticks>=80&&serverSample!=null) {
                replacedRun=serverSample.task.get("runId").getAsString();
                serverSample=null;startRequested=true;
                command(client,"minearena demo 0 -60 0");
            }
            if(failure!=null)throw new IllegalStateException(failure);
            ServerSample status=serverSample;
            if(freshMission(status)) {
                if(status.state.equals("FAILED")||status.state.equals("CANCELLED"))throw new IllegalStateException("Football task "+status.state+": "+status.task);
                if(status.elapsed>100)throw new IllegalStateException("Football render check exceeded 100 task seconds");
                if(status.state.equals("GOAL")&&goalSeenNano<0)goalSeenNano=System.nanoTime();
                if(goalSeenNano>0&&System.nanoTime()-goalSeenNano>2_500_000_000L&&pendingCaptures==0)finish(client,status);
            }
            if(ticks>5000)throw new IllegalStateException("Render probe exceeded 250 client seconds");
        } catch(Exception problem) {fail(client,problem);}
    }

    private void requestServerSample(MinecraftClient client) {
        if(serverQueued)return;
        serverQueued=true;
        var dimension=client.world.getRegistryKey();
        client.getServer().execute(()->{
            try {
                var world=client.getServer().getWorld(dimension);
                Entity found=null;
                for(var entity:world.iterateEntities())if(entity instanceof PhysicalRobot&&FootballTask.get(entity)!=null) {
                    if(found!=null)throw new IllegalStateException("Multiple football missions in own render fixture");
                    found=entity;
                }
                if(found==null)return;
                FootballTask task=FootballTask.get(found);JsonObject receipt=task.receipt();
                if(startRequested&&receipt.get("runId").getAsString().equals(replacedRun))return;
                var physics=PhysicsWorld.get(world);
                serverSample=new ServerSample(found.getUuid(),task.ballId(),task.state().name(),task.elapsed(),receipt,
                    physics.rebuilds(),physics.lastTickMillis(),physics.lastPrepareMillis());
            } catch(Exception problem) {failure=problem.toString();}
            finally {serverQueued=false;}
        });
    }

    private void beforeRender(WorldRenderContext context) {
        rendering=null;
        if(finished||!checkedWorld||!startRequested)return;
        MinecraftClient client=MinecraftClient.getInstance();
        ServerSample status=serverSample;
        if(!freshMission(status)||client.player==null||client.world==null)return;
        try {
            Entity robot=null;PhysicalRobot body=null;FootballBallEntity ball=null;
            for(var entity:client.world.getEntities()) {
                if(entity.getUuid().equals(status.robot)&&entity instanceof PhysicalRobot r){robot=entity;body=r;}
                if(entity.getUuid().equals(status.ball)&&entity instanceof FootballBallEntity b)ball=b;
            }
            if(robot==null||ball==null)return;
            float delta=context.tickCounter().getTickDelta(false);
            PoseTimeline.Sample robotPose=body.renderSample(delta),ballPose=ball.renderSample(delta);
            if(robotPose==null||ballPose==null) {missingSamples++;return;}
            if(leftFoot<0) {
                leftFoot=body.bodyIndex("left_ankle_roll_link");rightFoot=body.bodyIndex("right_ankle_roll_link");
                runId=status.task.get("runId").getAsString();
            }
            collectNative(body.renderFrames(),nativeRobotFrames,true);
            collectNative(ball.renderFrames(),nativeBallFrames,false);
            long now=System.nanoTime();if(firstRenderNano==0)firstRenderNano=now;
            String phase=phase(status);
            // Fixed side view: translation follows the displayed robot root, not its native entity proxy.
            double x=robotPose.rootX()+.2,y=robotPose.rootY()-1.25,z=robotPose.rootZ()+3.3;
            Vec3d target=new Vec3d(robotPose.rootX()+.65,robotPose.rootY()-.2,robotPose.rootZ());
            if(phase.equals("GOAL")) {x=10.5;y=-60.65;z=-.32;target=new Vec3d(12.3,-59.9,-.32);}
            client.player.setPosition(x,y,z);client.player.prevX=x;client.player.prevY=y;client.player.prevZ=z;
            aim(client,target);
            context.camera().update(client.world,client.player,false,false,delta);
            Vec3d vanillaRoot=new Vec3d(robot.lastRenderX+(robot.getX()-robot.lastRenderX)*delta,
                robot.lastRenderY+(robot.getY()-robot.lastRenderY)*delta,robot.lastRenderZ+(robot.getZ()-robot.lastRenderZ)*delta);
            rendering=new RenderSample(robotPose,ballPose,phase,status,now-firstRenderNano,delta,vanillaRoot,
                client.world.getTime()+(double)delta,lastRobotNative,lastBallNative);
        } catch(Exception problem) {failure=problem.toString();}
    }

    private void collectNative(List<PhysicsPoseFrame> frames,JsonArray output,boolean robot) {
        long last=robot?lastRobotNative:lastBallNative;
        for(PhysicsPoseFrame frame:frames)if(frame.step()>last) {
            if(output.size()>=MAX_NATIVE_SAMPLES)throw new IllegalStateException("Native probe sample bound exceeded");
            JsonObject row=pose(frame.rootX(),frame.rootY(),frame.rootZ(),frame.links());row.addProperty("step",frame.step());
            output.add(row);last=frame.step();
        }
        if(robot)lastRobotNative=last;else lastBallNative=last;
    }

    private void afterRender(WorldRenderContext context) {
        RenderSample frame=rendering;rendering=null;
        if(frame==null||finished)return;
        MinecraftClient client=MinecraftClient.getInstance();
        try {
            if(renders.size()>=MAX_RENDER_SAMPLES)throw new IllegalStateException("Actual render sample bound exceeded");
            double difference=Math.abs(frame.robot.step()-frame.ball.step());maxStepDifference=Math.max(maxStepDifference,difference);
            if(difference>1e-8)stepMismatches++;
            if(!Double.isNaN(previousStep)) {
                double advance=frame.robot.step()-previousStep;minStepAdvance=Math.min(minStepAdvance,advance);
                if(advance< -1e-8)regressions++;
            }
            previousStep=frame.robot.step();
            JsonObject row=new JsonObject();row.addProperty("frameIndex",renders.size());row.addProperty("wallNanos",frame.wallNanos);
            row.addProperty("delta",frame.delta);row.addProperty("phase",frame.phase);row.addProperty("serverState",frame.server.state);
            row.addProperty("clientWorldTimePlusDelta",frame.clientWorldTimePlusDelta);
            row.addProperty("latestRobotFrameStep",frame.latestRobotFrameStep);row.addProperty("latestBallFrameStep",frame.latestBallFrameStep);
            JsonArray vanillaRoot=new JsonArray();vanillaRoot.add(frame.vanillaRobotRoot.x);vanillaRoot.add(frame.vanillaRobotRoot.y);vanillaRoot.add(frame.vanillaRobotRoot.z);
            row.add("vanillaRobotRoot",vanillaRoot);
            row.addProperty("taskElapsedSeconds",frame.server.elapsed);row.add("robot",sample(frame.robot));row.add("ball",sample(frame.ball));
            row.addProperty("sceneRebuilds",frame.server.sceneRebuilds);
            row.addProperty("physicsTickMillis",frame.server.physicsTickMillis);
            row.addProperty("terrainPrepareMillis",frame.server.terrainPrepareMillis);
            if(previousWall>=0)row.addProperty("frameIntervalSeconds",(frame.wallNanos-previousWall)/1e9);
            previousWall=frame.wallNanos;
            row.add("leftFootWorld",foot(frame.robot,leftFoot));row.add("rightFootWorld",foot(frame.robot,rightFoot));
            renders.add(row);
            if(VIDEO_PHASES.contains(frame.phase))capture(client,frame);
        } catch(Exception problem) {failure=problem.toString();}
    }

    private void capture(MinecraftClient client,RenderSample frame) {
        long began=phaseStarted.computeIfAbsent(frame.phase,ignored->frame.wallNanos);
        if(frame.wallNanos-began>2_300_000_000L||frame.wallNanos<nextCapture.getOrDefault(frame.phase,Long.MIN_VALUE)
            ||pendingCaptures>=2||captureCounts.getOrDefault(frame.phase,0)>=MAX_PHASE_PNGS)return;
        int index=captureCounts.getOrDefault(frame.phase,0);captureCounts.put(frame.phase,index+1);
        nextCapture.put(frame.phase,frame.wallNanos+CAPTURE_INTERVAL_NANOS);
        String filename=String.format(java.util.Locale.ROOT,"render-%s-%04d.png",frame.phase.toLowerCase(java.util.Locale.ROOT),index);
        Path output=client.runDirectory.toPath().resolve("screenshots").resolve(filename);
        pendingCaptures++;
        ScreenshotRecorder.saveScreenshot(client.runDirectory,filename,client.getFramebuffer(),message->client.execute(()->{
            try {
                if(!Files.isRegularFile(output)||Files.size(output)==0)throw new IllegalStateException("Missing actual framebuffer PNG "+filename);
                JsonObject item=new JsonObject();item.addProperty("file",filename);item.addProperty("phase",frame.phase);
                item.addProperty("wallNanos",frame.wallNanos);item.addProperty("step",frame.robot.step());captures.add(item);
            } catch(Exception problem) {failure=problem.toString();}
            finally {pendingCaptures--;}
        }));
    }

    private static String phase(ServerSample status) {
        if(status.state.equals("SETTLE_START"))return "STAND";
        if(status.state.equals("APPROACH")&&status.elapsed>=4&&status.elapsed<=6.15)return "WALK";
        double shot=-1;
        for(var item:status.task.getAsJsonArray("stateChanges")) {
            JsonObject change=item.getAsJsonObject();
            if(change.get("state").getAsString().equals("SHOOT")) {shot=change.get("elapsedSeconds").getAsDouble();break;}
        }
        if(shot>=0&&status.elapsed-shot<=2.4&&(status.state.equals("SHOOT")||status.state.equals("FOLLOW_BALL")))return "SHOOT";
        return status.state.equals("GOAL")?"GOAL":"OTHER";
    }

    private boolean freshMission(ServerSample status) {
        return startRequested&&!replacedRun.isEmpty()&&status!=null&&!status.task.get("runId").getAsString().equals(replacedRun);
    }

    private void finish(MinecraftClient client,ServerSample status) throws Exception {
        if(!freshMission(status)||!status.state.equals("GOAL"))throw new IllegalStateException("The bound render-check mission is not currently GOAL");
        if(regressions>0||stepMismatches>0)throw new IllegalStateException("Render timeline regressed or robot/ball times diverged");
        if(!status.task.get("status").getAsString().equals("passed")||!status.task.get("genuineFootContactAfterShoot").getAsBoolean())
            throw new IllegalStateException("Mission lacks actual post-SHOOT contact and goal evidence");
        for(String phase:VIDEO_PHASES)if(captureCounts.getOrDefault(phase,0)<10)throw new IllegalStateException("Insufficient continuous framebuffer samples for "+phase);
        JsonObject receipt=receipt("passed");receipt.add("task",status.task.deepCopy());
        Files.writeString(client.runDirectory.toPath().resolve("render-sync.json"),receipt.toString());
        LOGGER.info("Actual render check passed: {} rendered samples, {} framebuffer PNGs",renders.size(),captures.size());
        finished=true;client.scheduleStop();
    }

    private JsonObject receipt(String status) {
        JsonObject result=new JsonObject();result.addProperty("schema",1);result.addProperty("status",status);result.addProperty("runId",runId);
        result.addProperty("floorY",-60);result.addProperty("leftFootIndex",leftFoot);result.addProperty("rightFootIndex",rightFoot);
        result.addProperty("coordinateFrame","Minecraft world + link relXYZ/WXYZ");result.addProperty("nativeStepSeconds",.002);
        result.addProperty("nativeFrameFrequencyHz",100);result.addProperty("configuredDisplayDelaySeconds",.1);
        result.addProperty("phaseSource","server task snapshot; displayed samples are delayed 100ms, so stage transitions may precede the visible action by that delay");
        JsonObject metrics=new JsonObject();metrics.addProperty("actualRenderedFrames",renders.size());metrics.addProperty("missingJointSamples",missingSamples);
        metrics.addProperty("timelineRegressions",regressions);metrics.addProperty("robotBallStepMismatches",stepMismatches);
        metrics.addProperty("maximumRobotBallStepDifference",maxStepDifference);
        if(Double.isFinite(minStepAdvance))metrics.addProperty("minimumDisplayStepAdvance",minStepAdvance);
        result.add("metrics",metrics);result.add("renders",renders);result.add("nativeRobotFrames",nativeRobotFrames);result.add("nativeBallFrames",nativeBallFrames);result.add("captures",captures);
        return result;
    }
    private void fail(MinecraftClient client,Exception problem) {
        if(finished)return;
        LOGGER.error("Actual render check failed",problem);finished=true;
        try {JsonObject result=receipt("failed");result.addProperty("error",problem.toString());Files.writeString(client.runDirectory.toPath().resolve("render-sync.json"),result.toString());}
        catch(Exception writeFailure) {LOGGER.error("Cannot write render probe failure",writeFailure);}
        client.scheduleStop();
    }
    private static JsonObject sample(PoseTimeline.Sample value) {
        JsonObject result=pose(value.rootX(),value.rootY(),value.rootZ(),value.links());result.addProperty("step",value.step());
        result.addProperty("fromStep",value.fromStep());result.addProperty("toStep",value.toStep());result.addProperty("alpha",value.alpha());return result;
    }
    private static JsonObject pose(double x,double y,double z,float[] links) {
        JsonObject result=new JsonObject();result.addProperty("rootX",x);result.addProperty("rootY",y);result.addProperty("rootZ",z);
        JsonArray values=new JsonArray();for(float value:links)values.add(value);result.add("links",values);return result;
    }
    private static JsonArray foot(PoseTimeline.Sample sample,int link) {
        float[] position=sample.linkPosition(link);JsonArray result=new JsonArray();
        result.add(sample.rootX()+position[0]);result.add(sample.rootY()+position[1]);result.add(sample.rootZ()+position[2]);return result;
    }
    private static void aim(MinecraftClient client,Vec3d target) {
        Vec3d direction=target.subtract(client.player.getEyePos());
        float yaw=(float)Math.toDegrees(Math.atan2(-direction.x,direction.z));
        float pitch=(float)-Math.toDegrees(Math.atan2(direction.y,Math.hypot(direction.x,direction.z)));
        client.player.setYaw(yaw);client.player.setPitch(pitch);client.player.prevYaw=yaw;client.player.prevPitch=pitch;
    }
    private static void command(MinecraftClient client,String text) {client.player.networkHandler.sendChatCommand(text);}
}
