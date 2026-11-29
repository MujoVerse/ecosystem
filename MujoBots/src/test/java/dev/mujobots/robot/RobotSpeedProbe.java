package dev.mujobots.robot;

import com.google.gson.*;
import dev.mujobots.api.*;
import dev.mujobots.controller.g1.*;
import dev.mujobots.controller.t2.*;
import dev.mujobots.controller.policy.*;
import dev.mujocraft.api.RobotModel;
import dev.mujocraft.physics.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Supplier;

/** Opt-in flat-ground calibration using the shipped Java observations, networks and native contacts. */
public final class RobotSpeedProbe {
    private static final Gson GSON=new GsonBuilder().setPrettyPrinting().create();
    private static final double DT=.002;
    private static final int STEPS=9000;
    private record Session(String[] joints,String[] actuators,double[] home,double height,Control control) {}
    private interface Control { double[] step(double[] root,double[] q,double[] dq,double[] command); }
    private static JsonObject json(String name)throws Exception {
        try(var in=RobotSpeedProbe.class.getClassLoader().getResourceAsStream(name)) {
            if(in==null)throw new IllegalStateException("Missing installed probe resource "+name);
            return JsonParser.parseString(new String(in.readAllBytes(),StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }
    public static void main(String[] args)throws Exception {
        Path output=Path.of(args.length==0?"build/reports/speed-probe":args[0]).toAbsolutePath();
        Files.createDirectories(output);
        String targets=System.getProperty("mujobots.speedProbe.targets","t2,g1,booster_k1@official,booster_t1@official");
        var report=new JsonObject();
        report.addProperty("backend",PhysicsBackends.version(PhysicsBackends.MUJOCO));
        report.addProperty("scope","Single-axis flat-ground command bounds, not an absolute physical maximum or a combined-command guarantee");
        report.addProperty("protocol","2 s stand; 2 s linear ramp; 2 s settle; 10 s measure; 2 s stop; 2 joint/tilt perturbation seeds");
        report.addProperty("physics_dt",DT);report.addProperty("root_writes_after_initialization",0);
        report.addProperty("joint_writes_after_initialization",0);
        report.addProperty("minimum_upright",.8);report.addProperty("minimum_height_fraction",.65);
        report.addProperty("maximum_tracking_error_fraction",.3);
        report.addProperty("maximum_tracking_error_absolute",.12);
        report.addProperty("linear_resolution",.1);report.addProperty("angular_resolution",.2);
        report.addProperty("selection","Highest worst-seed achieved speed among passing commands; ignore gains <= 0.02 to avoid raising commands on a speed plateau");
        JsonObject prior=Files.exists(output.resolve("measurements.json"))?
            JsonParser.parseString(Files.readString(output.resolve("measurements.json"))).getAsJsonObject().getAsJsonObject("robots"):new JsonObject();
        var results=prior.deepCopy();report.add("robots",results);
        var config=new JsonObject();config.addProperty("version",1);var configRobots=new JsonObject();config.add("robots",configRobots);
        for(String target:targets.split(",")) {
            String[] split=target.split("@");String id=split[0],root="assets/mujobots/robots/"+id+"/";
            JsonObject metadata=json(root+"robot.json");
            var definition=new RobotDefinition(id,metadata.get("kind").getAsString(),"probe","robots/"+id+"/",metadata);
            var selected=RobotMotionProfiles.select(definition,split.length>1?split[1]:"");
            String profile=RobotSpeedLimits.profile(selected);
            var profiles=new JsonObject();profiles.add(profile,new RobotSpeedLimits.Envelope(-10,10,10,10).json());configRobots.add(id,profiles);
            Path overrides=output.resolve("probe-only-overrides.json");
            Files.writeString(overrides,GSON.toJson(config));
            RobotSpeedLimits.initialize(overrides,List.of());
            var robot=results.has(target)?results.getAsJsonObject(target):new JsonObject();results.add(target,robot);
            var fingerprint=fingerprints(selected);
            if(robot.has("asset_sha256")) {
                boolean changed=false;
                for(var entry:robot.getAsJsonObject("asset_sha256").entrySet())
                    if(!entry.getKey().equals("robot.json")&&!entry.getKey().endsWith("policy.json")
                            &&!entry.getValue().equals(fingerprint.get(entry.getKey())))changed=true;
                if(changed)robot=new JsonObject();
            }
            results.add(target,robot);robot.add("asset_sha256",fingerprint);
            var cases=robot.has("cases")?robot.getAsJsonArray("cases"):new JsonArray();robot.add("cases",cases);
            double[] accepted=new double[6];
            double[] bounds=id.equals("g1")?new double[]{.7,.9,1,1,4,4}:new double[]{6,3,3,3,6,6};
            for(int direction=0;direction<6;direction++) {
                double resolution=direction<4?.1:.2,highest=0,bestSpeed=0;
                for(int index=1;index*resolution<=bounds[direction]+1e-6;index++) {
                    double value=Math.round(index*resolution*100)/100.;
                    boolean passed=true,unsafe=false;double achieved=Double.POSITIVE_INFINITY;
                    for(int seed:new int[]{317,851}) {
                        JsonObject trial=null;
                        for(var saved:cases) {
                            var candidate=saved.getAsJsonObject();
                            if(candidate.get("direction").getAsInt()==direction&&candidate.get("seed").getAsInt()==seed
                                    &&Math.abs(candidate.get("command").getAsDouble()-(direction%2==0?value:-value))<1e-8) {
                                trial=candidate;break;
                            }
                        }
                        boolean cached=trial!=null;
                        if(!cached){trial=trial(selected,direction,value,seed);cases.add(trial);}
                        passed&=trial.get("passed").getAsBoolean();
                        achieved=Math.min(achieved,Math.abs(trial.get("measured_speed").getAsDouble()));
                        unsafe|=trial.get("minimum_upright").getAsDouble()<.8
                            ||trial.get("measured_seconds").getAsDouble()<9.99;
                        if(!cached) {
                            Files.writeString(output.resolve("measurements.json"),GSON.toJson(report)+"\n");
                            System.out.printf(Locale.ROOT,"%s dir=%d command=%.2f seed=%d speed=%.3f upright=%.3f %s%n",
                                target,direction,value,seed,trial.get("measured_speed").getAsDouble(),trial.get("minimum_upright").getAsDouble(),
                                trial.get("passed").getAsBoolean()?"PASS":"FAIL");
                        }
                    }
                    if(unsafe&&highest>0)break;
                    if(passed&&achieved>bestSpeed+.02){highest=value;bestSpeed=achieved;}
                }
                accepted[direction]=highest;
            }
            var envelope=new RobotSpeedLimits.Envelope(-accepted[1],accepted[0],Math.min(accepted[2],accepted[3]),Math.min(accepted[4],accepted[5]));
            robot.add("selected_limits",envelope.json());
            robot.add("directional_limits",GSON.toJsonTree(accepted));
            robot.add("search_ceiling",GSON.toJsonTree(bounds));
            Files.writeString(output.resolve("measurements.json"),GSON.toJson(report)+"\n");
        }
    }
    private static JsonObject fingerprints(RobotDefinition definition)throws Exception {
        String root="assets/mujobots/"+definition.root();
        var names=new TreeSet<String>();names.add("robot.json");names.add(definition.string("mjcf","model.xml"));
        if(definition.kind().equals("policy")) {
            var policy=json(root+definition.string("policy","policy.json"));names.add(definition.string("policy","policy.json"));
            for(var network:policy.getAsJsonArray("models"))names.add(network.getAsJsonObject().get("file").getAsString());
            for(var file:policy.getAsJsonArray("model_files"))names.add(file.getAsString());
            var contract=policy.deepCopy();
            for(String field:List.of("commands","reference","recovery","ball_skill","parity"))contract.remove(field);
            var result=contract.toString().getBytes(StandardCharsets.UTF_8);
            names.add("@control-contract:"+BoosterRecoveryPolicy.sha256(result));
        } else {
            var parameters=definition.parameters();
            for(String key:List.of("walk","encoder","decoder","motions"))if(parameters.has(key))names.add(parameters.get(key).getAsString());
            names.add(definition.data().getAsJsonObject("joints").get("profile").getAsString());
            if(parameters.has("motions"))for(var motion:json(root+parameters.get("motions").getAsString()).entrySet())
                names.add(motion.getValue().getAsJsonObject().get("resource").getAsString());
            if(parameters.has("manifest"))for(var file:json(root+parameters.get("manifest").getAsString()).getAsJsonArray("modelFiles"))
                names.add(file.getAsString());
        }
        var result=new JsonObject();
        for(String name:names) {
            if(name.startsWith("@control-contract:")){result.addProperty("control_contract",name.substring("@control-contract:".length()));continue;}
            try(var input=RobotSpeedProbe.class.getClassLoader().getResourceAsStream(root+name)) {
            if(input==null)throw new IllegalStateException("Missing fingerprint asset "+root+name);
            result.addProperty(name,BoosterRecoveryPolicy.sha256(input.readAllBytes()));
            }
        }
        return result;
    }
    private static JsonObject trial(RobotDefinition definition,int direction,double value,int seed)throws Exception {
        String root="assets/mujobots/"+definition.root();
        String mjcf=definition.string("mjcf","model.xml"),body=definition.kind().equals("builtin:g1")?"pelvis":"trunk";
        Path xml=Path.of(RobotSpeedProbe.class.getClassLoader().getResource(root+mjcf).toURI());
        Supplier<Session> factory;
        if(definition.kind().equals("builtin:t2")) {
            var pack=new T2Pack(definition);
            factory=()->{
                var c=new T2WalkController(pack);
                return new Session(pack.joints,pack.joints,pack.defaults,.98,(state,q,dq,command)->{
                    c.command(command[0],command[1],command[2]);
                    return c.substep(q,dq,Arrays.copyOfRange(state,3,7),Arrays.copyOfRange(state,10,13));
                });
            };
        } else if(definition.kind().equals("builtin:g1")) {
            var pack=new G1Pack(definition);
            factory=()->{
                var c=new G1SonicController(pack);
                return new Session(pack.joints,pack.joints,pack.defaults,pack.rootHeight,(state,q,dq,command)->{
                    c.command(command[0],command[1],command[2]);
                    return c.substep(q,dq,Arrays.copyOfRange(state,3,7),Arrays.copyOfRange(state,10,13));
                });
            };
        } else {
            var pack=new PolicyPack(definition);var spec=pack.spec;
            body=spec.rootBody;
            factory=()->new Session(spec.joints,spec.actuators,spec.defaults,spec.initialPose[2],new PolicyControl(spec,PolicyInference.load(pack)));
        }
        Session session=factory.get();String prefix="probe_";
        String[] joints=Arrays.stream(session.joints()).map(j->prefix+j).toArray(String[]::new);
        String[] actuators=Arrays.stream(session.actuators()).map(j->prefix+j).toArray(String[]::new);
        double minimum=1,minHeight=Double.POSITIVE_INFINITY,total=0,absoluteError=0,elapsed=0,maxOffAxis=0,previousYaw=0;
        boolean finite=true;int axis=direction/2;double sign=direction%2==0?1:-1;
        var trace=new JsonArray();
        try(var world=PhysicsBackends.create(PhysicsBackends.MUJOCO)) {
            world.rebuild("<mujoco><option timestep='.002' integrator='implicitfast'/><worldbody><geom type='plane' size='100 100 .1' friction='.8 .005 .0001' condim='3'/></worldbody></mujoco>",
                new RobotModel[]{new RobotModel(prefix,xml,body)});
            var random=new Random(seed);double tilt=seed==317?.006:-.006;
            double[] home=session.home().clone();for(int i=0;i<home.length;i++)home[i]+=random.nextGaussian()*.001;
            world.jointPositions(joints,home);
            world.setState(prefix+body,new double[]{0,0,session.height(),Math.cos(tilt/2),Math.sin(tilt/2),0,0,0,0,0,0,0,0});
            for(int step=0;step<STEPS;step++) {
                double time=step*DT,amplitude=time<2?0:time<4?(time-2)/2:time<16?1:0;
                double[] command=new double[3];command[axis]=sign*value*amplitude;
                double[] state=world.state(prefix+body),q=world.jointPositions(joints),dq=world.jointVelocities(joints);
                double[] torque=session.control().step(state,q,dq,command);
                for(double v:torque)finite&=Double.isFinite(v);
                if(!finite)break;
                world.controls(actuators,torque);world.step(1);state=world.state(prefix+body);
                for(double v:state)finite&=Double.isFinite(v);
                double upright=1-2*(state[4]*state[4]+state[5]*state[5]);
                minimum=Math.min(minimum,upright);minHeight=Math.min(minHeight,state[2]);
                double yaw=Math.atan2(2*(state[3]*state[6]+state[4]*state[5]),1-2*(state[5]*state[5]+state[6]*state[6]));
                double vx=Math.cos(yaw)*state[7]+Math.sin(yaw)*state[8],vy=-Math.sin(yaw)*state[7]+Math.cos(yaw)*state[8];
                double yawRate=Math.atan2(Math.sin(yaw-previousYaw),Math.cos(yaw-previousYaw))/DT;previousYaw=yaw;
                if(time>=6&&time<16) {
                    double measured=axis==0?vx:axis==1?vy:yawRate;
                    total+=measured*DT;absoluteError+=Math.abs(measured-sign*value)*DT;elapsed+=DT;
                    maxOffAxis=Math.max(maxOffAxis,axis==0?Math.abs(vy):axis==1?Math.abs(vx):Math.hypot(vx,vy));
                }
                if(step%100==0) {
                    var item=new JsonObject();item.addProperty("time",world.time());item.addProperty("x",state[0]);item.addProperty("y",state[1]);
                    item.addProperty("height",state[2]);item.addProperty("upright",upright);item.addProperty("vx",vx);item.addProperty("vy",vy);item.addProperty("yaw_rate",yawRate);
                    trace.add(item);
                }
                if(!finite||upright<.5||state[2]<session.height()*.45)break;
            }
        }
        double measured=elapsed>0?total/elapsed:0,error=Math.abs(measured-sign*value);
        boolean passed=finite&&elapsed>9.99&&minimum>=.8&&minHeight>=session.height()*.65&&error<=Math.max(.12,.3*value)
            &&sign*measured>=value*.5;
        var result=new JsonObject();result.addProperty("direction",direction);result.addProperty("command",sign*value);result.addProperty("seed",seed);
        result.addProperty("passed",passed);result.addProperty("measured_speed",measured);result.addProperty("minimum_upright",minimum);
        result.addProperty("minimum_height",minHeight);result.addProperty("measured_seconds",elapsed);
        result.addProperty("mean_absolute_tracking_error",elapsed>0?absoluteError/elapsed:0);result.addProperty("mean_tracking_error",error);
        result.addProperty("maximum_off_axis_speed",maxOffAxis);result.add("trace",trace);return result;
    }
    private static final class PolicyControl implements Control {
        private final PolicySpec spec;private final PolicyInference inference;private final PolicyObservation observation;private final CyclicPolicy cyclic;
        private double[] targets;private float[] last;private int countdown;
        PolicyControl(PolicySpec spec,PolicyInference inference) {
            this.spec=spec;this.inference=inference;observation=new PolicyObservation(spec);
            targets=spec.defaults.clone();if(spec.floatAction)for(int i=0;i<targets.length;i++)targets[i]=(float)targets[i];
            last=new float[spec.actionJoints.length];cyclic=spec.cyclic?new CyclicPolicy(spec):null;if(cyclic!=null)cyclic.initialize(inference,null);
        }
        @Override public double[] step(double[] root,double[] q,double[] dq,double[] command) {
            if(cyclic!=null){cyclic.walk(command);return cyclic.substep(q,dq,Arrays.copyOfRange(root,3,7),Arrays.copyOfRange(root,10,13));}
            if(countdown==0) {
                float[] raw=inference.infer(observation.build(observation.context(root,q,dq,last,command)));
                double[] desired=spec.defaults.clone(),clip=PolicySpec.range(spec.action,"clip");
                for(int i=0;i<last.length;i++) {
                    last[i]=(float)Math.clamp(raw[i],clip[0],clip[1]);
                    if(spec.floatAction)desired[spec.actionIndices[i]]=(float)((float)((last[i]+(float)spec.bias[i])*(float)spec.scale[i])+(float)spec.offset[i]);
                    else desired[spec.actionIndices[i]]=(last[i]+spec.bias[i])*spec.scale[i]+spec.offset[i];
                }
                double alpha=spec.action.has("filter")?spec.action.get("filter").getAsDouble():1;
                for(int i=0;i<targets.length;i++)targets[i]=spec.floatAction?(float)((float)targets[i]+(float)((float)alpha*((float)desired[i]-(float)targets[i]))):
                    targets[i]+alpha*(desired[i]-targets[i]);
                countdown=spec.period;
            }
            countdown--;double[] torque=new double[q.length];
            for(int i=0;i<q.length;i++)torque[i]=spec.floatState?
                Math.clamp((float)((float)((float)spec.kp[i]*((float)targets[i]-(float)q[i]))-(float)((float)spec.kd[i]*(float)dq[i])),-spec.effort[i],spec.effort[i]):
                Math.clamp(spec.kp[i]*(targets[i]-q[i])-spec.kd[i]*dq[i],-spec.effort[i],spec.effort[i]);
            return torque;
        }
    }
}
