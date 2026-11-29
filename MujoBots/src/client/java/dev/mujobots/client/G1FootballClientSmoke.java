package dev.mujobots.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mujobots.entity.FootballBallEntity;
import dev.mujobots.entity.RobotEntity;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Set;

/** Actual MineArena commands and framebuffer capture; the task receipt owns goal truth. */
final class G1FootballClientSmoke {
    private final boolean record=Boolean.getBoolean("mujobots.g1FootballClientSmoke.record");
    private final Set<String> requested=new HashSet<>();
    private final JsonArray frames=new JsonArray();
    private boolean initialized,checkedWorld,started,finished,finalCaptured;
    private int startup,ticks,pendingCaptures,frameCount,terminalTick=-1;
    private double firstStep=Double.NaN,nextFrameTime;
    private long missionStartedMillis;
    private Path lastAttempt;
    private long lastAttemptSize=-1;
    private JsonObject terminal;
    private IOException captureFailure;

    static void install(){ClientTickEvents.END_CLIENT_TICK.register(new G1FootballClientSmoke()::tick);}

    private void tick(MinecraftClient client) {
        if(finished)return;
        try {
            if(!initialized) {
                client.options.pauseOnLostFocus=false;
                client.getWindow().setTitle("MineArena G1 single-player football verification");
                if(!Boolean.getBoolean("mujobots.g1FootballClientSmoke.show"))GLFW.glfwHideWindow(client.getWindow().getHandle());
                initialized=true;
            }
            if(client.world==null||client.player==null||client.getServer()==null) {
                if(++startup>1800)throw new IllegalStateException("G1 football verification save did not load");
                return;
            }
            if(!checkedWorld) {
                Path expected=client.runDirectory.toPath().resolve("saves/G1 Football Verification").toAbsolutePath().normalize();
                Path actual=client.getServer().getSavePath(WorldSavePath.ROOT).toAbsolutePath().normalize();
                if(!expected.equals(actual))throw new IllegalStateException("Refusing G1 football actions outside dedicated save: "+actual);
                client.setScreen(null);client.options.hudHidden=true;
                command(client,"gamemode spectator");command(client,"gamerule sendCommandFeedback false");
                checkedWorld=true;
            }
            ticks++;
            if(!started&&ticks>=20) {
                started=true;missionStartedMillis=System.currentTimeMillis();
                command(client,"minearena demo g1 0 -60 0");
            }
            if(captureFailure!=null)throw captureFailure;
            Box area=client.player.getBoundingBox().expand(128);
            var robots=client.world.getEntitiesByClass(RobotEntity.class,area,r->r.robotId().equals("g1"));
            var balls=client.world.getEntitiesByClass(FootballBallEntity.class,area,ignored->true);
            if(!robots.isEmpty()&&!balls.isEmpty()) {
                RobotEntity robot=robots.getFirst();FootballBallEntity ball=balls.getFirst();
                var pose=robot.renderSample(1);var ballPose=ball.renderSample(1);
                if(pose!=null&&ballPose!=null) {
                    if(Double.isNaN(firstStep))firstStep=pose.step();
                    double elapsed=(pose.step()-firstStep)*.002;
                    Vec3d at=new Vec3d(pose.rootX(),pose.rootY(),pose.rootZ());
                    Vec3d ballAt=new Vec3d(ballPose.rootX(),ballPose.rootY(),ballPose.rootZ());
                    Vec3d target=at.add(Math.clamp((ballAt.x-at.x)*.5,-1,3),0,Math.clamp((ballAt.z-at.z)*.5,-2,2));
                    // The spectator camera follows display poses; it never controls either physical body.
                    client.player.setPosition(target.x-4,target.y+3-1.62,target.z+6);
                    Vec3d view=target.subtract(client.player.getEyePos());
                    client.player.setYaw((float)Math.toDegrees(Math.atan2(-view.x,view.z)));
                    client.player.setPitch((float)-Math.toDegrees(Math.atan2(view.y,Math.hypot(view.x,view.z))));
                    if(elapsed>=.5)capture(client,"g1-football-start.png");
                    if(record&&elapsed>=nextFrameTime&&frameCount<700) {
                        String name=String.format(java.util.Locale.ROOT,"g1-football-frames/%06d.png",frameCount++);
                        capture(client,name);nextFrameTime=elapsed+.2;
                        JsonObject frame=new JsonObject();frame.addProperty("file","screenshots/"+name);
                        frame.addProperty("elapsedDisplaySeconds",elapsed);frame.addProperty("nativeDisplayStep",pose.step());
                        frame.addProperty("robotX",at.x);frame.addProperty("ballX",ballAt.x);frames.add(frame);
                    }
                }
            }
            if(started&&ticks%20==0&&terminal==null)readAttempt(client);
            if(terminal!=null) {
                if(terminalTick<0)terminalTick=ticks;
                if(!finalCaptured&&ticks>=terminalTick+20){capture(client,"g1-football-final.png");finalCaptured=true;}
                if(finalCaptured&&pendingCaptures==0&&ticks>=terminalTick+25)finish(client);
            }
            if(ticks>3600)throw new IllegalStateException("G1 football task produced no terminal receipt before client deadline");
        }catch(Exception error) {
            JsonObject out=new JsonObject();out.addProperty("status","failed");out.addProperty("error",error.toString());
            out.add("frames",frames.deepCopy());
            try{Files.writeString(receipt(client),out.toString());}catch(IOException write){error.addSuppressed(write);}
            org.slf4j.LoggerFactory.getLogger("MujoBots G1").error("G1 football client verification failed",error);
            finished=true;client.scheduleStop();
        }
    }

