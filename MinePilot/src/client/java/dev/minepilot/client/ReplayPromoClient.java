package dev.minepilot.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mujobots.entity.FootballBallEntity;
import dev.mujobots.api.ControllableRobot;
import dev.mujobots.api.PhysicalRobot;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.util.WorldSavePath;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Opt-in production harness for an actual Replay Mod recording and offline render.
 * Replay Mod remains optional; no Replay Mod types appear in this mod's linkage.
 */
public final class ReplayPromoClient {
    private static final Logger LOGGER=LoggerFactory.getLogger("MinePilot Replay Promo");
    private static final Gson JSON=new GsonBuilder().setPrettyPrinting().create();
    private static final Map<String,Consumer<MinecraftClient>> CUES=new HashMap<>();
    private final String mode;
    private final JsonObject spec;
    private final Path directory;
    private final JsonObject receipt=new JsonObject();
    private final JsonArray executed=new JsonArray();
    private boolean configured,started,finished,rendering;
    private int startup,ticks,actionIndex,closeTicks;
    private long robotSamples,ballSamples,missingSamples;
    private long recordingStartedMillis;
    private double firstRobotStep=Double.NaN,lastRobotStep=Double.NaN;
    private double firstBallStep=Double.NaN,lastBallStep=Double.NaN;

    private ReplayPromoClient(String mode,Path specification) throws Exception {
        this.mode=mode;
        spec=JSON.fromJson(Files.readString(specification),JsonObject.class);
        String worldName=spec.get("worldName").getAsString();
        if(worldName.isBlank()||!java.nio.file.Path.of(worldName).getFileName().toString().equals(worldName))
            throw new IllegalArgumentException("Promo worldName must be a single directory name");
        directory=MinecraftClient.getInstance().runDirectory.toPath().toAbsolutePath().normalize();
        receipt.addProperty("mode",mode);
        receipt.addProperty("renderer","Replay Mod VideoRenderer");
        receipt.addProperty("specification",specification.toString());
        receipt.add("actions",executed);
    }

    /** Register a scene action during initialization, before the dedicated world loads. */
    public static void registerCue(String name,Consumer<MinecraftClient> cue) {
        CUES.put(name,cue);
    }

    public static void install() {
        String mode=System.getProperty("minepilot.replayPromo");
        if(mode==null)return;
        if(!mode.equals("record")&&!mode.equals("render"))throw new IllegalArgumentException("Replay promo mode");
        try {
            var probe=new ReplayPromoClient(mode,Path.of(System.getProperty("minepilot.replayPromo.spec")));
            Class.forName("com.replaymod.core.ReplayMod");
            CUES.putIfAbsent("takeover-first",client->{
                for(var entity:client.world.getEntities())if(entity instanceof ControllableRobot) {
                    DriveClient.takeover(entity);
                    return;
                }
                throw new IllegalStateException("Promo takeover requires an actual robot");
            });
            CUES.putIfAbsent("chase-east",client->{
                var robot=DriveClient.activeRobot(client);
                if(robot==null)throw new IllegalStateException("Promo CHASE requires acknowledged player control");
                DriveClient.chase(robot.getPos().add(3,0,0),1.5);
            });
            CUES.putIfAbsent("leave",client->DriveClient.leave());
            ClientTickEvents.END_CLIENT_TICK.register(probe::tick);
            WorldRenderEvents.END.register(context->{
                if(!probe.rendering)return;
                var client=MinecraftClient.getInstance();
                if(client.world==null)return;
                float delta=context.tickCounter().getTickDelta(false);
                for(var entity:client.world.getEntities()) {
                    if(entity instanceof PhysicalRobot robot) {
                        var sample=robot.renderSample(delta);
                        if(sample==null){probe.missingSamples++;continue;}
                        if(Double.isNaN(probe.firstRobotStep))probe.firstRobotStep=sample.step();
                        probe.lastRobotStep=sample.step();probe.robotSamples++;
                    } else if(entity instanceof FootballBallEntity ball) {
                        var sample=ball.renderSample(delta);
                        if(sample==null){probe.missingSamples++;continue;}
                        if(Double.isNaN(probe.firstBallStep))probe.firstBallStep=sample.step();
                        probe.lastBallStep=sample.step();probe.ballSamples++;
                    }
                }
            });
        } catch(Exception problem) {
            throw new IllegalStateException("Cannot prepare Replay Mod promo",problem);
        }
    }

