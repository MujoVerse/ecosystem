package dev.mujobots.robot;
import dev.mujobots.controller.g1.G1SonicController;
import dev.mujobots.controller.g1.G1Pack;
import dev.mujobots.controller.g1.G1Math;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mujocraft.api.RobotModel;
import dev.mujocraft.physics.PhysicsBackends;
import net.minecraft.nbt.NbtCompound;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;

/** One brief turn/NBT-resume and one uninterrupted curved gait; no ball or task claim. */
public final class G1ForwardPhaseNativeProbe {
    public static void main(String[] args) throws Exception {
        G1Pack pack=G1Pack.instance();
        Path xml=Path.of(G1ForwardPhaseNativeProbe.class.getClassLoader().getResource(G1Pack.RESOURCE+"model.xml").toURI());
        JsonObject receipt=new JsonObject();receipt.addProperty("scope","forward gait phase/NBT and isolated native stability; not MineArena dribble acceptance");
        receipt.addProperty("wallStartedUtc",Instant.now().toString());receipt.addProperty("nativeVersion",PhysicsBackends.version(PhysicsBackends.MUJOCO));
        receipt.addProperty("robotRootWritesAfterSetupPerCase",0);receipt.addProperty("physicsHz",500);receipt.addProperty("policyHz",50);
        JsonObject resumed=run(pack,xml,false),curved=run(pack,xml,true);receipt.add("pausedTurnResume",resumed);receipt.add("continuousForwardYaw",curved);
        boolean passed=resumed.get("passed").getAsBoolean()&&curved.get("passed").getAsBoolean();receipt.addProperty("passed",passed);
        receipt.addProperty("warningEvidence","Capture native stderr separately; MuJoCraft does not expose engine warning counters");
        receipt.addProperty("wallFinishedUtc",Instant.now().toString());
        Path output=Path.of(args.length>0?args[0]:"build/reports/g1-forward-phase-native.json");Files.createDirectories(output.toAbsolutePath().getParent());Files.writeString(output,receipt.toString());
        JsonObject summary=receipt.deepCopy();summary.getAsJsonObject("pausedTurnResume").remove("trace10Hz");summary.getAsJsonObject("continuousForwardYaw").remove("trace10Hz");
        System.out.println(summary);System.out.println("RECEIPT "+output.toAbsolutePath());
        if(!passed)throw new IllegalStateException("G1 forward phase native probe failed: "+output);
    }