    private void readAttempt(MinecraftClient client) throws IOException {
        Path root=client.runDirectory.toPath().resolve(".minearena/dribble-football");
        if(!Files.isDirectory(root))return;
        Path candidate;
        try(var paths=Files.walk(root,2)) {
            candidate=paths.filter(p->p.getFileName().toString().equals("attempt.json"))
                .filter(p->{try{return Files.getLastModifiedTime(p).toMillis()>=missionStartedMillis;}catch(IOException error){return false;}})
                .max(Comparator.comparing(Path::toString)).orElse(null);
        }
        if(candidate==null)return;
        long size=Files.size(candidate);
        // The owning task writes this file at termination; wait for one stable poll before reading it.
        if(!candidate.equals(lastAttempt)||size!=lastAttemptSize){lastAttempt=candidate;lastAttemptSize=size;return;}
        terminal=JsonParser.parseString(Files.readString(candidate)).getAsJsonObject();
    }

    private void finish(MinecraftClient client) throws IOException {
        boolean passed=terminal.get("status").getAsString().equals("passed")
            &&terminal.get("dribbleQualified").getAsBoolean()
            &&terminal.get("controlledDribbleAdvanceMetres").getAsDouble()>=3
            &&terminal.get("genuineFootContactAfterShoot").getAsBoolean()&&terminal.has("goalCrossing");
        JsonObject out=new JsonObject();out.addProperty("status",passed?"passed":"failed");
        out.addProperty("clientCaptureCompleted",true);out.addProperty("source","actual Minecraft framebuffer and MineArena terminal task receipt");
        out.addProperty("rawAttempt",lastAttempt.toString());out.add("task",terminal.deepCopy());
        out.addProperty("frameCount",frameCount);out.add("frames",frames.deepCopy());
        out.addProperty("startScreenshot","screenshots/g1-football-start.png");out.addProperty("finalScreenshot","screenshots/g1-football-final.png");
        Files.writeString(receipt(client),out.toString());finished=true;client.scheduleStop();
    }

    private void capture(MinecraftClient client,String name) throws IOException {
        if(!requested.add(name))return;
        Path image=client.runDirectory.toPath().resolve("screenshots").resolve(name);
        Files.createDirectories(image.getParent());Files.deleteIfExists(image);pendingCaptures++;
        ScreenshotRecorder.saveScreenshot(client.runDirectory,name,client.getFramebuffer(),ignored->client.execute(()->{
            try{if(!Files.isRegularFile(image)||Files.size(image)==0)throw new IOException("G1 framebuffer capture missing: "+image);}
            catch(IOException error){captureFailure=error;}
            finally{pendingCaptures--;}
        }));
    }
    private static void command(MinecraftClient client,String command) {
        var server=client.getServer();var uuid=client.player.getUuid();
        server.execute(()->{
            org.slf4j.LoggerFactory.getLogger("MujoBots G1").info("G1 football command /{}",command);
            server.getCommandManager().executeWithPrefix(server.getPlayerManager().getPlayer(uuid).getCommandSource(),command);
        });
    }
    private static Path receipt(MinecraftClient client){return client.runDirectory.toPath().resolve("g1-client-football.json");}
}