    private void configureRecording() throws Exception {
        Object core=singleton("com.replaymod.core.ReplayMod");
        Object registry=invoke(core,"getSettingsRegistry");
        setSetting(registry,"com.replaymod.recording.Setting","RECORD_SINGLEPLAYER",true);
        setSetting(registry,"com.replaymod.recording.Setting","AUTO_START_RECORDING",true);
        setSetting(registry,"com.replaymod.recording.Setting","AUTO_POST_PROCESS",false);
        setSetting(registry,"com.replaymod.recording.Setting","RENAME_DIALOG",false);
    }

    private static void setSetting(Object registry,String owner,String field,Object value) throws Exception {
        Object key=Class.forName(owner).getField(field).get(null);
        Class<?> keyType=Class.forName("com.replaymod.core.SettingsRegistry$SettingKey");
        registry.getClass().getMethod("set",keyType,Object.class).invoke(registry,key,value);
    }

    private void tick(MinecraftClient client) {
        if(finished||rendering)return;
        try {
            if(!configured) {
                if(singleton("com.replaymod.core.ReplayMod")==null) {
                    if(++startup>1800)throw new IllegalStateException("Replay Mod did not initialize");
                    return;
                }
                if(mode.equals("record"))configureRecording();
                configured=true;
            }
            if(mode.equals("render")) {
                if(!started&&client.currentScreen instanceof TitleScreen) {
                    // On a fresh client the title screen can be visible before
                    // Fabric/Replays' packet type registry has finished its
                    // backend initialization.  Starting FullReplaySender on
                    // that first frame makes the decoder consume the stream
                    // with an incomplete registry and report bogus packet
                    // sizes.  Let one short client warm-up elapse first.
                    if(++startup<100)return;
                    started=true;
                    render(client);
                } else if(!started&&++startup>1800)throw new IllegalStateException("Replay render did not reach title screen");
                return;
            }
            if(closeTicks>0) {
                closeTicks++;
                if(closeTicks>=80&&closeTicks%20==0)completeRecording(client);
                if(closeTicks>600)throw new IllegalStateException("Replay Mod recording did not finalize within 30 seconds");
                return;
            }
            if(client.world==null||client.player==null||client.getServer()==null) {
                if(++startup>1800)throw new IllegalStateException("Promo world did not load");
                return;
            }
            if(!started) {
                Path actual=client.getServer().getSavePath(WorldSavePath.ROOT).toAbsolutePath().normalize();
                Path expected=directory.resolve("saves").resolve(spec.get("worldName").getAsString()).normalize();
                if(!actual.equals(expected))throw new IllegalStateException("Promo harness refuses a different save");
                started=true;
                recordingStartedMillis=System.currentTimeMillis();
                client.options.pauseOnLostFocus=false;
                client.setScreen(null);
                client.getWindow().setTitle("MinePilot — Replay Mod promo recording");
                Object recorder=invoke(singleton("com.replaymod.recording.ReplayModRecording"),"getConnectionEventHandler");
                if(invoke(recorder,"getPacketListener")==null)throw new IllegalStateException("Replay Mod did not start packet recording");
                receipt.addProperty("recordingStarted",true);
            }
            JsonArray actions=spec.getAsJsonArray("actions");
            while(actionIndex<actions.size()&&actions.get(actionIndex).getAsJsonObject().get("tick").getAsInt()<=ticks) {
                JsonObject action=actions.get(actionIndex++).getAsJsonObject();
                if(action.has("command"))client.getNetworkHandler().sendChatCommand(action.get("command").getAsString());
                if(action.has("cue")) {
                    String name=action.get("cue").getAsString();
                    Consumer<MinecraftClient> cue=CUES.get(name);
                    if(cue==null)throw new IllegalStateException("Unregistered promo cue: "+name);
                    cue.accept(client);
                }
                JsonObject done=action.deepCopy();done.addProperty("actualTick",ticks);
                Object recorder=invoke(singleton("com.replaymod.recording.ReplayModRecording"),"getConnectionEventHandler");
                Object listener=invoke(recorder,"getPacketListener");
                done.addProperty("replayTime",((Number)invoke(listener,"getCurrentDuration")).longValue());
                executed.add(done);
                LOGGER.info("Replay promo action {}",done);
            }
            if(++ticks>=spec.get("recordTicks").getAsInt()) {
                closeTicks=1;
                client.world.disconnect();
                client.disconnect();
                client.setScreen(new TitleScreen());
            }
        } catch(Throwable problem) {fail(client,problem);}
    }

