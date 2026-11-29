package dev.mujobots.robot;
import dev.mujobots.controller.g1.G1SonicController;
import dev.mujobots.controller.g1.G1Pack;
import dev.mujobots.controller.g1.G1Math;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mujocraft.api.RobotModel;
import dev.mujocraft.physics.PhysicsBackends;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Sequential native direction/stop diagnostics. No Minecraft, ball forces or root assistance. */
public final class G1DirectionalNativeProbe {
    private record Phase(String name,double seconds,double vx,double vy,double omega) {}
    private record Scenario(String name,List<Phase> phases) {}

    public static void main(String[] args) throws Exception {
        G1Pack pack=G1Pack.instance();
        Path xml=Path.of(G1DirectionalNativeProbe.class.getClassLoader().getResource(G1Pack.RESOURCE+"model.xml").toURI());
        var scenarios=new ArrayList<Scenario>();
        scenarios.add(single("forward",.3,0,0));scenarios.add(single("backward",-.18,0,0));
        scenarios.add(single("left",0,.20,0));scenarios.add(single("right",0,-.20,0));
        scenarios.add(single("turn_left",0,0,.3));scenarios.add(single("turn_right",0,0,-.3));
        scenarios.add(new Scenario("axis_switch",List.of(new Phase("settle",1.5,0,0,0),
            new Phase("backward",2,-.18,0,0),new Phase("left",2,0,.20,0),new Phase("right",2,0,-.20,0),
            new Phase("forward",2,.18,0,0),new Phase("stop",2,0,0,0))));
        scenarios.add(new Scenario("diagonal_feedback",List.of(new Phase("settle",1.5,0,0,0),
            new Phase("feedback",3,0,0,0),new Phase("stop",2,0,0,0))));
        JsonArray results=new JsonArray();
        for(Scenario scenario:scenarios) {
            if(args.length>1&&!Arrays.asList(args).subList(1,args.length).contains(scenario.name))continue;
            System.out.println("CASE_START "+scenario.name);System.out.flush();
            JsonObject result=run(pack,xml,scenario);results.add(result);
            JsonObject summary=result.deepCopy();summary.remove("trace");System.out.println("CASE_RESULT "+summary);System.out.flush();
        }
        JsonObject receipt=new JsonObject();receipt.addProperty("nativeVersion",PhysicsBackends.version(PhysicsBackends.MUJOCO));
        receipt.addProperty("physicsHz",500);receipt.addProperty("policyHz",50);receipt.addProperty("rootWritesAfterSetupPerCase",0);
        receipt.addProperty("coordinates","MuJoCo root: +X forward, +Y left, positive yaw left");
        receipt.addProperty("warningEvidence","Capture native stderr; engine warning counters are not exposed by the current MuJoCraft API");
        JsonArray names=new JsonArray();pack.referenceNames().stream().sorted().forEach(names::add);receipt.add("packagedReferences",names);receipt.add("cases",results);
        Path output=Path.of(args.length>0?args[0]:"build/reports/g1-directional-native.json");Files.createDirectories(output.toAbsolutePath().getParent());Files.writeString(output,receipt.toString());
        System.out.println("RECEIPT "+output.toAbsolutePath());
    }

    private static Scenario single(String name,double vx,double vy,double omega) {
        return new Scenario(name,List.of(new Phase("settle",1.5,0,0,0),new Phase("move",4,vx,vy,omega),new Phase("stop",2,0,0,0)));
    }

