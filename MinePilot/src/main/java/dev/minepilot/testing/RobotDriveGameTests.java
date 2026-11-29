package dev.minepilot.testing;
import dev.minepilot.control.*;
import dev.mujobots.MujoBots;
import dev.mujobots.entity.RobotEntity;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Blocks;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.test.TestContext;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

/** Actual server: passenger ownership, semantic commands, native WALK and release. */
public final class RobotDriveGameTests implements FabricGameTest {
    @net.minecraft.test.CustomTestProvider
    public java.util.Collection<net.minecraft.test.TestFunction> installedRobotTests() { return dev.mujobots.testing.PackGameTests.installed(this); }

    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",tickLimit=160,batchId="minepilot_feedback",pack="t2")
    public void actionResponsesSurviveHeartbeatsAndRejectRecoveryHonestly(TestContext context) {
        var world=context.getWorld();BlockPos origin=context.getAbsolutePos(BlockPos.ORIGIN);
        for(int x=0;x<18;x++)for(int z=0;z<12;z++)world.setBlockState(origin.add(x,3,z),Blocks.STONE.getDefaultState());
        Vec3d feet=Vec3d.ofBottomCenter(origin.add(4,4,5));
        RobotEntity robot=dev.mujobots.api.RobotRegistry.spawnLive(world,"t2",feet,-90);
        ServerPlayerEntity[] player={null};RobotDrive[] drive={null};long[] session={0};
        context.waitAndRun(45,()->{
            player[0]=context.createMockCreativeServerPlayerInWorld();
            player[0].teleport(world,robot.getX()+1,feet.y,robot.getZ(),0,0);
            context.assertTrue(RobotDrive.acquire(robot,player[0]),"Feedback fixture must acquire a real robot");
            drive[0]=RobotDrive.get(robot);session[0]=drive[0].status().getLong("session");
            drive[0].receive(player[0],new DrivePayload(robot.getId(),session[0],1,DrivePayload.CHASE,0,0,.2,
                feet.x,feet.y+10,feet.z,-1,1.5));
            var rejected=drive[0].status();
            context.assertTrue(rejected.getLong("actionSequence")==1,"Rejected target must name its exact request");
            context.assertTrue("invalid_target".equals(rejected.getString("actionResult")),"Invalid target needs a structured rejection");
            context.assertTrue("MANUAL".equals(rejected.getString("mode")),"Rejected target cannot change the current mode");
            drive[0].receive(player[0],new DrivePayload(robot.getId(),session[0],2,DrivePayload.KEEP,0,0,.2,0,0,0,-1,0));
            var heartbeat=drive[0].status();
            context.assertTrue(heartbeat.getLong("requestedSequence")==2,"Heartbeat still advances input sequence");
            context.assertTrue(heartbeat.getLong("actionSequence")==1,"Heartbeat cannot replace the task acknowledgement");
            context.assertTrue("invalid_target".equals(heartbeat.getString("actionResult")),"Heartbeat cannot erase a rejection");
            drive[0].receive(player[0],new DrivePayload(robot.getId(),session[0],3,DrivePayload.RECOVER,0,0,.2,0,0,0,-1,0));
            var recovery=drive[0].status();
            context.assertTrue(recovery.getLong("actionSequence")==3,"Recovery response must match recovery request");
            context.assertTrue("recovery_not_fallen".equals(recovery.getString("actionResult")),"Standing robot must not pretend to start recovery");
            context.assertTrue(!recovery.getBoolean("recoveryOwnsBody"),"Rejected recovery cannot own movement");
            drive[0].receive(player[0],new DrivePayload(robot.getId(),session[0],4,DrivePayload.CHASE,0,0,.2,
                feet.x+3,feet.y,feet.z,-1,.5));
            context.assertTrue("accepted".equals(drive[0].status().getString("actionResult")),"Valid ground target must be accepted");
            drive[0].receive(player[0],new DrivePayload(robot.getId(),session[0],5,DrivePayload.CHASE,0,0,.2,
                feet.x,feet.y+10,feet.z,-1,1.5));
            context.assertTrue("CHASE".equals(drive[0].status().getString("mode")),"Invalid replacement must preserve the running task");
            context.assertTrue(drive[0].status().getDouble("targetX")==feet.x+3,"Invalid replacement must preserve the accepted target");
            context.assertTrue(drive[0].status().getLong("taskSequence")==4,"Rejected replacement must preserve task identity");
            drive[0].receivePose(player[0],new DrivePosePayload(
                new DrivePayload(robot.getId(),session[0],6,DrivePayload.CHASE,0,0,.2,feet.x+2,feet.y,feet.z,-1,.5),0));
            context.assertTrue(drive[0].status().getLong("taskSequence")==6,"Accepted pose replaces task atomically");
            context.assertTrue(drive[0].status().getLong("terminalSequence")==4&&"superseded".equals(drive[0].status().getString("terminalResult")),
                "Replacement must name the superseded task");
            drive[0].receive(player[0],new DrivePayload(robot.getId(),session[0],7,DrivePayload.MANUAL,
                DrivePayload.BACK|DrivePayload.SNEAK,0,.2,0,0,0,-1,0));
            context.assertTrue("MANUAL".equals(drive[0].status().getString("mode")),"Takeover must cancel CHASE in the input packet");
            context.assertTrue(!drive[0].status().contains("targetX"),"Manual takeover must clear the old target");
            context.assertTrue("cancelled".equals(drive[0].status().getString("terminalResult")),"Takeover must publish a cancellation, not success");
            context.assertTrue(drive[0].status().getLong("terminalSequence")==6,"Cancellation must identify the old task");
            drive[0].receive(player[0],new DrivePayload(robot.getId(),session[0],4,DrivePayload.CHASE,0,0,.2,
                feet.x+3,feet.y,feet.z,-1,.5));
            context.assertTrue("MANUAL".equals(drive[0].status().getString("mode")),"Delayed old CHASE cannot revive a cancelled task");
        });
        context.waitAndRun(51,()->{
            var applied=drive[0].status();
            context.assertTrue(applied.getLong("appliedSequence")>=7,"Manual takeover must reach native controls");
            context.assertTrue(applied.getDouble("commandVx")<-.1,"Takeover direction must apply without a second MANUAL packet");
            drive[0].receive(player[0],new DrivePayload(robot.getId(),session[0],8,DrivePayload.WATCH,0,0,.2,0,0,0,-1,0));
            context.assertTrue("WATCH".equals(drive[0].status().getString("mode")),"Explicit stop must stop the task");
            context.assertTrue(drive[0].status().getLong("actionSequence")==8,"Stop must have its own acknowledgement");
            player[0].stopRiding();robot.discard();player[0].discard();context.complete();
        });
    }

    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",tickLimit=700,batchId="minepilot_pose",pack="t2")
    public void poseArrivesAndSettlesThroughNativeWalkWithoutHeadFollow(TestContext context) {
        var world=context.getWorld();BlockPos origin=context.getAbsolutePos(BlockPos.ORIGIN);
        for(int x=0;x<18;x++)for(int z=0;z<12;z++)world.setBlockState(origin.add(x,3,z),Blocks.STONE.getDefaultState());
        Vec3d feet=Vec3d.ofBottomCenter(origin.add(6,4,5));
        RobotEntity robot=dev.mujobots.api.RobotRegistry.spawnLive(world,"t2",feet,-90);
        ServerPlayerEntity[] player={null};RobotDrive[] drive={null};long[] session={0};long[] completedAt={-1};
        context.waitAndRun(45,()->{
            player[0]=context.createMockCreativeServerPlayerInWorld();
            player[0].teleport(world,robot.getX()+1,feet.y,robot.getZ(),0,0);
            context.assertTrue(RobotDrive.acquire(robot,player[0]),"Pose fixture must acquire physical T2");
            drive[0]=RobotDrive.get(robot);session[0]=drive[0].status().getLong("session");
            var point=new DrivePayload(robot.getId(),session[0],1,DrivePayload.CHASE,0,.9,.2,feet.x+2,feet.y,feet.z,-1,.8);
            drive[0].receivePose(player[0],new DrivePosePayload(point,Math.PI/2));
            context.assertTrue("pose".equals(drive[0].status().getString("taskKind")),"Pose capability must preserve heading intent");
            drive[0].receivePose(player[0],new DrivePosePayload(
                new DrivePayload(robot.getId(),session[0],2,DrivePayload.CHASE,0,.9,.2,feet.x+2,feet.y,feet.z,-1,.8),Double.NaN));
            context.assertTrue("pose_unavailable".equals(drive[0].status().getString("actionResult")),"Nonfinite heading must be rejected");
            context.assertTrue(drive[0].status().getLong("taskSequence")==1,"Rejected pose cannot replace valid task");
        });
        for(int tick=48;tick<=660;tick+=4){
            int now=tick;
            context.waitAndRun(tick,()->{
                drive[0].receive(player[0],new DrivePayload(robot.getId(),session[0],now,DrivePayload.KEEP,0,.9,.2,0,0,0,-1,0));
                var status=drive[0].status();
                if("completed".equals(status.getString("taskState"))){
                    if(completedAt[0]<0){
                        completedAt[0]=now;
                        context.assertTrue(status.getLong("terminalSequence")==1,"Completion names the accepted pose, not a heartbeat");
                        context.assertTrue(status.getDouble("targetDistance")<=DriveArrival.POSITION_TOLERANCE,"Measured position tolerance");
                        context.assertTrue(Math.hypot(status.getDouble("actualVx"),status.getDouble("actualVy"))<=DriveArrival.SPEED_TOLERANCE,"Measured low speed before completion");
                        context.assertTrue(Math.abs(status.getDouble("headingError"))<=DriveArrival.HEADING_TOLERANCE,"Measured final heading");
                        context.assertTrue(status.getDouble("stableSeconds")>=DriveArrival.STABLE_SECONDS,"Continuous physical stability");
                        MujoBots.LOGGER.info("MinePilot pose completed: {}",status);
                    }
                    context.assertTrue("WATCH".equals(status.getString("mode")),"Completion must not re-enable head-follow manual turning");
                    context.assertTrue(robot.walkCommand()[2]==0,"Held head request cannot undo completed heading");
                }
            });
        }
        context.waitAndRun(665,()->{
            context.assertTrue(completedAt[0]>=0,"Native pose must converge and settle: "+drive[0].status());
            context.assertTrue(robot.uprightCosine()>.8,"Pose must remain physically upright");
            player[0].stopRiding();robot.discard();player[0].discard();context.complete();
        });
    }

    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",tickLimit=240)
    public void driverLeaseMovesThroughPolicyAndStopsWithoutPersistingAuthority(TestContext context) {
        var world=context.getWorld();BlockPos origin=context.getAbsolutePos(BlockPos.ORIGIN);
        for(int x=0;x<18;x++) for(int z=0;z<12;z++) world.setBlockState(origin.add(x,3,z),Blocks.STONE.getDefaultState());
        Vec3d feet=Vec3d.ofBottomCenter(origin.add(4,4,5));RobotEntity robot=dev.mujobots.api.RobotRegistry.spawnLive(world,"t2",feet,-90);
        var player=context.createMockCreativeServerPlayerInWorld();
        context.waitAndRun(45,()-> {
            player.teleport(world,robot.getX()+1,feet.y,robot.getZ(),0,0);
            context.assertTrue(RobotDrive.acquire(robot,player),"Bare robot must accept one nearby player");
            RobotDrive drive=RobotDrive.get(robot);long session=drive.status().getLong("session");
            context.assertTrue(player.getVehicle()==robot,"Player identity is actual passenger membership");
            context.assertTrue(robot.getControllingPassenger()==null,"Vanilla client vehicle transforms must remain unauthorized");
            context.assertTrue(!robot.claimControl(c->{}),"A competing source must not steal authority");
            context.assertTrue(drive.status().getBoolean("headAvailable"),"T2 advertises head control to the HUD");
            double startX=robot.getX();
            for(int offset=0;offset<=76;offset+=4) {
                int at=offset;
                context.waitAndRun(offset,()->drive.receive(player,new DrivePayload(robot.getId(),session,at+1,DrivePayload.MANUAL,
                    DrivePayload.FORWARD|DrivePayload.SNEAK,0,.2,0,0,0,-1,1.5)));
            }
            context.waitAndRun(65,()-> {
                context.assertTrue(robot.getX()-startX>.3,"Driving keys must produce native policy WALK");
                context.assertTrue(robot.uprightCosine()>.65,"Driven robot must remain upright on real terrain");
                context.assertTrue(drive.status().getLong("appliedSequence")>0,"Input must reach native controls before applied acknowledgement");
                drive.receive(player,new DrivePayload(robot.getId(),session-1,999,DrivePayload.MANUAL,DrivePayload.BACK,0,0,0,0,0,-1,1.5));
                context.assertTrue(robot.walkCommand()[0]>.1,"Old session must not reverse robot");
                NbtCompound saved=robot.writeNbt(new NbtCompound());RobotEntity restored=dev.mujobots.entity.RobotEntity.of(world, "t2");restored.readNbt(saved);
                context.assertTrue(restored.controlSource()==null,"External ownership must not survive load");
                context.assertTrue(restored.walkCommand()[0]==0,"Held driver command must clear on load");
                RobotEntity ordinary=dev.mujobots.entity.RobotEntity.of(world, "t2");ordinary.walk(.35,0,0);
                RobotEntity ordinaryRestored=dev.mujobots.entity.RobotEntity.of(world, "t2");ordinaryRestored.readNbt(ordinary.writeNbt(new NbtCompound()));
                context.assertTrue(ordinaryRestored.walkCommand()[0]==.35,"Ordinary remote WALK persistence must remain");
            });
            context.waitAndRun(93,()-> {
                context.assertTrue(drive.status().getString("mode").equals("WATCH"),"Missing driver heartbeat must release body command");
                context.assertTrue(robot.walkCommand()[0]==0,"Expired input must stop the controller");
                player.stopRiding();
                context.assertTrue(robot.controlSource()==null,"Dismount must release source");
                context.assertTrue(robot.walkCommand()[0]==0,"Dismount must leave robot stopped");
                robot.discard();player.discard();context.complete();
            });
        });
    }

    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",tickLimit=500,batchId="minepilot_flow",pack="t2")
    public void ordinaryArrivalHandsOffBeforeSettlingAndStopsWithoutAFollowup(TestContext context) {
        var world=context.getWorld();BlockPos origin=context.getAbsolutePos(BlockPos.ORIGIN);
        for(int x=0;x<18;x++)for(int z=0;z<12;z++)world.setBlockState(origin.add(x,3,z),Blocks.STONE.getDefaultState());
        Vec3d feet=Vec3d.ofBottomCenter(origin.add(4,4,5));
        RobotEntity robot=dev.mujobots.api.RobotRegistry.spawnLive(world,"t2",feet,-90);
        ServerPlayerEntity[] player={null};RobotDrive[] drive={null};long[] session={0},nextGoal={-1};
        int[] handoffTick={-1};boolean[] secondReached={false};
        double[] handoffSpeed={0},minimumSpeed={Double.POSITIVE_INFINITY};
        context.waitAndRun(45,()->{
            player[0]=context.createMockCreativeServerPlayerInWorld();
            player[0].teleport(world,robot.getX()+1,feet.y,robot.getZ(),0,0);
            context.assertTrue(RobotDrive.acquire(robot,player[0]),"Flow fixture must acquire real T2");
            drive[0]=RobotDrive.get(robot);session[0]=drive[0].status().getLong("session");
            drive[0].receiveGoal(player[0],new DriveGoalPayload(
                new DrivePayload(robot.getId(),session[0],1,DrivePayload.CHASE,0,0,.2,feet.x+2,feet.y,feet.z,-1,1.5),false,0,false));
        });
        for(int tick=48;tick<=460;tick++){
            int now=tick;
            context.waitAndRun(tick,()->{
                long sequence=now*3L;
                drive[0].receive(player[0],new DrivePayload(robot.getId(),session[0],sequence,DrivePayload.KEEP,0,0,.2,0,0,0,-1,0));
                var status=drive[0].status();
                if(nextGoal[0]<0&&"reached".equals(status.getString("taskState"))){
                    handoffTick[0]=now;handoffSpeed[0]=status.getDouble("resultSpeed");
                    context.assertTrue(status.getDouble("resultStableSeconds")<DriveArrival.STABLE_SECONDS,"Ordinary arrival must not wait for stability");
                    context.assertTrue(handoffSpeed[0]>.18,"Ready event must retain physical speed; actual="+handoffSpeed[0]);
                    context.assertTrue(status.getLong("resultSequence")==1,"Arrival evidence names its task");
                    nextGoal[0]=sequence+1;
                    drive[0].receiveGoal(player[0],new DriveGoalPayload(
                        new DrivePayload(robot.getId(),session[0],nextGoal[0],DrivePayload.CHASE,0,0,.2,feet.x+5,feet.y,feet.z,-1,1.5),false,0,false));
                    context.assertTrue("CHASE".equals(drive[0].status().getString("mode")),"Followup is accepted without waiting or reacquiring");
                    context.assertTrue(drive[0].status().getLong("taskSequence")==nextGoal[0],"Followup owns the task immediately");
                    MujoBots.LOGGER.info("MinePilot flowing handoff: tick={}, speed={}, old result={}",now,handoffSpeed[0],status);
                }
                if(handoffTick[0]>=0&&now>handoffTick[0]&&now<=handoffTick[0]+10){
                    minimumSpeed[0]=Math.min(minimumSpeed[0],Math.hypot(status.getDouble("actualVx"),status.getDouble("actualVy")));
                    context.assertTrue(status.getDouble("commandVx")>.1,"Straight followup must command forward WALK, not a forced stop");
                }
                if(nextGoal[0]>0&&status.getLong("taskSequence")==nextGoal[0]&&"reached".equals(status.getString("taskState")))
                    secondReached[0]=true;
            });
        }
        context.waitAndRun(465,()->{
            var status=drive[0].status();
            context.assertTrue(handoffTick[0]>=0&&secondReached[0],"Both goals must be reached; phase="+status.getString("taskPhase")+", distance="+status.getDouble("targetDistance"));
            context.assertTrue(minimumSpeed[0]>.1,"Native motion must remain continuous through handoff: "+minimumSpeed[0]);
            context.assertTrue("WATCH".equals(status.getString("mode"))&&robot.walkCommand()[0]==0,"Without another goal the body receives zero WALK");
            context.assertTrue(status.getBoolean("motionSettled"),"Body must naturally settle without requiring another user command");
            context.assertTrue(Math.hypot(robot.getX()-(feet.x+5),robot.getZ()-feet.z)<.6,"Natural stopping must remain near the requested region");
            MujoBots.LOGGER.info("MinePilot flow result: handoffSpeed={}, minimumHandoffSpeed={}, final={}",handoffSpeed[0],minimumSpeed[0],status);
            player[0].stopRiding();robot.discard();player[0].discard();context.complete();
        });
    }

