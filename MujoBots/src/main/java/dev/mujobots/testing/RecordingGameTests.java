package dev.mujobots.testing;

import com.google.gson.JsonParser;
import dev.mujobots.MujoBots;
import dev.mujobots.api.PhysicalRobot;
import dev.mujobots.recording.RobotRecordings;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Blocks;
import net.minecraft.entity.Entity;
import net.minecraft.test.TestContext;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Vec3d;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipFile;

/** End-to-end command, native cadence, persistence and physical trajectory export acceptance. */
public final class RecordingGameTests implements FabricGameTest {
    @net.minecraft.test.CustomTestProvider
    public java.util.Collection<net.minecraft.test.TestFunction> installedRobotTests() { return dev.mujobots.testing.PackGameTests.installed(this); }

    private static final int T2_TICK_LIMIT = 290, G1_TICK_LIMIT = 690, REBUILD_TICK_LIMIT = 200;
    private static final int REBUILD_FRAME = 100, REBUILD_FRAMES = 200;

    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room", tickLimit=T2_TICK_LIMIT, batchId="mujobots_recording_t2")
    public void recordsTenSecondsOfPhysicalT2Walk(TestContext context) { record(context, false, 200, T2_TICK_LIMIT); }

    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room", tickLimit=G1_TICK_LIMIT, batchId="mujobots_recording_g1", pack="g1")
    public void recordsThirtySecondsOfPhysicalG1Walk(TestContext context) { record(context, true, 600, G1_TICK_LIMIT); }

    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room", tickLimit=REBUILD_TICK_LIMIT, batchId="mujobots_recording_rebuild")
    public void absoluteRecordingStaysContinuousAcrossSceneRebuild(TestContext context) {
        var world=context.getWorld();var scene=dev.mujocraft.world.PhysicsWorld.get(world);
        BlockPos origin=context.getAbsolutePos(BlockPos.ORIGIN).add(96,0,0);
        List<ChunkPos> forced=forceChunks(world,origin.add(5,4,6));
        for(int x=0;x<24;x++)for(int z=0;z<12;z++)world.setBlockState(origin.add(x,3,z),Blocks.STONE.getDefaultState());
        awaitEntityTicking(world,origin.add(5,4,6),forced);
        var entity=dev.mujobots.api.RobotRegistry.spawnLive(world,"t2",Vec3d.ofBottomCenter(origin.add(5,4,6)),-90);
        Readiness readiness=new Readiness(entity);
        long[] builds={0},buildsAtRebuild={0};Vec3d[] anchor={null},start={null};
        boolean[] recording={false},rebuilt={false};int[] framesAtRebuild={0};
        pollRecording(context,entity,forced,REBUILD_TICK_LIMIT,()->{
            if(!recording[0]) {
                if(!readiness.ready())return false;
                entity.walk(.35,0,0);builds[0]=scene.rebuilds();anchor[0]=scene.anchor();start[0]=entity.getPos();
                RobotRecordings.start(entity);recording[0]=true;
                MujoBots.LOGGER.info("Recording rebuild ready: tick={}, physicsSteps={}, policySteps={}",context.getTick(),entity.physicsSteps(),entity.policySteps());
                return false;
            }
            int captured=RobotRecordings.frameCount(entity);
            if(!rebuilt[0]&&captured>=REBUILD_FRAME) {
                framesAtRebuild[0]=captured;buildsAtRebuild[0]=scene.rebuilds();
                world.setBlockState(origin.add(8,4,1),Blocks.STONE.getDefaultState());scene.markDirty();rebuilt[0]=true;
            }
            if(captured<REBUILD_FRAMES)return false;
            try {
                var result=RobotRecordings.stop(entity,"command");
                context.assertTrue(result.frames()>100,"Loaded robot must produce physical samples");
                context.assertTrue(scene.rebuilds()>builds[0],"Scene must actually rebuild mid-recording");
                context.assertTrue(rebuilt[0]&&scene.rebuilds()>buildsAtRebuild[0]&&result.frames()>framesAtRebuild[0],"Recording must contain samples before and after the triggered rebuild");
                context.assertTrue(scene.anchor().equals(anchor[0]),"Existing shared anchor stays fixed through rebuilds");
                var meta=JsonParser.parseString(Files.readString(RobotRecordings.metadataPath(result.path()))).getAsJsonObject();
                context.assertTrue(meta.get("coordinate_frame").getAsString().equals("mujoco_world_z_up"),"Bridge world frame");
                context.assertTrue(!Path.of(meta.get("model_path").getAsString()).isAbsolute(),"Portable model path");
                try(var zip=new ZipFile(result.path().toFile())) {
                    double[] roots=doubles(zip,"root_pose");long[] steps=longs(zip,"native_step");
                    context.assertTrue(Math.abs(roots[0]-start[0].x)<.1&&Math.abs(roots[1]+start[0].z)<.1
                        &&Math.abs(roots[2]-start[0].y)<.1,"Recorded absolute origin matches Minecraft entity");
                    for(int i=1;i<result.frames();i++) {
                        context.assertTrue(steps[i]-steps[i-1]==10,"No dropped samples during rebuild");
                        double distance=0;for(int axis=0;axis<3;axis++)distance+=Math.pow(roots[7*i+axis]-roots[7*(i-1)+axis],2);
                        context.assertTrue(Math.sqrt(distance)<.1,"No world-position jump at rebuild");
                    }
                }
                MujoBots.LOGGER.info("Recording rebuild acceptance: frames={}, framesAtRebuild={}, buildsBefore={}, buildsAtRebuild={}, buildsAfter={}, path={}",result.frames(),framesAtRebuild[0],builds[0],buildsAtRebuild[0],scene.rebuilds(),result.path());
            }catch(Exception error){MujoBots.LOGGER.error("Rebuild recording acceptance failed",error);throw new IllegalStateException("Rebuild recording acceptance: "+error.getMessage(),error);}
            return true;
        });
    }