    private static JsonObject run(G1Pack pack,Path xml,Scenario scenario) {
        G1SonicController controller=new G1SonicController(pack);
        String prefix="g1_direction_",pelvis=prefix+"pelvis";String[] joints=pack.qualify(prefix,pack.joints);
        JsonArray trace=new JsonArray(),phases=new JsonArray();double minimumUpright=1,minimumHeight=10,maximumHeight=-10;
        double previousYaw=0,unwrappedYaw=0;long steps=0;int switches=0,timeResets=0;boolean finite=true,terminated=false;
        String previousReference="stand";
        try(var world=PhysicsBackends.create(PhysicsBackends.MUJOCO)) {
            world.rebuild("<mujoco><option timestep='.002' integrator='implicitfast'/><worldbody><geom type='plane' size='30 30 .1' friction='1 .005 .0001'/></worldbody></mujoco>",new RobotModel[]{new RobotModel(prefix,xml,"pelvis")});
            world.jointPositions(joints,pack.defaults);world.setState(pelvis,new double[]{0,0,pack.rootHeight,1,0,0,0,0,0,0,0,0,0});
            for(Phase phase:scenario.phases) {
                double[] start=world.state(pelvis);double startYaw=unwrappedYaw,startTime=world.time();int startSwitches=switches;
                double targetX=start[0]+.18,targetY=start[1]+.20,maximumStopDisplacement=0;
                JsonArray used=new JsonArray();String lastUsed="";
                for(int phaseStep=0;phaseStep<(int)Math.round(phase.seconds/.002);phaseStep++) {
                    double[] root=world.state(pelvis);double vx=phase.vx,vy=phase.vy;
                    if(phase.name.equals("feedback")){vx=Math.clamp((targetX-root[0])*.8,-.2,.2);vy=Math.clamp((targetY-root[1])*.8,-.2,.2);}
                    controller.command(vx,vy,phase.omega);
                    world.controls(joints,controller.substep(world.jointPositions(joints),world.jointVelocities(joints),Arrays.copyOfRange(root,3,7),Arrays.copyOfRange(root,10,13)));
                    String current=controller.currentReference();
                    if(!current.equals(lastUsed)){used.add(current);lastUsed=current;}
                    if(!current.equals(previousReference)){switches++;previousReference=current;}
                    double before=world.time();world.step(1);steps++;if(world.time()<=before)timeResets++;
                    root=world.state(pelvis);double yaw=G1Math.yaw(Arrays.copyOfRange(root,3,7));unwrappedYaw+=Math.atan2(Math.sin(yaw-previousYaw),Math.cos(yaw-previousYaw));previousYaw=yaw;
                    double upright=1-2*(root[4]*root[4]+root[5]*root[5]);minimumUpright=Math.min(minimumUpright,upright);
                    minimumHeight=Math.min(minimumHeight,root[2]);maximumHeight=Math.max(maximumHeight,root[2]);
                    for(double value:root)finite&=Double.isFinite(value);
                    if(phase.name.equals("stop"))maximumStopDisplacement=Math.max(maximumStopDisplacement,Math.hypot(root[0]-start[0],root[1]-start[1]));
                    if(phaseStep%25==0){JsonObject item=new JsonObject();item.addProperty("time",world.time());item.addProperty("phase",phase.name);item.addProperty("reference",current);item.addProperty("referenceFrame",controller.referenceFrame());
                        item.addProperty("x",root[0]);item.addProperty("y",root[1]);item.addProperty("height",root[2]);item.addProperty("yaw",unwrappedYaw);item.addProperty("upright",upright);trace.add(item);}
                    if(!finite||timeResets>0||upright<.5||root[2]<.4){terminated=true;break;}
                }
                double[] end=world.state(pelvis);JsonObject result=new JsonObject();result.addProperty("name",phase.name);result.addProperty("seconds",world.time()-startTime);
                result.addProperty("commandVx",phase.vx);result.addProperty("commandVy",phase.vy);result.addProperty("commandYawRate",phase.omega);
                result.addProperty("dx",end[0]-start[0]);result.addProperty("dy",end[1]-start[1]);result.addProperty("yawChangeRadians",unwrappedYaw-startYaw);
                result.addProperty("referenceSwitches",switches-startSwitches);result.add("referenceSequence",used);
                if(phase.name.equals("stop"))result.addProperty("maximumPlanarDrift",maximumStopDisplacement);
                if(phase.name.equals("feedback")){result.addProperty("targetDx",.18);result.addProperty("targetDy",.20);result.addProperty("finalErrorMetres",Math.hypot(targetX-end[0],targetY-end[1]));}
                phases.add(result);if(terminated)break;
            }
        }
        JsonObject result=new JsonObject();result.addProperty("name",scenario.name);result.addProperty("physicsSteps",steps);result.addProperty("policySteps",controller.policySteps());
        result.addProperty("minimumUpright",minimumUpright);result.addProperty("minimumHeight",minimumHeight);result.addProperty("maximumHeight",maximumHeight);
        result.addProperty("statesFinite",finite);result.addProperty("simulationTimeResets",timeResets);result.addProperty("terminatedEarly",terminated);result.addProperty("referenceSwitches",switches);
        result.add("phases",phases);result.add("trace",trace);return result;
    }
}
