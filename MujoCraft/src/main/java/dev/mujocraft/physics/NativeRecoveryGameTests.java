package dev.mujocraft.physics;

import dev.mujocraft.api.PhysicsParticipant;
import dev.mujocraft.api.RobotModel;
import dev.mujocraft.world.PhysicsWorld;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.test.GameTest;
import net.minecraft.test.TestContext;
import net.minecraft.util.math.*;
import java.nio.file.*;
import java.util.*;

/** The injected fatal is real mju_error after mj_step, in a six-participant pile-up. */
public final class NativeRecoveryGameTests implements FabricGameTest {
    @GameTest(templateName="mujocraft:test_room", tickLimit=80, batchId="f10-singular")
    public void actualSingularHessianRecoversAndServerClockContinues(TestContext context) throws Exception {
        Path file=Files.createTempFile("f10-singular-", ".xml");
        Files.writeString(file,"""
            <mujoco><worldbody><body name="root"><freejoint name="root_joint"/>
            <geom type="box" size=".2 .2 .2" mass="1"/></body></worldbody></mujoco>
            """);
        var world=context.getWorld();var physics=PhysicsWorld.get(world);
        var floor=context.getAbsolutePos(new BlockPos(2,1,2));
        world.setBlockState(floor,net.minecraft.block.Blocks.STONE.getDefaultState());
        UUID id=UUID.randomUUID();var model=new RobotModel("singular_"+id.toString().replace('-','_')+"_",file,"root");
        int[] initializes={0},callbacks={0};
        var participant=new PhysicsParticipant() {
            public UUID physicsId(){return id;}
            public RobotModel model(){return model;}
            public Box physicsBounds(){return new Box(floor).expand(1);}
            public void initialize(PhysicsBackend backend,Vec3d anchor){
                double[] p=Frames.toMujoco(floor.getX()+.5-anchor.x,floor.getY()+1.1-anchor.y,floor.getZ()+.5-anchor.z);
                backend.setState(model.qualified("root"),new double[]{p[0],p[1],p[2],1,0,0,0,0,0,0,0,0,0});initializes[0]++;
            }
            public void beforeStep(PhysicsBackend backend,long step){callbacks[0]++;}
            public void afterTick(PhysicsBackend backend,Vec3d anchor){}
        };
        physics.register(participant);physics.prepareScene();
        long start=physics.substeps(),errors=physics.nativeErrors();double[] time={Double.NaN};NativePhysicsWorld[] backend={null};
        AutoCloseable listener=PhysicsWorld.addStepListener((owner,nativeWorld,step,seconds)->{
            if(owner==world&&backend[0]==null){
                backend[0]=(NativePhysicsWorld)nativeWorld;time[0]=seconds;
                backend[0].makeSingularForTest();physics.markDirty();
            }
        });
        context.waitAndRun(10,()->{
            context.assertTrue(physics.nativeErrors()>errors,"The genuine sparse factorization failure must reach world recovery");
            context.assertTrue(physics.substeps()>start+100&&callbacks[0]>100,"Server ticks must continue after a genuine solver failure");
            context.assertTrue(initializes[0]==1,"The controller must not be reinitialized");
            context.assertTrue(Math.abs(backend[0].time()-time[0]-(physics.substeps()-start)*.002)<1e-7,"Native and shared substep clocks must agree");
            try{listener.close();physics.unregister(participant);Files.delete(file);}catch(Exception e){throw new IllegalStateException(e);}
            context.complete();
        });
    }
    @GameTest(templateName = "mujocraft:test_room", tickLimit = 100, batchId = "f10-recovery")
    public void fatalThenFailedRetryKeepServerAndControllersAlive(TestContext context) throws Exception {
        Path file = Files.createTempFile("f10-recovery-", ".xml");
        Files.writeString(file, """
            <mujoco><worldbody><body name="root"><freejoint name="root_joint"/>
            <geom type="capsule" size=".1 .3" mass="1"/>
            <body name="link" pos="0 0 .3"><joint name="hinge"/>
            <geom type="sphere" size=".1" mass=".1"/></body></body></worldbody>
            <actuator><motor name="motor" joint="hinge"/></actuator></mujoco>
            """);
        var world = context.getWorld(); var physics = PhysicsWorld.get(world);
        Vec3d position = Vec3d.ofCenter(context.getAbsolutePos(new BlockPos(2, 2, 2)));
        var robots = new ArrayList<Probe>();
        for (int i = 0; i < 6; i++) { var robot = new Probe(file, position.add(i * .01, 0, 0)); robots.add(robot); physics.register(robot); }
        physics.prepareScene();
        long errors = physics.nativeErrors(), retries = physics.recoveries(), rebuilds = physics.recoveryRebuilds();
        NativePhysicsWorld[] backend = {null};
        AutoCloseable listener = PhysicsWorld.addStepListener((owner, nativeWorld, step, time) -> {
            if (owner == world && backend[0] == null) {
                backend[0] = (NativePhysicsWorld)nativeWorld;
                backend[0].forceErrorForTest(1, "FactorizeHessian: F10 injected fatal in interpenetrating pile-up");
            }
        });
        context.waitAndRun(10, () -> {
            context.assertTrue(physics.nativeErrors() == errors + 1 && physics.recoveries() == retries + 1,
                "The fatal must be caught and its single retry must succeed");
            long step = physics.substeps();
            backend[0].forceErrorForTest(2, "F10 injected fatal on original step and retry");
            context.waitAndRun(10, () -> {
                context.assertTrue(physics.nativeErrors() == errors + 3, "Both failing native calls must be counted");
                context.assertTrue(physics.recoveryRebuilds() == rebuilds + 1, "A failed retry must recompose the scene");
                context.assertTrue(physics.substeps() > step, "The actual Minecraft server must keep stepping afterward");
                context.assertTrue(robots.stream().allMatch(p -> p.initializations == 1 && p.steps > 100),
                    "Registered controllers must survive without reinitialization");
                robots.get(0).failForward = true;
                long next = physics.substeps();
                context.waitAndRun(10, () -> {
                    context.assertTrue(physics.recoveryRebuilds() == rebuilds + 2,
                        "Repeated old-world forward failure must not prevent fresh model/data allocation");
                    context.assertTrue(physics.substeps() > next + 100,
                        "Freshly rebuilt physics must keep advancing after the forward error");
                    context.assertTrue(robots.stream().allMatch(p -> p.initializations == 1), "Controller objects/history must survive");
                    try { listener.close(); for (var robot : robots) physics.unregister(robot); Files.delete(file); }
                    catch (Exception error) { throw new IllegalStateException(error); }
                    context.complete();
                });
            });
        });
    }
    private static final class Probe implements PhysicsParticipant {
        final UUID id = UUID.randomUUID(); final RobotModel model; final Vec3d position;
        int initializations, steps;
        boolean failForward;
        Probe(Path file, Vec3d position) { this.position=position; model=new RobotModel("f10_"+id.toString().replace('-', '_')+"_",file,"root"); }
        public UUID physicsId() { return id; }
        public RobotModel model() { return model; }
        public Box physicsBounds() { return new Box(position.subtract(.5,.5,.5),position.add(.5,.5,.5)); }
        public void initialize(PhysicsBackend physics, Vec3d anchor) {
            double[] p=Frames.toMujoco(position.x-anchor.x,position.y-anchor.y,position.z-anchor.z);
            physics.setState(model.qualified("root"),new double[]{p[0],p[1],p[2],Math.sqrt(.5),Math.sqrt(.5),0,0,0,0,0,0,0,0});
            initializations++;
        }
        public void beforeStep(PhysicsBackend physics,long step) {
            if (failForward) {
                failForward = false;
                ((NativePhysicsWorld)physics).forceErrorForTest(-2, "F10 repeated old-world forward failure");
                physics.jointVelocities(new String[]{model.qualified("hinge")},new double[]{0});
            }
            physics.controls(new String[]{model.qualified("motor")},new double[]{0}); steps++;
        }
        public void afterTick(PhysicsBackend physics,Vec3d anchor) {}
    }
}