    /**
     * The same RobotDrive path drives a G1: WALK works, missing head/recovery are reported, release is clean.
     * Own batch: the shared native scene and server thread stay free of other scenarios' bodies.
     * Every callback is scheduled from the test body: callbacks scheduled from inside a running callback
     * can be re-run by the vanilla timeline map.
     */
    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",tickLimit=320,batchId="minepilot_g1",pack="g1")
    public void g1TakeoverWalksThroughTheSameDrivePathAndReleases(TestContext context) {
        var world=context.getWorld();BlockPos origin=context.getAbsolutePos(BlockPos.ORIGIN);
        for(int x=0;x<18;x++) for(int z=0;z<12;z++) world.setBlockState(origin.add(x,3,z),Blocks.STONE.getDefaultState());
        context.assertTrue(dev.mujobots.api.RobotControllerKinds.get(dev.mujobots.api.RobotRegistry.get("g1").kind()).runtimeFailure()==null,"Inference runtime must load");
        Vec3d feet=Vec3d.ofBottomCenter(origin.add(4,4,5));RobotEntity robot=dev.mujobots.api.RobotRegistry.spawnLive(world,"g1",feet,-90);
        ServerPlayerEntity[] player={null};RobotDrive[] drive={null};long[] session={0};Vec3d[] start={null};double[] yaw={0};
        int seated=45,firstInput=46,lastInput=firstInput+96;
        context.waitAndRun(seated,()-> {
            player[0]=context.createMockCreativeServerPlayerInWorld();
            player[0].teleport(world,robot.getX()+1,feet.y,robot.getZ(),0,0);
            context.assertTrue(RobotDrive.acquire(robot,player[0]),"Bare G1 must accept one nearby player");
            drive[0]=RobotDrive.get(robot);session[0]=drive[0].status().getLong("session");
            context.assertTrue(player[0].getVehicle()==robot,"G1 driver identity is actual passenger membership");
            context.assertTrue(!robot.claimControl(c->{}),"A competing source must not steal G1 authority");
            context.assertTrue(!drive[0].status().getBoolean("headAvailable"),"G1 has no head joint; the HUD must show head control unavailable");
            context.assertTrue(drive[0].status().getBoolean("shootAvailable")==robot.capabilities().shooting(),"HUD SHOOT availability follows capabilities");
            start[0]=robot.getPos();yaw[0]=robot.observation().yaw();
        });
        for(int tick=firstInput;tick<=lastInput;tick+=4) {
            long sequence=2L*tick;
            context.waitAndRun(tick,()->drive[0].receive(player[0],new DrivePayload(robot.getId(),session[0],sequence,DrivePayload.MANUAL,
                DrivePayload.FORWARD|DrivePayload.SNEAK,0,.2,0,0,0,-1,1.5)));
        }
        context.waitAndRun(seated+31,()-> {
            drive[0].receive(player[0],new DrivePayload(robot.getId(),session[0],2L*(seated+31),DrivePayload.RECOVER,DrivePayload.FORWARD|DrivePayload.SNEAK,0,.2,0,0,0,-1,1.5));
            context.assertTrue(drive[0].status().getString("feedback").startsWith("GET_UP unavailable"),"G1 without recovery must refuse GET_UP: "+drive[0].status().getString("feedback"));
            context.assertTrue(robot.controlSource()==drive[0],"A refused recovery request must keep the driver");
        });
        context.waitAndRun(seated+90,()-> {
            Vec3d moved=robot.getPos().subtract(start[0]);double forward=Math.cos(yaw[0])*moved.x-Math.sin(yaw[0])*moved.z;
            context.assertTrue(forward>=.2,"Held forward input must WALK the G1 forward; forward="+forward);
            context.assertTrue(robot.uprightCosine()>.65,"Driven G1 must remain upright on real terrain");
            context.assertTrue(drive[0].status().getLong("appliedSequence")>0,"G1 input must reach native controls before applied acknowledgement");
            context.assertTrue(robot.walkCommand()[0]>.1,"Driver WALK must be the G1 controller command");
            RobotEntity restored=dev.mujobots.entity.RobotEntity.of(world, "g1");restored.readNbt(robot.writeNbt(new NbtCompound()));
            context.assertTrue(restored.controlSource()==null,"External G1 ownership must not survive load");
            context.assertTrue(restored.walkCommand()[0]==0,"Held G1 driver command must clear on load");
            MujoBots.LOGGER.info("MinePilot G1 takeover walked {} m forward",forward);
        });
        context.waitAndRun(lastInput+15,()-> {
            context.assertTrue(drive[0].status().getString("mode").equals("WATCH"),"Missing driver heartbeat must release the G1 body command");
            player[0].stopRiding();
            context.assertTrue(robot.controlSource()==null,"Dismount must release the G1");
            context.assertTrue(!robot.hasPassengers(),"Released G1 carries no passenger");
            double[] command=robot.walkCommand();
            context.assertTrue(command[0]==0&&command[1]==0&&command[2]==0,"Released G1 must be left stopped");
            robot.discard();player[0].discard();context.complete();
        });
    }
}
