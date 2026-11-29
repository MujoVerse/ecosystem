package dev.mujobots.controller.policy;

import com.google.gson.*;
import dev.mujobots.api.ObservationTerm;
import net.minecraft.nbt.*;
import java.util.*;

/** Builds float32 tensors in registered term order, preserving deployment history. */
public final class PolicyObservation {
    private final PolicySpec spec;
    private record Term(ObservationTerm reader,int[] selected,double[] scale,double[] clip,History history) {}
    private final List<Term> terms=new ArrayList<>();
    private final History history;
    private final double[] clip,imuQuaternion;
    private final int frameWidth;
    public PolicyObservation(PolicySpec spec) {
        this.spec=spec;
        int width=0;
        for(var element:spec.observation.has("terms")?spec.observation.getAsJsonArray("terms"):new JsonArray()) {
            var term=element.getAsJsonObject();String name=PolicySpec.text(term,"term");
            int[] selected=term.has("joints")?spec.indices(PolicySpec.strings(term,"joints")):null;
            int size=switch(name) {
                case "joint_pos_rel","joint_vel" -> selected==null?spec.joints.length:selected.length;
                case "last_action" -> spec.actionJoints.length;
                default -> 3;
            };
            var termHistory=new History(term,size);
            terms.add(new Term(ObservationTerm.get(name),selected,
                PolicySpec.numbers(term.has("scale")?term.get("scale"):new JsonPrimitive(1),size),
                PolicySpec.range(term,"clip"),termHistory));
            width+=size*termHistory.length;
        }
        frameWidth=width;history=new History(spec.observation,width);
        clip=PolicySpec.range(spec.observation,"clip");
        imuQuaternion=spec.imuQuaternion.clone();
        for(int i=0;i<imuQuaternion.length;i++)imuQuaternion[i]=rounded(imuQuaternion[i]);
    }
    private double rounded(double value){return spec.floatState?(float)value:value;}
    public ObservationTerm.Context context(double[] root,double[] q,double[] dq,float[] last,double[] command) {
        double[] quat=Arrays.copyOfRange(root,3,7),gyro=Arrays.copyOfRange(root,10,13),linear=Arrays.copyOfRange(root,7,10);
        double[] position=new double[q.length],velocity=new double[dq.length],previous=new double[last.length],commands=command.clone();
        for(int i=0;i<4;i++)quat[i]=rounded(quat[i]);
        for(int i=0;i<3;i++){gyro[i]=rounded(gyro[i]);linear[i]=rounded(linear[i]);commands[i]=rounded(commands[i]);}
        for(int i=0;i<q.length;i++){position[i]=rounded(rounded(q[i])-rounded(spec.defaults[i]));velocity[i]=rounded(dq[i]);}
        for(int i=0;i<last.length;i++)previous[i]=last[i];
        double[] gravity=inverse(quat,new double[]{0,0,-1},spec.floatState);
        linear=inverse(quat,linear,spec.floatState);
        double[] point=spec.imuPosition.clone();for(int i=0;i<3;i++)point[i]=rounded(point[i]);
        double[] cross=cross(gyro,point,spec.floatState);
        for(int i=0;i<3;i++)linear[i]=rounded(linear[i]+cross[i]);
        return new ObservationTerm.Context(inverse(imuQuaternion,gyro,spec.floatState),
            inverse(imuQuaternion,gravity,spec.floatState),inverse(imuQuaternion,linear,spec.floatState),
            position,velocity,previous,commands);
    }
    public float[] build(ObservationTerm.Context context) {
        long start=dev.mujocraft.physics.PhysicsTimings.start();
        try { return buildTerms(context); }
        finally { dev.mujocraft.physics.PhysicsTimings.finish(dev.mujocraft.physics.PhysicsTimings.OBSERVATION,start); }
    }
    private float[] buildTerms(ObservationTerm.Context context) {
        float[] frame=new float[frameWidth];int offset=0;
        for(var term:terms) {
            double[] source=term.reader.read(context);float[] value=new float[term.scale.length];
            for(int i=0;i<value.length;i++) {
                double v=rounded(source[term.selected==null?i:term.selected[i]]*rounded(term.scale[i]));
                value[i]=(float)Math.clamp(v,term.clip[0],term.clip[1]);
            }
            for(float v:term.history.append(value))frame[offset++]=(float)Math.clamp(v,clip[0],clip[1]);
        }
        return history.append(frame);
    }
    public static double[] inverse(double[] q,double[] vector,boolean f32) {
        double[] xyz=Arrays.copyOfRange(q,1,4),t=cross(xyz,vector,f32);
        for(int i=0;i<3;i++)t[i]=round(t[i]*2,f32);
        double[] cross=cross(xyz,t,f32),value=new double[3];
        for(int i=0;i<3;i++)value[i]=round(round(vector[i]-round(q[0]*t[i],f32),f32)+cross[i],f32);
        return value;
    }
    private static double[] cross(double[] a,double[] b,boolean f) {
        return new double[]{round(round(a[1]*b[2],f)-round(a[2]*b[1],f),f),
            round(round(a[2]*b[0],f)-round(a[0]*b[2],f),f),round(round(a[0]*b[1],f)-round(a[1]*b[0],f),f)};
    }
    private static double round(double v,boolean f){return f?(float)v:v;}
    public NbtCompound save() {
        var nbt=new NbtCompound();nbt.put("frames",history.save());
        for(int i=0;i<terms.size();i++)nbt.put("term"+i,terms.get(i).history.save());return nbt;
    }
    public void restore(NbtCompound nbt) {
        history.restore(nbt.getList("frames",NbtElement.FLOAT_TYPE));
        for(int i=0;i<terms.size();i++)terms.get(i).history.restore(nbt.getList("term"+i,NbtElement.FLOAT_TYPE));
    }
    private static final class History {
        final int length,width;final boolean repeat;
        float[] values;
        History(JsonObject config,int frameWidth) {
            length=PolicySpec.historyLength(config);width=length*frameWidth;
            repeat=config.has("history")&&config.getAsJsonObject("history").has("init")
                &&config.getAsJsonObject("history").get("init").getAsString().equals("repeat");
        }
        float[] append(float[] frame) {
            if(values==null) {
                values=new float[length*frame.length];
                if(repeat)for(int i=0;i<length;i++)System.arraycopy(frame,0,values,i*frame.length,frame.length);
            } else {
                PolicySpec.check(values.length==length*frame.length,"saved history width");
                System.arraycopy(values,frame.length,values,0,values.length-frame.length);
            }
            System.arraycopy(frame,0,values,values.length-frame.length,frame.length);return values.clone();
        }
        NbtList save(){var list=new NbtList();if(values!=null)for(float v:values)list.add(NbtFloat.of(v));return list;}
        void restore(NbtList list) {
            PolicySpec.check(list.isEmpty()||list.size()==width,"saved history width");
            values=list.isEmpty()?null:new float[list.size()];
            for(int i=0;i<list.size();i++) {
                values[i]=list.getFloat(i);PolicySpec.check(Float.isFinite(values[i]),"saved finite history");
            }
        }
    }
}
