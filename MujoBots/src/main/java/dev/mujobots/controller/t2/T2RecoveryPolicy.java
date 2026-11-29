package dev.mujobots.controller.t2;

import dev.mujobots.robot.DensePolicy;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtDouble;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Port of Arena T2RecoveryRuntime: preparation and 50 Hz learned trajectory tracking. */
final class T2RecoveryPolicy {
    private record Variant(String name,DensePolicy policy,double[][] position,double[][] velocity,
                           double[][] rotation,double[] scale,double[] kp,double[] kd,int filterSteps,
                           int[] segments,double[] preparePose) {
        int prepareSteps() {return Arrays.stream(segments).sum();}
        double[] gravity(int frame) {
            // The source matrix is row-major. R^T * (0,0,-1).
            return new double[]{-rotation[frame][6],-rotation[frame][7],-rotation[frame][8]};
        }
    }
    private static final class Assets {
        final T2Pack pack;
        final JsonObject PROFILE;
        final int[] TO_LAB,TO_URDF,ZERO;
        final Variant SUPINE,PRONE;
        Assets(T2Pack pack) {
            this.pack=pack;
            PROFILE=JsonParser.parseReader(new InputStreamReader(pack.resource(pack.parameters.get("recoveryProfile").getAsString()),StandardCharsets.UTF_8)).getAsJsonObject();
            TO_LAB=ints(PROFILE.getAsJsonArray("URDF_TO_LAB"));TO_URDF=ints(PROFILE.getAsJsonArray("LAB_TO_URDF"));
            ZERO=ints(PROFILE.getAsJsonArray("PRONE_ZERO_WAYPOINT_JOINTS"));SUPINE=load("supine");PRONE=load("prone");
        }
        Variant load(String name) {
            JsonObject data=PROFILE.getAsJsonObject("variants").getAsJsonObject(name);
            return new Variant(name,DensePolicy.load(pack.resource(pack.parameters.get(name).getAsString())),
                matrix(data,"positions"),matrix(data,"velocities"),rotations(data),
                values(data.getAsJsonArray("scale")),values(data.getAsJsonArray("kp")),values(data.getAsJsonArray("kd")),
                data.get("filterSteps").getAsInt(),ints(data.getAsJsonArray("prepareSegments")),
                data.get("preparePose").isJsonNull()?null:values(data.getAsJsonArray("preparePose")));
        }
    }
    private static final java.util.Map<String,Assets> CACHE=new java.util.LinkedHashMap<>();
    private static synchronized Assets assets(T2Pack pack){return CACHE.computeIfAbsent(pack.resourceRoot,key->new Assets(pack));}
    private final Assets assets;
    private final double[] reference;
    private Variant variant;
    private double[] prepareStart=new double[31],filterStart=new double[31],targets=new double[31],action=new double[31];
    private double[][] waypoints;
    private int step;
    private boolean waiting,started,finished;
    private long inferences;

