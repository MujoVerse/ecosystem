package dev.mujobots.controller.policy;

import com.google.gson.*;
import dev.mujobots.pack.PackValidator;
import dev.mujobots.robot.DensePolicy;
import net.minecraft.nbt.*;
import java.io.*;
import java.nio.*;
import java.security.*;
import java.util.*;
import java.util.function.Function;
import static dev.mujobots.controller.policy.PolicySpec.*;

/** Original serial-joint K1/T1 observations and PVT, with synchronous 50/500 Hz scheduling. */
public final class BoosterRecoveryPolicy {
    public final JsonObject profile;
    public final int n;
    public final double[] kd,effort;
    private final double[] reference,minimum,maximum;
    private final double[][] kp;
    private final double[][][] joint=new double[2][][],grav=new double[2][][],height=new double[2][][];
    private final int[] zero;
    private final double alpha,prepare,velocityScale,prepareLimit;
    private final DensePolicy network;
    private double[] smoothed,action;
    private int direction,countdown;
    private long inferences;
    private boolean controlStep;
    public record Command(double[] smoothed,double[] targets,double[] kp,double[] kd,double[] feedforward,double[] torque) {}

    public BoosterRecoveryPolicy(JsonObject profile,String[] joints,byte[] bytes) {
        this.profile=profile.deepCopy();
        check(text(profile,"format").equals("mujobots-booster-recovery")&&integer(profile,"version")==1,"recovery format/version");
        n=integer(profile,"dofs");
        check(n==22&&text(profile,"robot").equals("K1")||n==23&&text(profile,"robot").equals("T1"),"recovery robot/dofs");
        check(joints.length==n&&Arrays.equals(strings(profile,"joints"),joints),"recovery serial joint order");
        check(integer(profile,"observation_width")==12+4*n,"recovery observation width");
        check(number(profile,"control_dt")==.02&&number(profile,"physics_dt")==.002,"recovery 50/500 Hz");
        reference=numbers(profile.get("reference"),n);minimum=numbers(profile.get("q_min"),n);maximum=numbers(profile.get("q_max"),n);
        kd=numbers(profile.get("kd"),n);effort=numbers(profile.get("effort"),n);
        kp=matrix(profile.get("kp"),2,n);
        for(int i=0;i<n;i++)check(minimum[i]<=maximum[i]&&kd[i]>=0&&effort[i]>0&&kp[0][i]>=0&&kp[1][i]>=0,"recovery limits/gains");
        alpha=number(profile,"smoothing");prepare=number(profile,"prepare_seconds");
        velocityScale=number(profile,"velocity_scale");prepareLimit=.02*number(profile,"prepare_velocity_limit");
        check(alpha>=0&&alpha<1&&prepare==(n==22?1:.9)&&velocityScale==.1&&prepareLimit>0,"recovery command constants");
        var indices=profile.getAsJsonArray("zero_action_indices");check(indices!=null,"recovery zero actions");
        zero=new int[indices.size()];var seen=new HashSet<Integer>();
        for(int i=0;i<zero.length;i++) {
            check(indices.get(i).isJsonPrimitive()&&indices.get(i).getAsJsonPrimitive().isNumber()
                &&indices.get(i).getAsString().matches("[0-9]+"),"recovery integer zero index");
            zero[i]=indices.get(i).getAsInt();check(zero[i]>=0&&zero[i]<n&&seen.add(zero[i]),"recovery zero index");
        }
        for(int d=0;d<2;d++) {
            var variant=profile.getAsJsonObject("variants").getAsJsonObject(d==0?"facedown":"faceup");
            check(integer(variant,"direction")==d,"recovery direction");
            int frames=variant.getAsJsonArray("joint").size();check(frames>1&&frames<=1000,"recovery trajectory length");
            joint[d]=matrix(variant.get("joint"),frames,n);grav[d]=matrix(variant.get("grav"),frames,3);height[d]=matrix(variant.get("height"),frames,1);
            for(int f=0;f<frames;f++)check(height[d][f][0]>0&&Math.abs(Arrays.stream(grav[d][f]).map(v->v*v).sum()-1)<.01,"recovery reference gravity/height");
        }
        check(sha256(bytes).equals(text(profile,"exported_network_sha256")),"recovery network hash");
        validateNetwork(bytes,12+4*n,n);
        network=DensePolicy.load(new ByteArrayInputStream(bytes));
        smoothed=new double[n];action=new double[n];
    }
    public static BoosterRecoveryPolicy load(PolicySpec spec,Function<String,byte[]> read) {
        var declaration=spec.data.getAsJsonObject("recovery");
        check(declaration!=null,"recovery declaration");
        byte[] bytes=read.apply(PackValidator.path(text(declaration,"profile")));
        check(sha256(bytes).equals(text(declaration,"sha256")),"recovery profile hash");
        var profile=JsonParser.parseString(new String(bytes,java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
        check(spec.id.equals("booster_"+text(profile,"robot").toLowerCase(Locale.ROOT)),"recovery identity");
        String path=PackValidator.path(text(declaration,"profile"));
        String parent=path.contains("/")?path.substring(0,path.lastIndexOf('/')+1):"";
        return new BoosterRecoveryPolicy(profile,spec.joints,read.apply(parent+PackValidator.path(text(profile,"network"))));
    }
    public static String sha256(byte[] bytes) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private static double number(JsonObject o,String key){return numbers(o.get(key),1)[0];}
    private static double[][] matrix(JsonElement value,int rows,int columns) {
        check(value!=null&&value.isJsonArray()&&value.getAsJsonArray().size()==rows,"recovery matrix rows");
        double[][] result=new double[rows][];
        for(int i=0;i<rows;i++)result[i]=numbers(value.getAsJsonArray().get(i),columns);
        return result;
    }
    private static void validateNetwork(byte[] bytes,int input,int output) {
        var b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        check(b.getInt()==0x31564D52&&b.getInt()==2&&b.getInt()==input&&b.getInt()==output&&b.getInt()==5&&b.getFloat()==0,"recovery network header");
        for(int i=0;i<2*input;i++)check(b.getFloat()==(i<input?0:1),"recovery identity normalizer");
        int previous=input;
        for(int l=0;l<5;l++) {
            int width=b.getInt(),rows=b.getInt();
            check(width==previous&&rows>0&&rows<=2048&&(long)rows*(width+1)*4<=b.remaining(),"recovery layer shape");
            for(int i=0;i<rows*(width+1);i++)check(Float.isFinite(b.getFloat()),"recovery finite weights");
            previous=rows;
        }
        check(previous==output&&!b.hasRemaining(),"recovery output/trailing bytes");
    }
    public static double[] gravity(double[] quaternion) {
        check(quaternion.length==4,"recovery quaternion width");finite(quaternion);
        double norm=Arrays.stream(quaternion).map(v->v*v).sum();check(norm>1e-12&&Double.isFinite(norm),"recovery orientation");
        double s=Math.sqrt(norm),w=quaternion[0]/s,x=quaternion[1]/s,y=quaternion[2]/s,z=quaternion[3]/s;
        return new double[]{-2*(x*z-w*y),-2*(y*z+w*x),-(1-2*(x*x+y*y))};
    }
    public double[] observation(int direction,double phase,double[] jointCommand,double[] gravityCommand,double heightCommand,
            double[] q,double[] dq,double[] quaternion,double[] gyro,double[] previousAction) {
        check(direction==0||direction==1,"recovery direction");check(q.length==n&&dq.length==n&&jointCommand.length==n&&previousAction.length==n&&gyro.length==3,"recovery input widths");
        finite(q);finite(dq);finite(gyro);finite(previousAction);
        double[] g=gravity(quaternion),out=new double[12+4*n];int o=0;
        out[o++]=direction;out[o++]=(float)phase;
        for(int i=0;i<3;i++)out[o++]=(float)gravityCommand[i]-(float)g[i];
        out[o++]=(float)heightCommand;
        for(int i=0;i<n;i++)out[o++]=n==22&&i<2?0:(float)jointCommand[i]-(float)q[i];
        for(double v:g)out[o++]=(float)v;for(double v:gyro)out[o++]=(float)v;
        for(int i=0;i<n;i++)out[o++]=n==22&&i<2?0:(float)(q[i]-reference[i]);
        for(int i=0;i<n;i++)out[o++]=n==22&&i<2?0:(float)(Math.clamp(dq[i],-5,5)*velocityScale);
        for(double v:previousAction)out[o++]=(float)v;
        finite(out);return out;
    }
    public Command command(int direction,double time,double[] jointCommand,double[] residual,double[] previous,double[] q,double[] dq) {
        check(q.length==n&&dq.length==n&&previous.length==n&&residual.length==n&&jointCommand.length==n,"recovery command widths");
        finite(q);finite(dq);finite(previous);finite(residual);finite(jointCommand);
        double[] smooth=new double[n],target=new double[n],p=kp[direction].clone(),ff=new double[n],torque=new double[n];
        for(int i=0;i<n;i++) {
            boolean ankle=i==n-8||i==n-7||i==n-2||i==n-1;
            float desired=(float)jointCommand[i]+(float)residual[i];
            if(n==22&&i<2)desired=0;
            if(time<prepare) {
                if(time<.3){p[i]=ankle?60:0;if(ankle)desired=0;}
                desired=(float)q[i]+Math.clamp(desired-(float)q[i],-(float)prepareLimit,(float)prepareLimit);
            }
            float value=(float)((float)previous[i]*(float)alpha+desired*(float)(1-alpha));
            smooth[i]=Math.clamp(value,(float)minimum[i]-.1f,(float)maximum[i]+.1f);
            double bound=p[i]>0?effort[i]/p[i]:Double.POSITIVE_INFINITY;
            target[i]=ankle?q[i]:Math.clamp(smooth[i],q[i]-bound,q[i]+bound);
            if(ankle)ff[i]=(smooth[i]-q[i])*p[i];
            torque[i]=p[i]*(target[i]-q[i])-kd[i]*dq[i]+ff[i];
        }
        finite(torque);return new Command(smooth,target,p,kd.clone(),ff,torque);
    }
    public void start(double[] q,double[] quaternion) {
        check(q.length==n,"recovery start width");finite(q);
        direction=gravity(quaternion)[0]<0?1:0;smoothed=q.clone();
        for(int i=0;i<n;i++)smoothed[i]=(float)smoothed[i];
        action=new double[n];countdown=0;inferences=0;
    }
    private int frame(double time){return Math.clamp((int)Math.floor((time-1)/.02),0,joint[direction].length-1);}
    public double[] substep(double[] q,double[] dq,double[] quaternion,double[] gyro) {
        double time=inferences*.02;int frame=frame(time);controlStep=countdown==0;
        if(controlStep) {
            double[] obs=observation(direction,Math.min(time/duration(),1),joint[direction][frame],grav[direction][frame],height[direction][frame][0],q,dq,quaternion,gyro,action);
            float[] raw=network.predict(obs);check(raw.length==n,"recovery action width");
            for(int i=0;i<n;i++){check(Float.isFinite(raw[i]),"recovery finite action");action[i]=Math.clamp(raw[i],-1,1);}
            for(int index:zero)action[index]=0;
            inferences++;countdown=10;time=inferences*.02;frame=frame(time);
        }
        var result=command(direction,time,joint[direction][frame],action,smoothed,q,dq);
        smoothed=result.smoothed;double[] torque=result.torque;
        for(int i=0;i<n;i++)torque[i]=Math.clamp(torque[i],-effort[i],effort[i]);
        countdown--;return torque;
    }
    public boolean finished(){return inferences*.02>=duration();}
    public boolean preparing(){return inferences*.02<prepare;}
    public double duration(){return 1+joint[direction].length*.02;}
    public String variant(){return direction==0?"facedown":"faceup";}
    public boolean controlStep(){return controlStep;}
    public long inferences(){return inferences;}
    public double[] lastAction(){return action.clone();}
    public float[] predict(double[] observation){return network.predict(observation);}
    private static void finite(double[] values){for(double v:values)check(Double.isFinite(v),"recovery finite state");}
    private static NbtList list(double[] values){var out=new NbtList();for(double v:values)out.add(NbtDouble.of(v));return out;}
    private double[] read(NbtCompound in,String key) {
        var list=in.getList(key,NbtElement.DOUBLE_TYPE);check(list.size()==n,"saved recovery "+key);
        double[] out=new double[n];for(int i=0;i<n;i++)out[i]=list.getDouble(i);finite(out);return out;
    }
    public NbtCompound save() {
        var out=new NbtCompound();out.putString("profile",sha256(profile.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        out.putInt("direction",direction);out.putInt("countdown",countdown);out.putLong("inferences",inferences);
        out.put("smoothed",list(smoothed));out.put("action",list(action));return out;
    }
    public void restore(NbtCompound in) {
        check(in.getString("profile").equals(save().getString("profile")),"saved recovery profile changed");
        int d=in.getInt("direction"),c=in.getInt("countdown");long steps=in.getLong("inferences");
        double[] s=read(in,"smoothed"),a=read(in,"action");
        check((d==0||d==1)&&c>=0&&c<10&&steps>=0&&steps<10000,"saved recovery schedule");
        for(double v:a)check(v>=-1&&v<=1,"saved recovery action");
        direction=d;countdown=c;inferences=steps;smoothed=s;action=a;
    }
}
