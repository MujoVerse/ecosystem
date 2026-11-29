package dev.mujobots.client;

import com.google.gson.JsonObject;
import dev.mujobots.entity.RobotEntity;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Opt-in framebuffer verification in an isolated save; no task success is inferred. */
final class G1ClientSmoke {
    private record Sample(String uuid,double x,double y,double z,long physicsSteps,long policySteps,double upright) {}
    private volatile Sample latest;
    private volatile String serverFailure;
    private volatile boolean sampleQueued;
    private boolean initialized,checkedWorld,finished,frontSaved,sideSaved;
    private int startup,ticks,firstSampleTick=-1;
    private IOException screenshotFailure;

    static void install() {ClientTickEvents.END_CLIENT_TICK.register(new G1ClientSmoke()::tick);}

    private void tick(MinecraftClient client) {
        if(finished)return;
        try {
            if(!initialized) {
                client.options.pauseOnLostFocus=false;
                client.getWindow().setTitle("G1 original geometry verification");
                if(!Boolean.getBoolean("mujobots.g1ClientSmoke.show"))GLFW.glfwHideWindow(client.getWindow().getHandle());
                initialized=true;
            }
            if(client.world==null||client.player==null||client.getServer()==null) {
                if(++startup>1800)throw new IllegalStateException("G1 verification save did not load");
                return;
            }
            if(!checkedWorld) {
                Path expected=client.runDirectory.toPath().resolve("saves/G1 Render Verification").toAbsolutePath().normalize();
                Path actual=client.getServer().getSavePath(WorldSavePath.ROOT).toAbsolutePath().normalize();
                if(!expected.equals(actual))throw new IllegalStateException("Refusing G1 verification actions in "+actual);
                client.setScreen(null);client.options.hudHidden=true;
                command(client,"gamemode spectator");
                command(client,"gamerule sendCommandFeedback false");
                checkedWorld=true;
            }
            ticks++;
            if(ticks==10&&FabricLoader.getInstance().isModLoaded("minearena"))command(client,"minearena field 0 -60 0");
            if(ticks==30)command(client,"mujobots spawn g1 0.5 -60 0.5 -90");
            requestSample(client);
            if(serverFailure!=null)throw new IllegalStateException(serverFailure);
            if(screenshotFailure!=null)throw screenshotFailure;
            Sample sample=latest;
            if(sample!=null) {
                if(firstSampleTick<0)firstSampleTick=ticks;
                int observedTicks=ticks-firstSampleTick;
                if(!Double.isFinite(sample.x+sample.y+sample.z)||sample.upright<.65||sample.y < -59.65)
                    throw new IllegalStateException("G1 visual fixture lost upright physical state: "+sample);
                if(observedTicks==0)command(client,"tp @s "+(sample.x+2.7)+" "+(sample.y-.45)+" "+(sample.z+2.1));
                if(observedTicks==80)command(client,"tp @s "+(sample.x-2.5)+" "+(sample.y-.45)+" "+(sample.z+2.4));
                Vec3d delta=new Vec3d(sample.x,sample.y+.02,sample.z).subtract(client.player.getEyePos());
                client.player.setYaw((float)Math.toDegrees(Math.atan2(-delta.x,delta.z)));
                client.player.setPitch((float)-Math.toDegrees(Math.atan2(delta.y,Math.hypot(delta.x,delta.z))));
                if(observedTicks==50)capture(client,"g1-front.png",true);
                if(observedTicks==130)capture(client,"g1-side.png",false);
                if(observedTicks>=160&&frontSaved&&sideSaved) {
                    RobotEntity robot=client.world.getEntitiesByClass(RobotEntity.class,client.player.getBoundingBox().expand(64),r->r.robotId().equals("g1")).stream().findFirst().orElseThrow();
                    var pose=robot.renderSample(1);
                    if(pose==null||pose.linkCount()!=30||RobotRenderer.loadedMeshCount("g1")!=36)throw new IllegalStateException("Incomplete G1 synchronized render geometry");
                    JsonObject out=new JsonObject();out.addProperty("status","passed");out.addProperty("scenario","G1 standing visual fixture");
                    out.addProperty("minearenaLoaded",FabricLoader.getInstance().isModLoaded("minearena"));
                    out.addProperty("robotUuid",sample.uuid);out.addProperty("physicsSteps",sample.physicsSteps);out.addProperty("policySteps",sample.policySteps);
                    out.addProperty("uprightCosine",sample.upright);out.addProperty("renderLinks",pose.linkCount());out.addProperty("visualGeoms",RobotRenderer.loadedMeshCount("g1"));
                    out.addProperty("frontScreenshot","screenshots/g1-front.png");out.addProperty("sideScreenshot","screenshots/g1-side.png");
                    out.addProperty("scope","Framebuffer and standing-state verification; does not establish dribble or goal success");
                    Files.writeString(receipt(client),out.toString());finished=true;client.scheduleStop();
                }
            }
            if(ticks>2400)throw new IllegalStateException("G1 visual verification did not complete");
        }catch(Exception failure) {
            JsonObject out=new JsonObject();out.addProperty("status","failed");out.addProperty("error",failure.toString());
            try{Files.writeString(receipt(client),out.toString());}catch(IOException error){failure.addSuppressed(error);}
            org.slf4j.LoggerFactory.getLogger("MujoBots G1").error("G1 client verification failed",failure);
            finished=true;client.scheduleStop();
        }
    }

    private void requestSample(MinecraftClient client) {
        if(sampleQueued)return;sampleQueued=true;
        var key=client.world.getRegistryKey();
        client.getServer().execute(()->{
            try {
                var world=client.getServer().getWorld(key);
                for(var entity:world.iterateEntities())if(entity instanceof RobotEntity robot) {
                    latest=new Sample(robot.getUuidAsString(),robot.getX(),robot.getY(),robot.getZ(),robot.physicsSteps(),robot.policySteps(),robot.uprightCosine());
                    return;
                }
            }catch(Exception error){serverFailure=error.toString();}
            finally{sampleQueued=false;}
        });
    }

    private void capture(MinecraftClient client,String name,boolean front) throws IOException {
        Path path=client.runDirectory.toPath().resolve("screenshots").resolve(name);Files.deleteIfExists(path);
        ScreenshotRecorder.saveScreenshot(client.runDirectory,name,client.getFramebuffer(),ignored->client.execute(()->{
            try {
                if(!Files.isRegularFile(path)||Files.size(path)==0)throw new IOException("G1 framebuffer screenshot missing");
                if(front)frontSaved=true;else sideSaved=true;
            }catch(IOException error){screenshotFailure=error;}
        }));
    }
    private static void command(MinecraftClient client,String command){
        var server=client.getServer();var player=client.player.getUuid();
        server.execute(()->{
            org.slf4j.LoggerFactory.getLogger("MujoBots G1").info("G1 visual command /{}",command);
            server.getCommandManager().executeWithPrefix(server.getPlayerManager().getPlayer(player).getCommandSource(),command);
        });
    }
    private static Path receipt(MinecraftClient client){return client.runDirectory.toPath().resolve("g1-client-visuals.json");}
}
