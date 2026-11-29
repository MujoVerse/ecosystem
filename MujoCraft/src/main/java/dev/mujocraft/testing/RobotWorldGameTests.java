package dev.mujocraft.testing;

import dev.mujocraft.api.PhysicsParticipant;
import dev.mujocraft.api.RobotModel;
import dev.mujocraft.physics.Frames;
import dev.mujocraft.physics.PhysicsBackend;
import dev.mujocraft.world.PhysicsWorld;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Blocks;
import net.minecraft.test.GameTest;
import net.minecraft.test.TestContext;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/** Exercises a robot-only shared world through the real Minecraft server scheduler. */
public final class RobotWorldGameTests implements FabricGameTest {
    @GameTest(templateName = "mujocraft:test_room", tickLimit = 140)
    public void robotOnlyTerrainAndPolicyClockSurviveRebuild(TestContext context) throws IOException {
        Path model = Files.createTempFile("mujocraft-articulated-gametest-", ".xml");
        Files.writeString(model, """
            <mujoco><worldbody><body name="root"><freejoint name="root_joint"/>
              <geom type="sphere" size="0.2" mass="1" friction="0.8 0.005 0.0001"/>
              <body name="arm" pos="0 0 .3"><joint name="hinge" axis="0 1 0" damping="1"/>
                <geom type="capsule" size=".025 .1" mass=".05" contype="0" conaffinity="0"/>
              </body></body></worldbody><actuator><motor name="motor" joint="hinge"/></actuator></mujoco>
            """);
        var world = context.getWorld();
        BlockPos origin = context.getAbsolutePos(BlockPos.ORIGIN);
        for (int x = 0; x < 5; x++) for (int z = 0; z < 5; z++) {
            world.setBlockState(origin.add(x, 2, z), Blocks.STONE.getDefaultState());
        }
        Probe robot = new Probe(model, Vec3d.ofBottomCenter(origin.add(2, 5, 2)));
        PhysicsWorld physics = PhysicsWorld.get(world);
        physics.register(robot);
        physics.prepareScene();
        long[] observed={0,-1};double[] lastTime={Double.NaN};boolean[] listenerValid={true};
        AutoCloseable listener=PhysicsWorld.addStepListener((owningWorld,backend,index,time)->{
            if(owningWorld!=world)return;
            listenerValid[0]&=world.getServer().isOnThread()&&physics.substeps()==index
                &&robot.steps==observed[0]+1&&backend.time()==time;
            if(observed[0]>0)listenerValid[0]&=index==observed[1]+1&&Math.abs(time-lastTime[0]-.002)<1e-8;
            observed[0]++;observed[1]=index;lastTime[0]=time;
        });
        context.waitAndRun(60, () -> {
            context.assertTrue(Math.abs(robot.position.y - (origin.getY() + 3.2)) < .035,
                "A robot without structure entities must land on actual Minecraft terrain; y=" + robot.position.y);
            context.assertTrue(robot.steps > 0 && robot.steps % 25 == 0,
                "The shared world must advance 25 physics substeps per game tick");
            context.assertTrue(robot.inferences == (robot.steps + 9) / 10,
                "50 Hz scheduling must continue through 25-substep game tick boundaries");
            context.assertTrue(robot.initializations == 1, "Initial joint setup must run once");
            long steps = robot.steps;
            int builds = robot.rebuilds;
            // Force real terrain recomposition without touching the robot's floor.
            world.setBlockState(origin.add(4, 3, 4), Blocks.STONE.getDefaultState());
            context.waitAndRun(5, () -> {
                context.assertTrue(robot.rebuilds > builds, "A terrain edit must recompose the shared scene");
                context.assertTrue(robot.initializations == 1, "Terrain edits must not rerun robot initialization");
                context.assertTrue(robot.steps > steps && robot.inferences == (robot.steps + 9) / 10,
                    "Controller history and frequency must continue across scene rebuild");
                context.assertTrue(Math.abs(robot.position.y - (origin.getY() + 3.2)) < .035,
                    "Rebuilding terrain must retain contact and pose");
                context.assertTrue(listenerValid[0]&&observed[0]==robot.steps,"One server-thread pre-integration listener per step, after controls, including rebuild");
                try{listener.close();}catch(Exception failure){throw new IllegalStateException(failure);}
                physics.unregister(robot);
                try { Files.deleteIfExists(model); }
                catch (IOException failure) { throw new IllegalStateException(failure); }
                context.complete();
            });
        });
    }

    private static final class Probe implements PhysicsParticipant {
        private final UUID id = UUID.randomUUID();
        private final RobotModel model;
        private Vec3d position;
        private long steps;
        private long inferences;
        private int initializations;
        private int rebuilds;

        private Probe(Path path, Vec3d position) {
            model = new RobotModel("test_" + id.toString().replace('-', '_') + "_", path, "root");
            this.position = position;
        }
        @Override public UUID physicsId() { return id; }
        @Override public RobotModel model() { return model; }
        @Override public Box physicsBounds() { return new Box(position.subtract(.4, .4, .4), position.add(.4, .6, .4)); }
        @Override public void initialize(PhysicsBackend physics, Vec3d anchor) {
            double[] p = Frames.toMujoco(position.x - anchor.x, position.y - anchor.y, position.z - anchor.z);
            physics.setState(model.prefix() + "root", new double[]{p[0], p[1], p[2], 1, 0, 0, 0, 0, 0, 0, 0, 0, 0});
            initializations++;
        }
        @Override public void afterRebuild(PhysicsBackend physics, Vec3d anchor) { rebuilds++; }
        @Override public void beforeStep(PhysicsBackend physics, long substep) {
            if (steps % 10 == 0) inferences++;
            physics.controls(new String[]{model.prefix() + "motor"}, new double[]{0});
            steps++;
        }
        @Override public void afterTick(PhysicsBackend physics, Vec3d anchor) {
            double[] p = physics.bodyPoses(new String[]{model.prefix() + "root"});
            double[] mc = Frames.toMinecraft(p[0], p[1], p[2]);
            position = new Vec3d(mc[0] + anchor.x, mc[1] + anchor.y, mc[2] + anchor.z);
        }
    }
}
