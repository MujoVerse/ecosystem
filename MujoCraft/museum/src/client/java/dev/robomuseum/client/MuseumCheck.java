package dev.robomuseum.client;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.robomuseum.MuseumScene;
import dev.robomuseum.MuseumState;
import dev.robomuseum.RoboMuseum;
import dev.mujobots.MujoBots;
import dev.mujobots.entity.RobotEntity;
import dev.mujocraft.world.PhysicsWorld;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.GameMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

/** Explicit developer launch only. Produces real framebuffer and integrated-server receipts. */
public final class MuseumCheck {
    private final String mode;
    private int startup,tick,captures;
    private volatile boolean ready;
    private volatile boolean liveDone,savedReady,walkRequested;
    private int postLiveTicks;
    private volatile String failure;
    private boolean ended;
    private final Set<String> shots=new HashSet<>();
    private final JsonObject report=new JsonObject();
    private final JsonArray fps=new JsonArray(),physicsMs=new JsonArray();
    private float pausedFrame;
    private double liveInitialX;
    private MuseumCheck(String mode){this.mode=mode;report.addProperty("mode",mode);}
    public static void install(String mode){if(!Set.of("verify","reload","demo").contains(mode))throw new IllegalArgumentException("Unknown museum check "+mode);ClientTickEvents.END_CLIENT_TICK.register(new MuseumCheck(mode)::tick);}
    private void server(MinecraftClient c,java.util.function.Consumer<ServerWorld> work){c.getServer().execute(()->{try{work.accept(c.getServer().getOverworld());}catch(Exception e){failure=e.toString();}});}
    private void tick(MinecraftClient c){if(ended)return;
        try{
            if(c.world==null||c.player==null||c.getServer()==null){if(++startup>1800)throw new IllegalStateException("Museum world did not load");return;}
            if(tick==0){
                Path expected=c.runDirectory.toPath().resolve("saves/RoboMuseum").toAbsolutePath().normalize();
                if(!expected.equals(c.getServer().getSavePath(WorldSavePath.ROOT).toAbsolutePath().normalize()))throw new IllegalStateException("Refusing museum check in another save");
                c.options.pauseOnLostFocus=false;c.setScreen(null);c.options.hudHidden=!mode.equals("demo");
                c.getWindow().setTitle("RoboMuseum · "+mode);
                server(c,w->{if(MuseumState.get(w).version==0)MuseumScene.build(w);ready=true;});
                tick=1;return;
            }
            if(failure!=null)throw new IllegalStateException(failure);
            if(!ready)return;
            tick++;
            if(mode.equals("demo")){if(tick==20){camera(c,new Vec3d(0,66.6,30),new Vec3d(0,68,0));server(c,w->{var p=w.getPlayers().getFirst();p.changeGameMode(GameMode.ADVENTURE);RoboMuseum.guide(p);});ended=true;}return;}
            if(tick%20==0){fps.add(c.getCurrentFps());}
            if(mode.equals("reload")){reload(c);return;}
            if(tick==20){
                server(c,w->{var p=w.getPlayers().getFirst();p.changeGameMode(GameMode.SPECTATOR);
                    if(RoboMuseum.replays(w).size()!=8)throw new IllegalStateException("Expected 8 original-mesh replay actors");
                    if(!w.getEntitiesByType(MujoBots.ROBOT,e->e.robotId().equals("g1")).isEmpty())throw new IllegalStateException("Replay-only world started live G1");
                    if(!w.getEntitiesByType(MujoBots.ROBOT,e->e.robotId().equals("t2")).isEmpty())throw new IllegalStateException("Museum contains T2");
                    if(!w.getBlockState(new BlockPos(0,64,0)).isOf(Blocks.CYAN_CONCRETE))throw new IllegalStateException("Museum floor is missing");
                    report.addProperty("replayActors",8);report.addProperty("liveRobotsBeforeActivation",0);report.addProperty("t2Entities",0);
                });
                camera(c,new Vec3d(0,70,29),new Vec3d(0,67,-11));
            }
            if(tick==70)capture(c,"museum-overview.png");
            if(tick==90){camera(c,new Vec3d(-18,68,23),new Vec3d(-18,67.6,15));server(c,w->RoboMuseum.play(w,1,null));}
            if(tick==140)capture(c,"museum-wave.png");
            if(tick==155)server(c,w->{RoboMuseum.act(w,"pause",null);pausedFrame=(float)RoboMuseum.replays(w).stream().filter(e->e.stage()==1).findFirst().orElseThrow().cursor(0);});
            if(tick==175)server(c,w->{var e=RoboMuseum.replays(w).stream().filter(r->r.stage()==1).findFirst().orElseThrow();if(e.playing()||Math.abs(e.cursor(0)-pausedFrame)>.01)throw new IllegalStateException("Pause did not freeze replay");RoboMuseum.act(w,"pause",null);RoboMuseum.speed(w,.5f);report.addProperty("pauseAndResume",true);});
            if(tick==190)server(c,w->{var e=RoboMuseum.replays(w).stream().filter(r->r.stage()==1).findFirst().orElseThrow();if(!e.playing()||e.cursor(0)<=pausedFrame)throw new IllegalStateException("Resume did not advance the replay cursor");report.addProperty("resumeAdvancedCursor",true);});
            if(tick==195){camera(c,new Vec3d(18,67,24),new Vec3d(18,67.2,15));server(c,w->{RoboMuseum.act(w,"reset",null);w.getPlayers().getFirst().changeGameMode(GameMode.ADVENTURE);});}
            if(tick==203){var button=new BlockPos(18,66,23);c.interactionManager.interactBlock(c.player,Hand.MAIN_HAND,new BlockHitResult(button.toCenterPos(),Direction.UP,button,false));}
            if(tick==215)server(c,w->{if(RoboMuseum.replays(w).stream().filter(e->e.stage()==2&&e.playing()).count()!=2)throw new IllegalStateException("Player right-click did not start the exhibit");report.addProperty("playerButtonInteraction",true);w.getPlayers().getFirst().changeGameMode(GameMode.SPECTATOR);});
            if(tick==225)camera(c,new Vec3d(18,68,23),new Vec3d(18,67.2,15));
            if(tick==255)capture(c,"museum-squat.png");
            if(tick==275){camera(c,new Vec3d(-18,68,-1),new Vec3d(-18,67.6,-10));server(c,w->{RoboMuseum.speed(w,1);RoboMuseum.play(w,3,null);});}
            if(tick==335)capture(c,"museum-turn.png");
            if(tick==355){camera(c,new Vec3d(18,68,-1),new Vec3d(18,67.6,-9));server(c,w->RoboMuseum.play(w,4,null));}
            if(tick==485)capture(c,"museum-history.png");
            if(tick==495){camera(c,new Vec3d(5,68,-33),new Vec3d(0,66,-43));server(c,w->{RoboMuseum.act(w,"reset",null);RoboMuseum.act(w,"live",null);RoboMuseum.act(w,"live",null);});}
            if(tick>=550&&!liveDone&&tick%20==0)server(c,w->{if(liveDone)return;var s=MuseumState.get(w);if(!(w.getEntity(s.live) instanceof RobotEntity e))throw new IllegalStateException("No live G1");physicsMs.add(PhysicsWorld.get(w).lastTickMillis());report.addProperty("livePolicySteps",e.policySteps());report.addProperty("liveUprightCosine",e.uprightCosine());});
            if(tick>=575&&!walkRequested&&tick%10==0)server(c,w->{if(walkRequested)return;
                if(w.getEntitiesByType(MujoBots.ROBOT,e->e.robotId().equals("g1")).size()!=1)throw new IllegalStateException("Repeated activation spawned another live G1");
                var e=(RobotEntity)w.getEntity(MuseumState.get(w).live);
                if(e.policySteps()<100)return; // Warm up for two actual simulation seconds, including cold model loading.
                if(e.uprightCosine()<.8)throw new IllegalStateException("Live G1 not standing stably");
                liveInitialX=e.getX();RoboMuseum.act(w,"walk",null);walkRequested=true;
            });
            if(walkRequested&&!shots.contains("museum-live.png"))capture(c,"museum-live.png");
            // A slow host can render many client ticks during one physics tick. Await the server's actual deadline.
            if(walkRequested&&!liveDone&&tick%10==0)server(c,w->{if(liveDone||!walkRequested)return;var state=MuseumState.get(w);if(state.walkUntil!=0)return;
                var e=(RobotEntity)w.getEntity(state.live);double travel=e.getX()-liveInitialX;report.addProperty("liveForwardTravelMetres",travel);
                if(travel<.25)throw new IllegalStateException("Live G1 did not travel at least .25m");if(e.uprightCosine()<.8)throw new IllegalStateException("Live walking G1 fell");
                double[] requested=e.walkCommand();if(Math.abs(requested[0])>.001)throw new IllegalStateException("Timed walk did not request standing");
                RoboMuseum.act(w,"remove",null);report.addProperty("singleLiveRobotLimit",true);report.addProperty("timedStopRequested",true);liveDone=true;
            });
            if(liveDone){postLiveTicks++;
                if(postLiveTicks==20)server(c,w->{if(!w.getEntitiesByType(MujoBots.ROBOT,e->true).isEmpty())throw new IllegalStateException("Live removal failed");RoboMuseum.play(w,4,null);RoboMuseum.speed(w,.5f);var ids=new JsonArray();for(var e:RoboMuseum.replays(w))ids.add(e.getUuidAsString());report.add("replayUuids",ids);report.addProperty("savedStage",4);report.addProperty("savedSpeed",.5);});
                if(postLiveTicks==40)server(c,w->{RoboMuseum.act(w,"pause",null);var cursors=new JsonObject();for(var e:RoboMuseum.replays(w))cursors.addProperty(e.getUuidAsString(),e.cursor(0));report.add("savedCursors",cursors);savedReady=true;});
                if(postLiveTicks>=60&&savedReady&&captures==0)finish(c);
            }
        }catch(Exception e){failure=e.toString();report.addProperty("status","failed");report.addProperty("error",failure);finish(c);}
    }
    private void reload(MinecraftClient c){
        if(tick==20)server(c,w->{if(MuseumState.get(w).version!=1||RoboMuseum.replays(w).size()!=8)throw new IllegalStateException("Museum save did not restore");
            var actors=RoboMuseum.replays(w);if(actors.stream().filter(e->e.stage()==4&&!e.playing()&&e.speed()==.5f&&e.getCommandTags().contains("museum_paused")).count()!=2)throw new IllegalStateException("Playback state/speed did not restore");
            try{var previous=JsonParser.parseString(Files.readString(c.runDirectory.toPath().resolve("museum-verify.json"))).getAsJsonObject().getAsJsonObject("savedCursors");
                for(var e:actors)if(Math.abs(previous.get(e.getUuidAsString()).getAsDouble()-e.cursor(0))>.02)throw new IllegalStateException("Playback cursor was not preserved");
                report.addProperty("savedCursorRestored",true);
            }catch(java.io.IOException failure){throw new IllegalStateException(failure);}
            var ids=new JsonArray();for(var e:actors)ids.add(e.getUuidAsString());report.add("replayUuids",ids);report.addProperty("restoredStage",4);report.addProperty("restoredSpeed",.5);report.addProperty("noLiveRobotOnReload",MuseumState.get(w).live==null);
            var p=w.getPlayers().getFirst();p.changeGameMode(GameMode.SPECTATOR);
        });
        if(tick==30)camera(c,new Vec3d(18,68,-1),new Vec3d(18,67.6,-9));
        if(tick==80)capture(c,"museum-reloaded.png");
        if(tick==100)server(c,w->{RoboMuseum.speed(w,1);RoboMuseum.play(w,1,null);var p=w.getPlayers().getFirst();p.teleport(w,0,65,31,java.util.Set.of(),180,0);p.changeGameMode(GameMode.ADVENTURE);});
        if(tick>=120&&captures==0)finish(c);
    }
    private void camera(MinecraftClient c,Vec3d eye,Vec3d target){
        Vec3d d=target.subtract(eye.add(0,1.62,0));
        float yaw=(float)Math.toDegrees(Math.atan2(-d.x,d.z)),pitch=(float)-Math.toDegrees(Math.atan2(d.y,Math.hypot(d.x,d.z)));
        server(c,w->w.getPlayers().getFirst().teleport(w,eye.x,eye.y,eye.z,java.util.Set.of(),yaw,pitch));
    }
    private void capture(MinecraftClient c,String name){if(!shots.add(name))return;captures++;
        ScreenshotRecorder.saveScreenshot(c.runDirectory,name,c.getFramebuffer(),text->c.execute(()->captures--));
    }
    private void finish(MinecraftClient c){if(ended)return;ended=true;
        try{if(!report.has("status"))report.addProperty("status",failure==null?"passed":"failed");report.add("clientFpsSamples",fps);report.add("livePhysicsTickMs",physicsMs);
            report.addProperty("framebufferWidth",c.getFramebuffer().textureWidth);report.addProperty("framebufferHeight",c.getFramebuffer().textureHeight);
            var array=new JsonArray();for(String s:shots)array.add(s);report.add("screenshots",array);
            Files.writeString(c.runDirectory.toPath().resolve("museum-"+mode+".json"),new GsonBuilder().setPrettyPrinting().create().toJson(report));
        }catch(Exception e){System.err.println("Museum receipt failed: "+e);}
        c.scheduleStop();
    }
}
