package dev.mujobots.robot;

import com.google.gson.*;
import dev.mujobots.api.*;
import dev.mujobots.controller.policy.*;
import dev.mujocraft.api.RobotModel;
import dev.mujocraft.physics.*;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Actual local same-ID pack resources, contacts, controller restore and original ONNX WALK. */
class BoosterRecoveryNativeTest {
    private byte[] resource(String root,String name)throws Exception {
        try(var in=getClass().getResourceAsStream("/"+root+name)){assertNotNull(in,root+name);return in.readAllBytes();}
    }
    private JsonObject json(String root,String name)throws Exception {
        return JsonParser.parseString(new String(resource(root,name),StandardCharsets.UTF_8)).getAsJsonObject();
    }
    @Test void fourDirectionsWithPerturbationsRestoreAndWalkHandoff()throws Exception {
        Path evidence=System.getenv("MUJOBOTS_GAIT_EVIDENCE")==null?BoosterRecoveryTest.evidence():Path.of(System.getenv("MUJOBOTS_GAIT_EVIDENCE"));var results=new JsonArray();
        for(String robot:new String[]{"k1","t1"})for(String variant:new String[]{"facedown","faceup"})for(int seed:new int[]{317,851}) {
            String root="assets/mujobots/robots/booster_"+robot+"/";
            var spec=new PolicySpec(json(root,"policy.json"));
            assertTrue(spec.capabilities.recovery(),"Run with the actual local recovery jars, not baseline jars");
            var definition=new RobotDefinition(spec.id,"policy",robot,"robots/booster_"+robot+"/",json(root,"robot.json"));
            var pack=new PolicyPack(definition);
            java.util.function.Supplier<BoosterRecoveryPolicy> factory=()->BoosterRecoveryPolicy.load(spec,name->{
                try{return resource(root,name);}catch(Exception e){throw new IllegalStateException(e);}
            });
            var p=factory.get();var recovery=new BoosterRecoveryController(p);
            var walk=new Walk(spec,PolicyInference.load(pack));
            Path assets=Files.createTempDirectory("mujobots-"+robot+"-fdr-");
            for(String name:PolicySpec.strings(spec.data,"model_files")) {
                Path target=assets.resolve(name);Files.createDirectories(target.getParent());Files.write(target,resource(root,name));
            }
            var v=p.profile.getAsJsonObject("variants").getAsJsonObject(variant);
            double[] g=PolicySpec.numbers(v.getAsJsonArray("grav").get(0),3);
            double norm=Math.sqrt(Arrays.stream(g).map(x->x*x).sum());for(int i=0;i<3;i++)g[i]/=norm;
            double[] quat={1-g[2],-g[1],g[0],0};norm=Math.sqrt(Arrays.stream(quat).map(x->x*x).sum());
            for(int i=0;i<4;i++)quat[i]/=norm;
            double[] initial=PolicySpec.numbers(v.getAsJsonArray("joint").get(0),p.n);
            var random=new Random(seed);for(int i=0;i<initial.length;i++)initial[i]+=random.nextGaussian()*.005;
            String prefix="fdr_",body=prefix+spec.rootBody;
            String[] joints=Arrays.stream(spec.joints).map(x->prefix+x).toArray(String[]::new);
            String[] actuators=Arrays.stream(spec.actuators).map(x->prefix+x).toArray(String[]::new);
            boolean requested=false,recovered=false,restored=false;double recoveredAt=-1,startX=0,startY=0,minimum=1;
            var trace=new JsonArray();
            try(var world=PhysicsBackends.create(PhysicsBackends.MUJOCO)) {
                world.rebuild("""
                    <mujoco><option timestep='.002' integrator='implicitfast' gravity='0 0 -9.81'/>
                    <worldbody><geom type='plane' size='30 30 .1' friction='.8 .005 .0001' condim='3'/></worldbody></mujoco>
                    """,new RobotModel[]{new RobotModel(prefix,assets.resolve(spec.mjcf),spec.rootBody)});
                world.setState(body,new double[]{0,0,v.getAsJsonArray("height").get(0).getAsJsonArray().get(0).getAsDouble()+.04,quat[0],quat[1],quat[2],quat[3],0,0,0,0,0,0});
                world.jointPositions(joints,initial);
                for(int step=0;step<8500;step++) {
                    double[] q=world.jointPositions(joints),dq=world.jointVelocities(joints),state=world.state(body);
                    double[] orientation=Arrays.copyOfRange(state,3,7),gyro=Arrays.copyOfRange(state,10,13);
                    recovery.observe(orientation,gyro);
                    if(!requested&&step>=250&&recovery.status().available()){assertTrue(recovery.request());requested=true;}
                    if(recovery.consumeHandoff()) {
                        recovered=true;recoveredAt=world.time();startX=state[0];startY=state[1];
                        walk=new Walk(spec,PolicyInference.load(pack));
                    }
                    double[] torque;
                    if(recovery.status().ownsBody())torque=recovery.substep(q,dq,orientation,gyro);
                    else {
                        walk.walk(new double[]{recovered&&world.time()-recoveredAt>1?(spec.cyclic?.35:.6):0,0,0});
                        torque=walk.substep(q,dq,orientation,gyro);
                    }
                    for(double value:torque)assertTrue(Double.isFinite(value));
                    world.controls(actuators,torque);world.step(1);
                    for(double value:world.state(body))assertTrue(Double.isFinite(value));
                    if(!restored&&recovery.status().state()==RobotRecoveryStatus.State.RECOVERING) {
                        var saved=recovery.save();recovery=new BoosterRecoveryController(factory.get());recovery.restore(saved);
                        assertEquals(saved,recovery.save());restored=true;
                    }
                    double upright=-BoosterRecoveryPolicy.gravity(orientation)[2];
                    if(recovered&&world.time()-recoveredAt>1)minimum=Math.min(minimum,upright);
                    if(step%50==0) {
                        var sample=new JsonObject();sample.addProperty("time",world.time());sample.addProperty("height",state[2]);
                        sample.addProperty("upright",upright);sample.addProperty("state",recovery.status().state().name());sample.addProperty("x",state[0]);trace.add(sample);
                    }
                    if(recovered&&world.time()-recoveredAt>4)break;
                }
                double[] end=world.state(body);
                var result=new JsonObject();result.addProperty("robot",robot);result.addProperty("variant",variant);result.addProperty("seed",seed);
                result.addProperty("requested",requested);result.addProperty("recovered",recovered);result.addProperty("restoredMidRecovery",restored);
                result.addProperty("recoveredAt",recoveredAt);result.addProperty("minimumUprightAfterHandoff",minimum);
                result.addProperty("walkDisplacement",Math.hypot(end[0]-startX,end[1]-startY));result.addProperty("finalState",recovery.status().state().name());
                result.add("trace",trace);results.add(result);
                var receipt=new JsonObject();receipt.addProperty("rootWritesAfterInitialSetup",0);receipt.addProperty("jointWritesAfterInitialSetup",0);
                receipt.addProperty("scope","MujoCraft native bridge; actual same-ID local jars; 2 directions x 2 perturbation seeds per robot; original WALK");
                receipt.add("cases",results);Files.writeString(evidence.resolve("java-native-acceptance.json"),receipt.toString());
                assertTrue(recovered,robot+" "+variant+" seed="+seed+" failed; see receipt");
                assertTrue(restored,"Mid-recovery restore must be exercised");
                assertTrue(minimum>.8,robot+" "+variant+" lost upright after handoff: "+minimum);
                assertTrue(Math.hypot(end[0]-startX,end[1]-startY)>.25,robot+" must physically WALK");
            }
        }
    }
    private static final class Walk {
        private final PolicySpec spec;
        private final PolicyInference inference;
        private final PolicyObservation observation;
        private final CyclicPolicy cyclic;
        private final double[] command=new double[3],targets;
        private float[] last;
        private int countdown;
        Walk(PolicySpec spec,PolicyInference inference) {
            this.spec=spec;this.inference=inference;observation=new PolicyObservation(spec);
            cyclic=spec.cyclic?new CyclicPolicy(spec):null;if(cyclic!=null)cyclic.initialize(inference,null);
            targets=spec.defaults.clone();for(int i=0;i<targets.length;i++)targets[i]=(float)targets[i];
            last=new float[spec.actionJoints.length];
        }
        void walk(double[] value){System.arraycopy(value,0,command,0,3);if(cyclic!=null)cyclic.walk(value);}
        double[] substep(double[] q,double[] dq,double[] orientation,double[] gyro) {
            if(cyclic!=null)return cyclic.substep(q,dq,orientation,gyro);
            if(countdown==0) {
                double[] root=new double[13];System.arraycopy(orientation,0,root,3,4);System.arraycopy(gyro,0,root,10,3);
                float[] raw=inference.infer(observation.build(observation.context(root,q,dq,last,command)));
                double[] desired=spec.defaults.clone(),clip=PolicySpec.range(spec.action,"clip");
                double alpha=spec.action.get("filter").getAsDouble();
                for(int i=0;i<raw.length;i++) {
                    last[i]=(float)Math.clamp(raw[i],clip[0],clip[1]);
                    float scaled=(last[i]+(float)spec.bias[i])*(float)spec.scale[i];
                    desired[spec.actionIndices[i]]=(float)(scaled+(float)spec.offset[i]);
                }
                for(int i=0;i<targets.length;i++)targets[i]=(float)((float)targets[i]+(float)((float)alpha*((float)desired[i]-(float)targets[i])));
                countdown=spec.period;
            }
            countdown--;double[] torque=new double[q.length];
            for(int i=0;i<q.length;i++)torque[i]=Math.clamp((float)((float)((float)spec.kp[i]*((float)targets[i]-(float)q[i]))
                -(float)((float)spec.kd[i]*(float)dq[i])),-spec.effort[i],spec.effort[i]);
            return torque;
        }
    }
}