    private static JsonObject run(G1Pack pack,Path xml,boolean curved) {
        G1SonicController controller=new G1SonicController(pack);controller.forwardReference("dribble");
        String prefix="g1_phase_probe_",pelvis=prefix+"pelvis";String[] joints=pack.qualify(prefix,pack.joints);
        JsonArray trace=new JsonArray(),checks=new JsonArray();boolean finite=true,roundTrip=false,resumed=false;int timeResets=0;
        double minimumUpright=1,minimumHeight=10,pausedFrame=-1,firstResumedFrame=-1,previousYaw=0,unwrappedYaw=0;
        double startX=0,startY=0,startYaw=0,finalX=0,finalY=0,finalTime=0;
        try(var world=PhysicsBackends.create(PhysicsBackends.MUJOCO)) {
            world.rebuild("<mujoco><option timestep='.002' integrator='implicitfast'/><worldbody><geom type='plane' size='30 30 .1' friction='1 .005 .0001'/></worldbody></mujoco>",new RobotModel[]{new RobotModel(prefix,xml,"pelvis")});
            world.jointPositions(joints,pack.defaults);world.setState(pelvis,new double[]{0,0,pack.rootHeight,1,0,0,0,0,0,0,0,0,0});
            int maximumSteps=curved?3000:2700;
            for(int step=0;step<maximumSteps;step++) {
                double[] root=world.state(pelvis),q=world.jointPositions(joints),dq=world.jointVelocities(joints);
                if(step==1000){startX=root[0];startY=root[1];startYaw=unwrappedYaw;}
                boolean turning=!curved&&step>=1500&&step<1700;
                controller.forwardReference("dribble");
                controller.command(step<1000||turning?0:.19,0,step<1000?0:curved||turning?.3:0);
                if(!curved&&step==1600) {
                    NbtCompound state=controller.save();pausedFrame=state.getDouble("pausedFrame");
                    check(state.getString("pausedName").equals("dribble")&&Math.abs(pausedFrame-50)<1e-8,"turn stores forward frame50",checks);
                    checkStateTransitions(pack,state,q,dq,root,checks);
                    G1SonicController restored=new G1SonicController(pack);restored.restore(state);roundTrip=state.equals(restored.save());
                    check(roundTrip,"paused turn NBT exact round-trip",checks);controller=restored;
                }
                world.controls(joints,controller.substep(q,dq,Arrays.copyOfRange(root,3,7),Arrays.copyOfRange(root,10,13)));
                if(!curved&&step==1700) {
                    firstResumedFrame=controller.referenceFrame();
                    resumed=controller.currentReference().equals("dribble")&&Math.abs(firstResumedFrame-(pausedFrame+1))<1e-8;
                    check(resumed,"resume continues at paused frame plus one",checks);
                    check(controller.save().getString("pausedName").isEmpty(),"resume consumes paused phase",checks);
                }
                double before=world.time();world.step(1);if(world.time()<=before)timeResets++;
                root=world.state(pelvis);double yaw=G1Math.yaw(Arrays.copyOfRange(root,3,7));unwrappedYaw+=Math.atan2(Math.sin(yaw-previousYaw),Math.cos(yaw-previousYaw));previousYaw=yaw;
                double upright=1-2*(root[4]*root[4]+root[5]*root[5]);minimumUpright=Math.min(minimumUpright,upright);minimumHeight=Math.min(minimumHeight,root[2]);
                for(double value:root)finite&=Double.isFinite(value);for(double value:q)finite&=Double.isFinite(value);for(double value:dq)finite&=Double.isFinite(value);
                if(step%50==0){JsonObject point=new JsonObject();point.addProperty("time",world.time());point.addProperty("reference",controller.currentReference());point.addProperty("frame",controller.referenceFrame());
                    point.addProperty("x",root[0]);point.addProperty("y",root[1]);point.addProperty("height",root[2]);point.addProperty("upright",upright);point.addProperty("yaw",unwrappedYaw);trace.add(point);}
                if(!finite||timeResets>0||upright<.5||root[2]<.4)break;
            }
            double[] end=world.state(pelvis);finalX=end[0];finalY=end[1];finalTime=world.time();
        }
        JsonObject result=new JsonObject();result.addProperty("simulationSeconds",finalTime);result.addProperty("statesFinite",finite);result.addProperty("simulationTimeResets",timeResets);
        result.addProperty("minimumUpright",minimumUpright);result.addProperty("minimumHeight",minimumHeight);result.addProperty("forwardMovementX",finalX-startX);result.addProperty("forwardMovementY",finalY-startY);
        result.addProperty("movementYawRadians",unwrappedYaw-startYaw);result.addProperty("worldHeading",controller.worldHeading());result.addProperty("finalReferenceFrame",controller.referenceFrame());
        result.addProperty("forwardCommand",.19);result.addProperty("turnYawRate",.3);result.addProperty("standSeconds",2);
        if(curved){result.addProperty("forwardSeconds",4);result.addProperty("simultaneousYaw",true);}
        else {result.addProperty("forwardSecondsBeforeTurn",1);result.addProperty("turnSeconds",.4);result.addProperty("forwardSecondsAfterTurn",2);result.addProperty("pausedFrame",pausedFrame);
            result.addProperty("firstResumedFrame",firstResumedFrame);result.addProperty("pausedNbtRoundTrip",roundTrip);result.add("controllerStateChecks",checks);}
        boolean passed=finite&&timeResets==0&&minimumUpright>.75&&minimumHeight>.55&&Math.abs(finalTime-(curved?6:5.4))<.003&&(curved||roundTrip&&resumed);
        result.addProperty("passed",passed);result.add("trace10Hz",trace);return result;
    }