    T2RecoveryPolicy(double[] reference) {this(T2Pack.instance(),reference);}
    T2RecoveryPolicy(T2Pack pack,double[] reference) {this.assets=assets(pack);this.reference=reference.clone();targets=reference.clone();}
    static DensePolicy network(String name) {var assets=assets(T2Pack.instance());return ("prone".equals(name)?assets.PRONE:assets.SUPINE).policy;}
    void start(double[] positions,double[] gravity) {
        variant=select(gravity);step=0;waiting=started=finished=false;inferences=0;
        prepareStart=floats(positions);targets=prepareStart.clone();filterStart=reference.clone();action=new double[31];
        if(variant.preparePose==null)waypoints=new double[][]{reorder(variant.position[0],assets.TO_URDF)};
        else {
            double[] sparse=prepareStart.clone();
            for(int index:assets.ZERO)sparse[index]=0;
            waypoints=new double[][]{sparse,variant.preparePose.clone()};
        }
    }
    private Variant select(double[] gravity) {
        double supine=dotNormalized(gravity,assets.SUPINE.gravity(0));
        double prone=dotNormalized(gravity,assets.PRONE.gravity(0));
        return prone>supine?assets.PRONE:assets.SUPINE;
    }
    private static double dotNormalized(double[] a,double[] b) {
        double aa=0,bb=0,ab=0;
        for(int i=0;i<3;i++){aa+=a[i]*a[i];bb+=b[i]*b[i];ab+=a[i]*b[i];}
        return ab/Math.max(1e-6,Math.sqrt(aa*bb));
    }
    double[] tick(double[] q,double[] dq,double[] gyro,double[] gravity) {
        if(finished)return targets.clone();
        if(step<variant.prepareSteps()) {
            double progress=smooth((step+1.)/variant.prepareSteps());
            int segment=0,cumulative=0;
            for(int i=0;i<variant.segments.length-1;i++) {
                if(progress>=(cumulative+variant.segments[i])/(double)variant.prepareSteps()) {
                    cumulative+=variant.segments[i];segment++;
                } else break;
            }
            double alpha=clamp((progress-cumulative/(double)variant.prepareSteps())/
                (variant.segments[segment]/(double)variant.prepareSteps()),0,1);
            double[] from=segment==0?prepareStart:waypoints[segment-1],to=waypoints[segment];
            for(int i=0;i<31;i++)targets[i]=(float)(from[i]+alpha*(to[i]-from[i]));
            step++;
            if(step==variant.prepareSteps()) {
                double[] urdf=new double[31];
                for(int i=0;i<31;i++)urdf[i]=(float)((targets[i]-reference[i])/variant.scale[i]);
                action=reorder(urdf,assets.TO_LAB);
                for(int i=0;i<31;i++)action[i]=clamp(action[i],-10,10);
                waiting=true;
            }
            return targets.clone();
        }
        if(waiting) {
            filterStart=floats(q);waiting=false;targets=filterStart.clone();return targets.clone();
        }
        int frame=Math.min(step-variant.prepareSteps(),variant.position.length-1);
        if(!started){filterStart=floats(q);started=true;}
        double[] observation=new double[164],position=floats(q),velocity=floats(dq);
        position[0]=position[1]=velocity[0]=velocity[1]=0;
        int index=0;
        for(double v:variant.position[frame])observation[index++]=v;
        for(double v:variant.velocity[frame])observation[index++]=v;
        for(double v:gravity)observation[index++]=(float)v;
        for(double v:variant.gravity(frame))observation[index++]=(float)v;
        for(double v:gyro)observation[index++]=clamp((float)v,-100,100);
        for(int j:assets.TO_LAB)observation[index++]=(float)(position[j]-(float)reference[j]);
        for(int j:assets.TO_LAB)observation[index++]=clamp(velocity[j],-100,100);
        for(double v:action)observation[index++]=v;
        float[] output=variant.policy.predict(observation);
        for(int i=0;i<31;i++)action[i]=clamp(output[i],-10,10);
        for(int i=0;i<31;i++) {
            double target=(float)((float)reference[i]+(float)((float)action[assets.TO_URDF[i]]*(float)variant.scale[i]));
            if(frame+1<variant.filterSteps)target=filterStart[i]+smooth((frame+1.)/variant.filterSteps)*(target-filterStart[i]);
            targets[i]=(float)target;
        }
        step++;inferences++;
        if(frame+1>=Math.min(variant.position.length,150))finished=true;
        return targets.clone();
    }
    double[] torque(double[] q,double[] dq) {
        double[] torque=new double[31];
        for(int i=0;i<31;i++)torque[i]=variant.kp[i]*(targets[i]-q[i])-variant.kd[i]*dq[i];
        return torque;
    }
    String variant(){return variant==null?"":variant.name;}
    boolean preparing(){return variant!=null&&step<variant.prepareSteps();}
    boolean finished(){return finished;}
    long inferences(){return inferences;}
    double[] targets(){return targets.clone();}
    double[] jointOrderedAction(){return variant==null||inferences==0?new double[0]:reorder(action,assets.TO_URDF);}
    NbtCompound save() {
        NbtCompound out=new NbtCompound();out.putString("variant",variant());
        out.putInt("step",step);out.putBoolean("waiting",waiting);out.putBoolean("started",started);
        out.putBoolean("finished",finished);out.putLong("inferences",inferences);
        put(out,"prepareStart",prepareStart);put(out,"filterStart",filterStart);put(out,"targets",targets);put(out,"action",action);
        if(waypoints!=null)for(int i=0;i<waypoints.length;i++)put(out,"waypoint"+i,waypoints[i]);
        return out;
    }
    void restore(NbtCompound in) {
        if(in.getString("variant").isEmpty())return;
        variant="prone".equals(in.getString("variant"))?assets.PRONE:assets.SUPINE;
        step=in.getInt("step");waiting=in.getBoolean("waiting");started=in.getBoolean("started");
        finished=in.getBoolean("finished");inferences=in.getLong("inferences");
        prepareStart=get(in,"prepareStart",31);filterStart=get(in,"filterStart",31);
        targets=get(in,"targets",31);action=get(in,"action",31);
        waypoints=new double[variant.preparePose==null?1:2][];
        for(int i=0;i<waypoints.length;i++)waypoints[i]=get(in,"waypoint"+i,31);
    }
    private static double[] values(JsonArray array){return array.asList().stream().mapToDouble(v->v.getAsDouble()).toArray();}
    private static int[] ints(JsonArray array){return array.asList().stream().mapToInt(v->v.getAsInt()).toArray();}
    private static double[][] matrix(JsonObject object,String key){
        return object.getAsJsonArray(key).asList().stream().map(v->values(v.getAsJsonArray())).toArray(double[][]::new);
    }
    private static double[][] rotations(JsonObject object) {
        return object.getAsJsonArray("rotations").asList().stream().map(v->v.getAsJsonArray().asList().stream()
            .flatMap(row->row.getAsJsonArray().asList().stream()).mapToDouble(n->n.getAsDouble()).toArray()).toArray(double[][]::new);
    }
    private static double[] floats(double[] values){double[] out=values.clone();for(int i=0;i<out.length;i++)out[i]=(float)out[i];return out;}
    private static double[] reorder(double[] values,int[] indices){double[] out=new double[indices.length];for(int i=0;i<out.length;i++)out[i]=values[indices[i]];return out;}
    private static double smooth(double x){x=clamp(x,0,1);return x*x*x*(10+x*(-15+6*x));}
    private static double clamp(double x,double a,double b){return Math.max(a,Math.min(b,x));}
    private static void put(NbtCompound out,String key,double[] values){NbtList list=new NbtList();for(double v:values)list.add(NbtDouble.of(v));out.put(key,list);}
    private static double[] get(NbtCompound in,String key,int size) {
        NbtList list=in.getList(key,NbtElement.DOUBLE_TYPE);if(list.size()!=size)throw new IllegalArgumentException("Recovery state size changed: "+key);
        double[] out=new double[size];for(int i=0;i<size;i++)out[i]=list.getDouble(i);return out;
    }
}