    private void record(TestContext context, boolean g1, int durationTicks, int tickLimit) {
        var world = context.getWorld();
        BlockPos origin = Boolean.getBoolean("mujobots.recordingParity")
            ? new BlockPos(g1 ? 192 : 96, -59, 0)
            : context.getAbsolutePos(BlockPos.ORIGIN).add(g1 ? 192 : 96, 0, 0);
        List<ChunkPos> forced=forceChunks(world,origin.add(5,4,8));
        // Keep the whole walk on real, captured Minecraft terrain. No root writes during recording.
        for (int x=0; x<56; x++) for (int z=0; z<16; z++)
            world.setBlockState(origin.add(x,3,z), Blocks.STONE.getDefaultState());
        awaitEntityTicking(world,origin.add(5,4,8),forced);
        Vec3d feet = Vec3d.ofBottomCenter(origin.add(5,4,8));
        Entity entity = g1 ? dev.mujobots.api.RobotRegistry.spawnLive(world,"g1", feet, -90) : dev.mujobots.api.RobotRegistry.spawnLive(world,"t2", feet, -90);
        PhysicalRobot robot = (PhysicalRobot) entity;
        Path[] path = {null}; double[] startX = {0};
        Readiness readiness=new Readiness(robot);boolean[] recording={false};
        int expected = durationTicks * 5 / 2;
        var source = world.getServer().getCommandSource().withWorld(world).withPosition(feet);
        pollRecording(context,entity,forced,tickLimit,()->{
            if(!recording[0]) {
                if(!readiness.ready())return false;
                context.assertTrue(robot.uprightCosine() > .7, "Robot must stand before recording");
                if (g1) ((dev.mujobots.entity.RobotEntity) entity).walk(.35,0,0);
                else ((dev.mujobots.entity.RobotEntity) entity).walk(.35,0,0);
                startX[0] = entity.getX();
                // Start through the nearest-target command, exercising the real dispatcher.
                context.assertTrue(command(source, "mujobots record start") == 1, "Start command");
                recording[0]=true;
                MujoBots.LOGGER.info("Recording {} ready: tick={}, physicsSteps={}, policySteps={}",g1?"G1":"T2",context.getTick(),robot.physicsSteps(),robot.policySteps());
                return false;
            }
            if(RobotRecordings.frameCount(entity)<expected)return false;
            context.assertTrue(command(source,
                "mujobots record stop " + entity.getUuidAsString()) == 1, "Stop with explicit UUID selector");
            try {
                Path directory = world.getServer().getSavePath(net.minecraft.util.WorldSavePath.ROOT).resolve("mujobots/recordings");
                try (var files = Files.list(directory)) {
                    path[0] = files.filter(p -> p.getFileName().toString().startsWith((g1 ? "g1-" : "t2-") + entity.getUuidAsString().substring(0,8)))
                        .filter(p -> p.toString().endsWith(".npz")).findFirst().orElseThrow();
                }
                var meta = JsonParser.parseString(Files.readString(RobotRecordings.metadataPath(path[0]))).getAsJsonObject();
                context.assertTrue(meta.get("format_version").getAsInt()==2 && meta.get("source").getAsString().equals("sim"), "Versioned sim provenance");
                context.assertTrue(!Path.of(meta.get("model_path").getAsString()).isAbsolute(),"No local filesystem path in shared metadata");
                context.assertTrue(meta.get("coordinate_frame").getAsString().equals("mujoco_world_z_up"),"Absolute bridge coordinates");
                for (String names : new String[]{"joint_names","body_names","foot_names"}) {
                    String[] actual=meta.getAsJsonArray(names).asList().stream().map(v->v.getAsString()).toArray(String[]::new);
                    context.assertTrue(java.util.Arrays.equals(actual,dev.mujobots.recording.RecordingLayout.orderedNames(actual,
                        dev.mujobots.recording.RecordingLayout.nameOrder(actual))), "Sorted "+names);
                }
                context.assertTrue(g1 ? meta.getAsJsonObject("reference").get("name").getAsString().equals("walk")
                    : meta.get("reference").isJsonNull(), "Reference clip for G1; explicit null for T2");
                int frames = meta.get("frame_count").getAsInt();
                context.assertTrue(Math.abs(frames - expected) <= 10, "Actual 50 Hz frames: " + frames + " expected " + expected);
                try (ZipFile zip = new ZipFile(path[0].toFile())) {
                    context.assertTrue(zip.size() == meta.getAsJsonObject("fields").size(), "Every NPZ array documented");
                    for (var entries = zip.entries(); entries.hasMoreElements();) {
                        var entry = entries.nextElement();
                        byte[] bytes = zip.getInputStream(entry).readAllBytes();
                        int header = (bytes[8]&255) | (bytes[9]&255)<<8;
                        String description = new String(bytes,10,header,StandardCharsets.US_ASCII);
                        ByteBuffer values = ByteBuffer.wrap(bytes,10+header,bytes.length-10-header).order(ByteOrder.LITTLE_ENDIAN);
                        if (description.contains("<f8")) while (values.hasRemaining()) context.assertTrue(Double.isFinite(values.getDouble()), "Finite " + entry.getName());
                        else if (description.contains("<f4")) while (values.hasRemaining()) context.assertTrue(Float.isFinite(values.getFloat()), "Finite " + entry.getName());
                    }
                    double[] root = doubles(zip,"root_pose"), time = doubles(zip,"time");
                    double[] referenceFrames=doubles(zip,"reference_frame");
                    long[] referenceIds=longs(zip,"reference_id");
                    context.assertTrue(g1 ? referenceIds[0]>=0 && referenceFrames[0]==meta.getAsJsonObject("reference").get("frame_offset").getAsDouble()
                        : referenceIds[0]==-1 && referenceFrames[0]==-1, "Reference arrays align with the inference phase");
                    if(g1)context.assertTrue(referenceFrames[frames-1]>referenceFrames[0], "Clip phase advances during WALK");
                    double[] actions=floats(zip,"action"), nativeAction=robot.lastPolicyAction();
                    int[] order=dev.mujobots.recording.RecordingLayout.nameOrder(robot.recordingLayout().joints());
                    for(int i=0;i<order.length;i++)context.assertTrue(actions[actions.length-order.length+i]==(float)nativeAction[order[i]], "Sorted action column "+i);
                    long[] steps = longs(zip,"native_step");
                    context.assertTrue(root[root.length-7]-root[0] > .5, "Recorded root must physically move forward");
                    for (int i=1;i<frames;i++) {
                        context.assertTrue(steps[i]-steps[i-1] == 10, "Actual ten-step control cadence");
                        context.assertTrue(Math.abs(time[i]-time[i-1]-.02) < 1e-8, "Native simulation timestamps");
                    }
                    double[] contacts = doubles(zip,"foot_wrench");
                    context.assertTrue(java.util.Arrays.stream(contacts).anyMatch(v -> Math.abs(v)>1), "Actual nonzero terrain contact");
                }
                context.assertTrue(entity.getX()-startX[0] > .5, "Physical robot moved forward");
                MujoBots.LOGGER.info("Recording acceptance {}: frames={}, displacement={}, path={}",g1?"G1":"T2",frames,entity.getX()-startX[0],path[0].toAbsolutePath());
            } catch (Exception failure) { throw new IllegalStateException("Recording acceptance failed",failure); }
            return true;
        });
    }