    private static void checkStateTransitions(G1Pack pack,NbtCompound saved,double[] q,double[] dq,double[] root,JsonArray checks) {
        G1SonicController clone=copy(pack,saved);clone.forwardReference("dribble");
        check(clone.save().getString("pausedName").equals("dribble"),"same forward reference preserves pause",checks);
        double frame=clone.referenceFrame(),heading=clone.worldHeading();clone.clearForwardPhase();
        check(clone.save().getString("pausedName").isEmpty()&&clone.referenceFrame()==frame&&clone.worldHeading()==heading,"clear drops pause without changing active frame or heading",checks);
        clone=copy(pack,saved);clone.forwardReference("walk");check(clone.save().getString("pausedName").isEmpty(),"changing forward reference clears pause",checks);
        clone=copy(pack,saved);clone.playReference("kick",heading,false);check(clone.save().getString("pausedName").isEmpty(),"manual reference clears pause",checks);
        for(double[] command:new double[][]{{0,0,0},{0,.2,0},{-.18,0,0}}) {
            clone=copy(pack,saved);clone.command(command[0],command[1],command[2]);
            check(clone.save().getString("pausedName").isEmpty(),"stand/side/back command clears pause "+Arrays.toString(command),checks);
        }
        clone=copy(pack,saved);clone.command(0,0,-.3);
        clone.substep(q,dq,Arrays.copyOfRange(root,3,7),Arrays.copyOfRange(root,10,13));
        check(clone.currentReference().equals("turn_right")&&clone.save().getString("pausedName").equals("dribble")&&clone.save().getDouble("pausedFrame")==saved.getDouble("pausedFrame"),"turn direction switch preserves paused gait",checks);
        clone=copy(pack,saved);clone.command(.19,0,0);policyStep(clone,q,dq,root);
        double activeFrame=clone.referenceFrame(),activeHeading=clone.worldHeading();clone.clearForwardPhase();
        check(clone.referenceFrame()==activeFrame&&clone.worldHeading()==activeHeading,"recovery clear keeps active frame and heading",checks);
        NbtCompound cleared=clone.save();clone=copy(pack,cleared);
        check(cleared.equals(clone.save())&&cleared.getBoolean("suppressNextPause"),"one-shot suppression survives NBT",checks);
        clone.command(0,0,.3);policyStep(clone,q,dq,root);
        check(clone.save().getString("pausedName").isEmpty()&&!clone.save().getBoolean("suppressNextPause"),"clear suppresses the next forward-to-turn cache once",checks);
        clone.command(.19,0,0);policyStep(clone,q,dq,root);
        check(Math.abs(clone.referenceFrame()-1)<1e-8,"forward after recovery turn starts at frame1",checks);
        clone.command(0,0,.3);policyStep(clone,q,dq,root);
        check(clone.save().getString("pausedName").equals("dribble"),"later ordinary turns can pause the new gait",checks);
        clone=copy(pack,cleared);clone.command(.19,0,0);policyStep(clone,q,dq,root);
        check(!clone.save().getBoolean("suppressNextPause"),"nonturn policy update consumes one-shot suppression",checks);
        NbtCompound old=saved.copy();old.remove("pausedName");old.remove("pausedFrame");old.remove("suppressNextPause");clone=copy(pack,old);
        check(clone.save().getString("pausedName").isEmpty()&&clone.worldHeading()==saved.getDouble("heading"),"old NBT has no paused gait and keeps heading",checks);
    }

    private static G1SonicController copy(G1Pack pack,NbtCompound state){G1SonicController result=new G1SonicController(pack);result.restore(state);return result;}
    private static void policyStep(G1SonicController controller,double[] q,double[] dq,double[] root) {
        for(int step=0;step<10;step++)controller.substep(q,dq,Arrays.copyOfRange(root,3,7),Arrays.copyOfRange(root,10,13));
    }
    private static void check(boolean passed,String description,JsonArray checks){if(!passed)throw new IllegalStateException(description);checks.add(description);}
}
