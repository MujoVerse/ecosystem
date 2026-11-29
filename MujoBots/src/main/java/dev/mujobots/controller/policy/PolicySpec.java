package dev.mujobots.controller.policy;

import com.google.gson.*;
import dev.mujobots.api.*;
import dev.mujobots.pack.PackValidator;
import java.util.*;

/** Versioned policy data, usable without loading an inference library. */
public final class PolicySpec {
    public final JsonObject data, observation, action, actuation, network;
    public final String id,mjcf,rootBody;
    public final String[] joints,bodies,actuators,actionJoints;
    public final double[] defaults,initialPose,kp,kd,effort,scale,offset,bias,imuPosition,imuQuaternion;
    public final int[] actionIndices;
    public final int period,observationWidth;
    public final boolean floatState,floatAction,positionActuation;
    public final boolean cyclic;
    public final RobotCapabilities capabilities;
    public PolicySpec(JsonObject data) {
        this.data=data.deepCopy();
        check(text(data,"format").equals("mujobots-policy")&&integer(data,"version")==1&&text(data,"kind").equals("policy"),"format/version/kind");
        id=text(data,"id");mjcf=PackValidator.path(text(data,"mjcf"));rootBody=text(data,"root_body");
        joints=strings(data,"joints");bodies=strings(data,"bodies");
        check(Arrays.asList(bodies).contains(rootBody),"unknown root body");
        double[] mass=numbers(data.get("mass"),1);check(mass[0]>0,"positive MJCF body mass");
        if(data.has("view")) {
            var view=data.getAsJsonObject("view");check(Arrays.asList(bodies).contains(text(view,"body")),"unknown view body");
            numbers(view.get("offset"),3);
        }
        for(String foot:stringsOrEmpty(data,"feet"))check(Arrays.asList(bodies).contains(foot),"unknown foot body");
        var pose=data.getAsJsonObject("default");
        text(pose,"keyframe");defaults=numbers(pose.get("joint_pos"),joints.length);initialPose=numbers(pose.get("root_pose"),7);
        check(initialPose[2]>0&&Math.abs(Arrays.stream(initialPose,3,7).map(v->v*v).sum()-1)<1e-6,"initial root pose");
        double dt=data.get("control_dt").getAsDouble();
        check(Double.isFinite(dt)&&dt>=.002&&Math.abs(dt/.002-Math.rint(dt/.002))<1e-9,"control_dt must be a multiple of 2 ms");
        period=(int)Math.round(dt/.002);
        String initial=data.has("initial_inference")?text(data,"initial_inference"):"immediate";
        check(initial.equals("immediate")||initial.equals("last_substep"),"initial inference");
        observation=data.getAsJsonObject("observation");action=data.getAsJsonObject("action");actuation=data.getAsJsonObject("actuation");
        floatState=dtype(observation,"state_dtype");floatAction=dtype(action,"dtype");
        actionJoints=strings(action,"joints");actionIndices=indices(actionJoints);
        scale=numbers(action.has("scale")?action.get("scale"):new JsonPrimitive(1),actionJoints.length);
        offset=numbers(action.has("offset")?action.get("offset"):new JsonPrimitive(0),actionJoints.length);
        bias=numbers(action.has("bias")?action.get("bias"):new JsonPrimitive(0),actionJoints.length);
        range(action,"clip");double alpha=action.has("filter")?action.get("filter").getAsDouble():1;
        check(Double.isFinite(alpha)&&alpha>0&&alpha<=1,"action filter");
        actuators=strings(actuation,"actuators");check(actuators.length==joints.length,"one actuator per joint");
        String type=text(actuation,"type");check(type.equals("pd")||type.equals("position"),"actuation type");positionActuation=type.equals("position");
        kp=positionActuation?new double[0]:numbers(actuation.get("kp"),joints.length);
        kd=positionActuation?new double[0]:numbers(actuation.get("kd"),joints.length);
        effort=positionActuation?new double[0]:numbers(actuation.get("effort"),joints.length);
        for(double[] values:List.of(kp,kd,effort))for(double v:values)check(v>=0,"negative gain/effort");
        var imu=observation.has("imu")?observation.getAsJsonObject("imu"):new JsonObject();
        check(!imu.has("body")||text(imu,"body").equals(rootBody),"B1 IMU must be fixed on root");
        imuPosition=imu.has("position")?numbers(imu.get("position"),3):new double[3];
        imuQuaternion=imu.has("quaternion")?numbers(imu.get("quaternion"),4):new double[]{1,0,0,0};
        check(Math.abs(Arrays.stream(imuQuaternion).map(v->v*v).sum()-1)<1e-6,"IMU quaternion");
        ObservationTerm.registerDefaults();
        int width=0;
        boolean phaseLayout=observation.has("layout")&&text(observation,"layout").equals("cyclic_history");
        check(phaseLayout||observation.has("terms")&&observation.getAsJsonArray("terms").size()>0,"observation terms");
        for(var value:observation.has("terms")?observation.getAsJsonArray("terms"):new JsonArray()) {
            var term=value.getAsJsonObject();String name=text(term,"term");ObservationTerm.get(name);
            check(!term.has("joints")||name.equals("joint_pos_rel")||name.equals("joint_vel"),"joint selector only applies to joint terms");
            int size=switch(name) {
                case "joint_pos_rel","joint_vel" -> term.has("joints")?indices(strings(term,"joints")).length:joints.length;
                case "last_action" -> actionJoints.length;
                default -> 3;
            };
            numbers(term.has("scale")?term.get("scale"):new JsonPrimitive(1),size);
            range(term,"clip");width+=size*historyLength(term);
        }
        range(observation,"clip");
        cyclic=observation.has("layout")&&text(observation,"layout").equals("cyclic_history");
        check(cyclic||!action.has("frequency")||!action.get("frequency").getAsBoolean(),"term observations require joint-only actions");
        check(cyclic||(!observation.has("layout")||text(observation,"layout").equals("terms"))&&!data.has("ball_skill"),"unknown observation layout or ball skill without cyclic walking");
        observationWidth=cyclic?CyclicSpec.validate(this):width*historyLength(observation);
        var models=data.getAsJsonArray("models");check(models!=null&&models.size()==1,"B1 requires one model");
        network=models.get(0).getAsJsonObject();PackValidator.path(text(network,"file"));text(network,"input");text(network,"output");
        var shape=network.getAsJsonArray("input_shape");
        check(shape!=null&&(shape.size()==1&&shape.get(0).getAsInt()==observationWidth
            ||shape.size()==2&&shape.get(0).getAsInt()==1&&shape.get(1).getAsInt()==observationWidth),"model input shape");
        for(String key:List.of("input_dtype","output_dtype"))
            check(!network.has(key)||text(network,key).equals("float32"),"model "+key+" must be float32");
        if(network.has("output_shape"))check(Arrays.equals(
            network.getAsJsonArray("output_shape").asList().stream().mapToLong(v->v.getAsLong()).toArray(),
            shape.size()==1?new long[]{actionWidth()}:new long[]{1,actionWidth()}),"model output shape");
        var commands=data.getAsJsonArray("commands");check(commands!=null&&commands.size()==3,"three commands");
        double[][] limits=new double[3][];
        String[] names={"vx","vy","yaw"};
        for(int i=0;i<3;i++) {
            var command=commands.get(i).getAsJsonObject();check(text(command,"name").equals(names[i]),"command order vx,vy,yaw");
            limits[i]=numbers(command.get("limits"),2);check(limits[i][0]<=0&&limits[i][1]>=0,"command envelope");
            if(i>0)check(limits[i][0]==-limits[i][1],"symmetric lateral/yaw commands");
        }
        boolean ball=data.has("ball_skill");double[] speed=ball?numbers(data.getAsJsonObject("ball_skill").get("speed"),2):new double[2];
        if(data.has("recovery")) {
            var recovery=data.getAsJsonObject("recovery");
            check(!positionActuation&&(id.equals("booster_k1")||id.equals("booster_t1")),"recovery requires serial Booster PD");
            check(text(recovery,"kind").equals("booster-serial-fdr-v1"),"recovery kind");
            PackValidator.path(text(recovery,"profile"));
            check(text(recovery,"sha256").matches("[0-9a-f]{64}"),"recovery profile hash");
        }
        capabilities=new RobotCapabilities(limits[0][0],limits[0][1],limits[1][1],limits[2][1],0,0,0,0,ball,speed[0],speed[1],data.has("recovery"),false);
        var files=List.of(strings(data,"model_files"));check(files.contains(mjcf),"model_files must include MJCF");
        for(String name:files)PackValidator.path(name);
        if(data.has("parity"))PackValidator.path(text(data,"parity"));
    }
    public long[] inputShape(){return network.getAsJsonArray("input_shape").asList().stream().mapToLong(v->v.getAsLong()).toArray();}
    public int actionWidth(){return actionJoints.length+(cyclic?1:0);}
    public long[] outputShape(){return inputShape().length==1?new long[]{actionWidth()}:new long[]{1,actionWidth()};}
    public JsonObject ballNetwork(){return data.has("ball_skill")?data.getAsJsonObject("ball_skill").getAsJsonObject("model"):null;}
    public static void check(boolean valid,String detail) {if(!valid)throw new IllegalArgumentException("policy: "+detail);}
    public static String text(JsonObject data,String key) {
        check(data!=null&&data.has(key)&&data.get(key).isJsonPrimitive()&&data.getAsJsonPrimitive(key).isString()&&!data.get(key).getAsString().isEmpty(),"missing string "+key);
        return data.get(key).getAsString();
    }
    public static int integer(JsonObject data,String key) {
        check(data.has(key)&&data.get(key).isJsonPrimitive()&&data.getAsJsonPrimitive(key).isNumber()&&data.get(key).getAsString().matches("[0-9]+"),"integer "+key);
        return data.get(key).getAsInt();
    }
    public static String[] strings(JsonObject data,String key) {
        check(data.has(key)&&data.get(key).isJsonArray()&&!data.getAsJsonArray(key).isEmpty(),"array "+key);
        var values=data.getAsJsonArray(key);String[] names=new String[values.size()];
        for(int i=0;i<names.length;i++) {
            var value=values.get(i);check(value.isJsonPrimitive()&&value.getAsJsonPrimitive().isString()&&!value.getAsString().isEmpty(),"name "+key);
            names[i]=value.getAsString();
        }
        check(new HashSet<>(List.of(names)).size()==names.length,"duplicate "+key);return names;
    }
    public static String[] stringsOrEmpty(JsonObject data,String key) {
        if(!data.has(key))return new String[0];
        check(data.get(key).isJsonArray(),"array "+key);
        return data.getAsJsonArray(key).isEmpty()?new String[0]:strings(data,key);
    }
    public static double[] numbers(JsonElement data,int count) {
        check(data!=null,"missing numeric value");double[] values=new double[count];
        if(data.isJsonArray())check(data.getAsJsonArray().size()==count,"numeric vector width");
        for(int i=0;i<count;i++) {
            var v=data.isJsonArray()?data.getAsJsonArray().get(i):data;
            check(v.isJsonPrimitive()&&v.getAsJsonPrimitive().isNumber()&&Double.isFinite(v.getAsDouble()),"finite number");values[i]=v.getAsDouble();
        }
        return values;
    }
    public int[] indices(String[] selected) {
        int[] result=new int[selected.length];
        for(int i=0;i<result.length;i++){result[i]=Arrays.asList(joints).indexOf(selected[i]);check(result[i]>=0,"unknown joint "+selected[i]);}
        return result;
    }
    public static double[] range(JsonObject data,String key) {
        if(!data.has(key))return new double[]{Double.NEGATIVE_INFINITY,Double.POSITIVE_INFINITY};
        double[] bounds=numbers(data.get(key),2);check(bounds[0]<=bounds[1],"ordered "+key);return bounds;
    }
    public static int historyLength(JsonObject term) {
        if(!term.has("history"))return 1;
        var history=term.getAsJsonObject("history");int length=history.has("length")?integer(history,"length"):1;check(length>0,"positive history");
        String init=history.has("init")?text(history,"init"):"zeros";check(init.equals("zeros")||init.equals("repeat"),"history initialization");return length;
    }
    private static boolean dtype(JsonObject data,String key) {
        String value=data.has(key)?text(data,key):"float64";
        check(value.equals("float32")||value.equals("float64"),"dtype");return value.equals("float32");
    }
}