    /** Forced chunks become entity-ticking asynchronously; only native progress establishes readiness. */
    private static final class Readiness {
        private final PhysicalRobot robot;
        private final long initialPhysicsSteps;
        private long physicsSteps,policySteps;
        private int advancingTicks;
        Readiness(PhysicalRobot robot) {
            this.robot=robot;initialPhysicsSteps=physicsSteps=robot.physicsSteps();policySteps=robot.policySteps();
        }
        boolean ready() {
            long nextPhysics=robot.physicsSteps(),nextPolicy=robot.policySteps();
            advancingTicks=nextPhysics>physicsSteps&&nextPolicy>policySteps?advancingTicks+1:0;
            physicsSteps=nextPhysics;policySteps=nextPolicy;
            // Retain the old two-second settling interval, measured in actual 2 ms steps.
            return nextPhysics-initialPhysicsSteps>=1000&&advancingTicks>=3;
        }
    }

    private static List<ChunkPos> forceChunks(ServerWorld world,BlockPos position) {
        var centre=new ChunkPos(position);List<ChunkPos> forced=new ArrayList<>();
        for(int x=centre.x-1;x<=centre.x+1;x++)for(int z=centre.z-1;z<=centre.z+1;z++) {
            var chunk=new ChunkPos(x,z);
            if(!world.getForcedChunks().contains(chunk.toLong())){world.setChunkForced(x,z,true);forced.add(chunk);}
        }
        return forced;
    }

