package dev.mujobots.testing;

import dev.mujobots.api.RobotRegistry;
import dev.mujobots.entity.RobotEntity;
import dev.mujobots.item.RobotItems;
import dev.mujobots.remote.*;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.test.TestContext;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

public final class RemoteGameTests implements FabricGameTest {
    @net.minecraft.test.CustomTestProvider
    public java.util.Collection<net.minecraft.test.TestFunction> installedRobotTests(){return PackGameTests.installed(this);}
    private static RemoteInputPayload packet(RobotRemote remote,long seq,int action,double forward){
        return new RemoteInputPayload(remote.snapshot().getLong("session"),seq,action,forward,0,0,0,0,"",0,0,0);
    }
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=100,batchId="mujobots_remote",pack="t2")
    public void remoteJointViewMatchesNativeObservationWithoutTakingControl(TestContext context){
        var world=context.getWorld();var origin=context.getAbsolutePos(BlockPos.ORIGIN);
        for(int x=0;x<8;x++)for(int z=0;z<8;z++)world.setBlockState(origin.add(x,3,z),Blocks.STONE.getDefaultState());
        var robot=RobotRegistry.spawnLive(world,"t2",Vec3d.ofBottomCenter(origin.add(4,4,4)),-90);
        var player=context.createMockCreativeServerPlayerInWorld();
        player.teleport(world,robot.getX()+1,robot.getY(),robot.getZ(),0,0);
        player.setStackInHand(Hand.MAIN_HAND,new ItemStack(RobotItems.REMOTE));
        var remote=RobotRemote.openSession(player,robot);
        context.assertTrue(!remote.snapshot().contains("joints"),"No joint stream until requested");
        remote.receive(packet(remote,1,RemoteInputPayload.SHOW_JOINTS,1));
        context.waitAndRun(8,()->{
            var snapshot=remote.snapshot();
            var observed=robot.observation();
            var sample=snapshot.getCompound("joints");
            var rows=sample.getList("rows",10);
            String[] names=robot.recordingLayout().joints();
            double[] angles=observed.proprioception().jointPositions(),vel=observed.proprioception().jointVelocities();
            context.assertTrue(rows.size()==names.length&&sample.getLong("step")==observed.worldSubsteps(),"Joint frame is native and complete");
            int limits=0;
            for(int i=0;i<rows.size();i++){
                var row=rows.getCompound(i);
                context.assertTrue(names[i].equals(row.getString("name"))&&angles[i]==row.getDouble("angle")
                    &&vel[i]==row.getDouble("velocity"),"Named joint uses the exact native sample");
                if(row.contains("min")&&row.getDouble("max")>row.getDouble("min"))limits++;
            }
            context.assertTrue(limits>0,"T2 publishes model joint limits");
            context.assertTrue(robot.controlSource()==null&&robot.walkCommand()[0]==0,"Viewing cannot drive or claim");
            remote.receive(packet(remote,2,RemoteInputPayload.HIDE_JOINTS,0));
            context.assertTrue(!remote.snapshot().contains("joints"),"Leaving the page stops telemetry");
            RobotRemote.close(player,"closed");robot.discard();player.discard();context.complete();
        });
    }
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=200,batchId="mujobots_remote",pack="t2")
    public void remoteRequiresExplicitLeaseClampsMotionAndStopsOnCloseAndTimeout(TestContext context){
        var world=context.getWorld();var origin=context.getAbsolutePos(BlockPos.ORIGIN);
        for(int x=0;x<24;x++)for(int z=0;z<12;z++)world.setBlockState(origin.add(x,3,z),Blocks.STONE.getDefaultState());
        RobotEntity robot=RobotRegistry.spawnLive(world,"t2",Vec3d.ofBottomCenter(origin.add(4,4,5)),-90);
        var player=context.createMockCreativeServerPlayerInWorld();
        player.teleport(world,robot.getX()+1,robot.getY(),robot.getZ(),0,0);
        context.assertTrue(RobotRemote.openSession(player,robot)==null,"A remote item is required");
        player.setStackInHand(Hand.MAIN_HAND,new ItemStack(RobotItems.REMOTE));
        var remote=RobotRemote.openSession(player,robot);
        context.assertTrue(remote!=null&&robot.controlSource()==null,"Opening the UI never claims the robot");
        remote.receive(packet(remote,1,RemoteInputPayload.KEEP,1));
        context.assertTrue(robot.walkCommand()[0]==0,"Viewing-only input cannot move");
        remote.receive(packet(remote,2,RemoteInputPayload.CONNECT,0));
        context.assertTrue(robot.controlSource()==remote,"Connect creates the exclusive lease");
        remote.receive(packet(remote,3,RemoteInputPayload.KEEP,2));
        context.assertTrue(remote.snapshot().getString("result").equals("accepted"),"Malformed input does not replace the action acknowledgement");
        remote.receive(packet(remote,4,RemoteInputPayload.RECOVER,0));
        context.assertTrue(remote.snapshot().getString("result").equals("recovery_unavailable"),"Standing recovery has an honest rejection");
        context.waitAndRun(40,()->{
            // The idle connection has expired; a fresh explicit connection is required.
            context.assertTrue(robot.controlSource()==null&&robot.walkCommand()[0]==0,"Timeout releases control and zeroes motion");
            remote.receive(packet(remote,5,RemoteInputPayload.CONNECT,0));
        });
        for(int tick=41;tick<=89;tick+=4){
            final int sequence=tick;
            context.waitAndRun(tick,()->remote.receive(packet(remote,sequence,RemoteInputPayload.KEEP,1)));
        }
        double[] start={0};
        context.waitAndRun(42,()->start[0]=robot.getX());
        context.waitAndRun(70,()->{
            context.assertTrue(robot.walkCommand()[0]<=robot.capabilities().maximumForward(),"Native command stays inside package capabilities");
            context.assertTrue(robot.getX()>start[0]+.1,"Remote WALK moves the actual physical robot");
        });
        context.waitAndRun(94,()->{
            var stale=packet(remote,999,RemoteInputPayload.KEEP,-1);
            remote.receive(packet(remote,100,RemoteInputPayload.CLOSE,0));
            remote.receive(stale);
            context.assertTrue(robot.controlSource()==null&&robot.walkCommand()[0]==0,"Closed session and late packets cannot keep motion");
            var replacement=RobotRemote.openSession(player,robot);
            replacement.receive(packet(remote,1000,RemoteInputPayload.CONNECT,0));
            context.assertTrue(robot.controlSource()==null,"An old session cannot connect the replacement panel");
            replacement.receive(packet(replacement,1,RemoteInputPayload.CONNECT,0));
            player.setStackInHand(Hand.MAIN_HAND,ItemStack.EMPTY);replacement.tick();
            context.assertTrue(robot.controlSource()==null,"Removing the remote releases its lease");
            player.setStackInHand(Hand.MAIN_HAND,new ItemStack(RobotItems.REMOTE));
            var ranged=RobotRemote.openSession(player,robot);
            ranged.receive(packet(ranged,1,RemoteInputPayload.CONNECT,0));
            player.teleport(world,robot.getX()+40,robot.getY(),robot.getZ(),0,0);ranged.tick();
            context.assertTrue(robot.controlSource()==null,"Leaving remote range releases its lease");
            player.teleport(world,robot.getX()+1,robot.getY(),robot.getZ(),0,0);
            player.setStackInHand(Hand.MAIN_HAND,ItemStack.EMPTY);player.setStackInHand(Hand.OFF_HAND,new ItemStack(RobotItems.REMOTE));
            context.assertTrue(RobotRemote.openSession(player,robot)!=null,"Offhand remote is admitted without requiring an empty-hand takeover");
            var source=(dev.mujobots.api.RobotControlSource)c->{};
            context.assertTrue(robot.claimControl(source),"External agent claims after close");
            var viewing=RobotRemote.openSession(player,robot);
            viewing.receive(packet(viewing,1,RemoteInputPayload.CONNECT,0));
            context.assertTrue(robot.controlSource()==source&&viewing.snapshot().getString("result").equals("busy"),"Remote cannot steal an agent lease");
            viewing.receive(packet(viewing,2,RemoteInputPayload.STOP,0));
            context.assertTrue(robot.controlSource()==source,"Stop cannot interfere with another source");
            RobotRemote.close(player,"closed");robot.releaseControl("Fixture complete");robot.discard();player.discard();context.complete();
        });
    }
}