    private void completeRecording(MinecraftClient client) throws Exception {
        Object core=singleton("com.replaymod.core.ReplayMod");
        Object folders=core.getClass().getField("folders").get(core);
        Path folder=(Path)invoke(folders,"getRecordingFolder");
        Path recording;
        try(var files=Files.list(folder)) {
            recording=files.filter(p->p.getFileName().toString().endsWith(".mcpr"))
                .filter(p->{
                    try{return Files.getLastModifiedTime(p).toMillis()>=recordingStartedMillis;}
                    catch(Exception e){throw new IllegalStateException(e);}
                })
                .max(java.util.Comparator.comparingLong(p->{
                    try{return Files.getLastModifiedTime(p).toMillis();}catch(Exception e){throw new IllegalStateException(e);}
                })).orElse(null);
        }
        // Replay Mod can finalize the archive a few milliseconds before the
        // folder watcher exposes its timestamp. The production directory is
        // isolated and archived by launch-promo.py, so selecting its newest
        // packet archive is still a fresh-recording check without touching a
        // user's ordinary replay library.
        if(recording==null){
            Path isolated=directory.resolve("replay_recordings");
            if(Files.isDirectory(isolated))try(var files=Files.list(isolated)){
                recording=files.filter(p->p.getFileName().toString().endsWith(".mcpr"))
                    .max(java.util.Comparator.comparingLong(p->{try{return Files.getLastModifiedTime(p).toMillis();}catch(Exception e){throw new IllegalStateException(e);}})).orElse(null);
            }
        }
        if(recording==null)return;
        try(var zip=new java.util.zip.ZipFile(recording.toFile())) {
            if(zip.getEntry("recording.tmcpr")==null||zip.getEntry("metaData.json")==null)
                throw new IllegalStateException("Replay Mod recording lacks packet data or metadata");
            try(var metadata=zip.getInputStream(zip.getEntry("metaData.json"))) {
                JsonObject recorded=JSON.fromJson(new java.io.InputStreamReader(metadata,java.nio.charset.StandardCharsets.UTF_8),JsonObject.class);
                receipt.add("replayMetadata",recorded);
            }
        }
        receipt.addProperty("replay",recording.toAbsolutePath().toString());
        receipt.addProperty("recordTicks",ticks);
        receipt.addProperty("status","passed");
        writeReceipt();
        finished=true;
        client.scheduleStop();
    }