    private static void awaitEntityTicking(ServerWorld world,BlockPos position,List<ChunkPos> forced) {
        try {
            // FULL chunks can still have HIDDEN entity sections. Finish vanilla's
            // ticket/loading callbacks before spawning so ENTITY_LOAD registers
            // the robot normally; an empty scene can otherwise race the tickLimit.
            world.getServer().runTasks(()->{
                world.getChunkManager().executeQueuedTasks();
                return world.shouldTickEntity(position);
            });
        } catch(RuntimeException|Error failure) {
            for(var chunk:forced)world.setChunkForced(chunk.x,chunk.z,false);
            throw failure;
        }
    }

    @FunctionalInterface private interface RecordingTick { boolean run() throws Exception; }

    private static void pollRecording(TestContext context,Entity entity,List<ChunkPos> forced,int tickLimit,RecordingTick tick) {
        boolean[] finished={false};
        Runnable cleanup=()->{
            try{RobotRecordings.flushSafely(entity,"robot_unload");}
            finally{entity.discard();for(var chunk:forced)context.getWorld().setChunkForced(chunk.x,chunk.z,false);}
        };
        context.runAtEveryTick(()->{
            if(finished[0])return;
            try {
                if(tick.run()) {
                    finished[0]=true;cleanup.run();context.complete();
                } else if(context.getTick()>=tickLimit-1) {
                    // Last poll before vanilla's unchanged timeout; do not complete the test.
                    finished[0]=true;cleanup.run();
                }
            } catch(Exception failure) {
                finished[0]=true;cleanup.run();
                if(failure instanceof RuntimeException runtime)throw runtime;
                throw new IllegalStateException("Recording acceptance failed",failure);
            }
        });
    }

    private static int command(net.minecraft.server.command.ServerCommandSource source, String text) {
        try { return source.getServer().getCommandManager().getDispatcher().execute(text, source); }
        catch (com.mojang.brigadier.exceptions.CommandSyntaxException failure) { throw new IllegalStateException(failure); }
    }

    private static ByteBuffer payload(ZipFile zip,String name) throws Exception {
        byte[] bytes=zip.getInputStream(zip.getEntry(name+".npy")).readAllBytes();
        int header=(bytes[8]&255)|(bytes[9]&255)<<8;
        return ByteBuffer.wrap(bytes,10+header,bytes.length-10-header).order(ByteOrder.LITTLE_ENDIAN);
    }
    private static double[] doubles(ZipFile zip,String name) throws Exception {
        var data=payload(zip,name);double[] out=new double[data.remaining()/8];for(int i=0;i<out.length;i++)out[i]=data.getDouble();return out;
    }
    private static double[] floats(ZipFile zip,String name) throws Exception {
        var data=payload(zip,name);double[] out=new double[data.remaining()/4];for(int i=0;i<out.length;i++)out[i]=data.getFloat();return out;
    }
    private static long[] longs(ZipFile zip,String name) throws Exception {
        var data=payload(zip,name);long[] out=new long[data.remaining()/8];for(int i=0;i<out.length;i++)out[i]=data.getLong();return out;
    }
}