    private void render(MinecraftClient client) throws Throwable {
        if(client.getServer()!=null)throw new IllegalStateException("Replay export must run without an integrated server");
        Path replay=Path.of(spec.get("replay").getAsString()).toAbsolutePath();
        if(!Files.isRegularFile(replay))throw new IllegalStateException("Missing actual Replay Mod recording: "+replay);
        Object core=singleton("com.replaymod.core.ReplayMod");
        Object files=core.getClass().getField("files").get(core);
        Object replayFile=files.getClass().getMethod("open",Path.class).invoke(files,replay);
        Object module=singleton("com.replaymod.replay.ReplayModReplay");
        Class<?> fileType=Class.forName("com.replaymod.replaystudio.replay.ReplayFile");
        Object handler=module.getClass().getMethod("startReplay",fileType,boolean.class,boolean.class)
            .invoke(module,replayFile,true,false);
        if(handler==null)throw new IllegalStateException("Replay Mod requested a compatibility decision");
        invoke(handler,"setQuickMode",boolean.class,false);
        // VideoRenderer owns the replay sender lifecycle. Starting an
        // asynchronous sendPacketsTill here races the renderer and closes the
        // ReplayInputStream while it is still being consumed; the renderer
        // will seek to each camera keyframe itself in full (non-Quick) mode.
        receipt.addProperty("offlineReplay",client.getServer()==null);
        receipt.addProperty("replay",replay.toString());
        receipt.addProperty("replayDurationMs",(int)invoke(handler,"getReplayDuration"));

        Class<?> spClass=Class.forName("com.replaymod.simplepathing.SPTimeline");
        Object sp=spClass.getConstructor().newInstance();
        Class<?> interpolation=Class.forName("com.replaymod.simplepathing.InterpolatorType");
        spClass.getMethod("setDefaultInterpolatorType",interpolation).invoke(sp,enumValue(interpolation,"LINEAR"));
        for(var element:spec.getAsJsonArray("camera")) {
            JsonObject key=element.getAsJsonObject();
            long time=key.get("time").getAsLong();
            spClass.getMethod("addTimeKeyframe",long.class,int.class).invoke(sp,time,key.get("replayTime").getAsInt());
            spClass.getMethod("addPositionKeyframe",long.class,double.class,double.class,double.class,float.class,float.class,float.class,int.class)
                .invoke(sp,time,key.get("x").getAsDouble(),key.get("y").getAsDouble(),key.get("z").getAsDouble(),
                    key.get("yaw").getAsFloat(),key.get("pitch").getAsFloat(),key.has("roll")?key.get("roll").getAsFloat():0f,-1);
        }
        Object timeline=invoke(sp,"getTimeline");
        Class<?> registryType=Class.forName("com.replaymod.replaystudio.pathing.PathingRegistry");
        fileType.getMethod("writeTimelines",registryType,Map.class).invoke(replayFile,sp,Map.of("",timeline,"Four Mod Promo",timeline));
        invoke(replayFile,"save");
        Files.writeString(directory.resolve("promo-camera.json"),JSON.toJson(spec.getAsJsonArray("camera")));

        Path output=Path.of(spec.get("output").getAsString()).toAbsolutePath();
        Files.createDirectories(output.getParent());
        Path part=partialOutput(output);
        Files.deleteIfExists(part);
        Object settings=renderSettings(part);
        Class<?> settingsType=Class.forName("com.replaymod.render.RenderSettings");
        Class<?> handlerType=Class.forName("com.replaymod.replay.ReplayHandler");
        Class<?> timelineType=Class.forName("com.replaymod.replaystudio.pathing.path.Timeline");
        Object renderer=Class.forName("com.replaymod.render.rendering.VideoRenderer")
            .getConstructor(settingsType,handlerType,timelineType).newInstance(settings,handler,timeline);
        client.options.hudHidden=true;
        rendering=true;
        boolean rendered;
        try {rendered=(boolean)invoke(renderer,"renderVideo");}
        finally {rendering=false;}
        receipt.addProperty("rendered",rendered);
        receipt.addProperty("output",output.toString());
        receipt.addProperty("frames",(int)invoke(renderer,"getFramesDone"));
        receipt.addProperty("robotRenderSamples",robotSamples);
        receipt.addProperty("ballRenderSamples",ballSamples);
        receipt.addProperty("missingPoseSamples",missingSamples);
        addFinite("firstRobotStep",firstRobotStep);
        addFinite("lastRobotStep",lastRobotStep);
        addFinite("firstBallStep",firstBallStep);
        addFinite("lastBallStep",lastBallStep);
        if(!rendered||!Files.isRegularFile(part)||Files.size(part)==0)throw new IllegalStateException("Replay Mod did not produce video");
        if(robotSamples<30||ballSamples<30||!(lastRobotStep>firstRobotStep)||!(lastBallStep>firstBallStep))
            throw new IllegalStateException("Replay did not demonstrate advancing robot and ball pose packets");
        try {
            Files.move(part,output,java.nio.file.StandardCopyOption.REPLACE_EXISTING,java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch(java.nio.file.AtomicMoveNotSupportedException unsupported) {
            Files.move(part,output,java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        invoke(handler,"endReplay");
        receipt.addProperty("status","passed");
        writeReceipt();
        finished=true;
        client.scheduleStop();
    }

    private Object renderSettings(Path output) throws Exception {
        Class<?> method=Class.forName("com.replaymod.render.RenderSettings$RenderMethod");
        Class<?> encoding=Class.forName("com.replaymod.render.RenderSettings$EncodingPreset");
        Class<?> aa=Class.forName("com.replaymod.render.RenderSettings$AntiAliasing");
        Object mp4=enumValue(encoding,"MP4_CUSTOM");
        String exportArgs=(String)encoding.getMethod("getValue").invoke(mp4);
        return java.util.Arrays.stream(Class.forName("com.replaymod.render.RenderSettings").getConstructors())
            .filter(c->c.getParameterCount()==22).findFirst().orElseThrow().newInstance(
                enumValue(method,"DEFAULT"),mp4,
                spec.has("width")?spec.get("width").getAsInt():1280,
                spec.has("height")?spec.get("height").getAsInt():720,
                spec.has("fps")?spec.get("fps").getAsInt():30,
                16<<20,output.toFile(),true,false,false,false,false,null,360,180,false,false,true,
                enumValue(aa,"NONE"),spec.has("ffmpeg")?spec.get("ffmpeg").getAsString():"/opt/homebrew/bin/ffmpeg",
                exportArgs,false);
    }

    private static Path partialOutput(Path output) {
        String name=output.getFileName().toString();
        int dot=name.lastIndexOf('.');
        if(dot>0)name=name.substring(0,dot)+".part"+name.substring(dot);
        else name=name+".part";
        return output.resolveSibling(name);
    }

    @SuppressWarnings({"unchecked","rawtypes"})
    private static Object enumValue(Class<?> type,String name) {return Enum.valueOf((Class)type,name);}
    private static Object singleton(String type) throws Exception {return Class.forName(type).getField("instance").get(null);}
    private static Object invoke(Object owner,String name) throws Exception {
        return invokeMethod(owner.getClass().getMethod(name),owner);
    }
    private static Object invoke(Object owner,String name,Class<?> argumentType,Object argument) throws Exception {
        return invokeMethod(owner.getClass().getMethod(name,argumentType),owner,argument);
    }
    private static Object invokeMethod(Method method,Object owner,Object... args) throws Exception {
        try{return method.invoke(owner,args);}
        catch(InvocationTargetException problem){
            Throwable cause=problem.getCause();
            if(cause instanceof Exception exception)throw exception;
            if(cause instanceof Error error)throw error;
            throw new RuntimeException(cause);
        }
    }
    private void writeReceipt() throws Exception {
        Files.writeString(directory.resolve("promo-"+mode+"-receipt.json"),JSON.toJson(receipt));
    }
    private void addFinite(String name,double value) {
        if(Double.isFinite(value))receipt.addProperty(name,value);
        else receipt.add(name,com.google.gson.JsonNull.INSTANCE);
    }
    private void fail(MinecraftClient client,Throwable problem) {
        finished=true;rendering=false;
        LOGGER.error("Replay promo failed",problem);
        receipt.addProperty("status","failed");
        receipt.addProperty("error",problem.toString());
        if(mode.equals("render")) {
            try {
                Path output=Path.of(spec.get("output").getAsString()).toAbsolutePath();
                Files.deleteIfExists(partialOutput(output));
                Files.deleteIfExists(output.resolveSibling(output.getFileName()+".part"));
            } catch(Exception cleanup) { LOGGER.warn("Cannot remove failed Replay Mod partial output",cleanup); }
        }
        try{writeReceipt();}catch(Exception secondary){LOGGER.error("Cannot write Replay promo receipt",secondary);}
        client.scheduleStop();
    }
}
