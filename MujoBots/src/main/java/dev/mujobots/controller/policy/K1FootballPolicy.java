package dev.mujobots.controller.policy;

import com.google.gson.*;
import dev.mujobots.pack.PackValidator;
import dev.mujobots.robot.DensePolicy;
import java.io.*;
import java.nio.*;
import java.util.*;
import java.util.function.Function;
import static dev.mujobots.controller.policy.PolicySpec.*;

/** Pinned serial K1 football contract, verified against original firmware helpers. */
public final class K1FootballPolicy {
    public static final int[] ORDER={2,6,10,16,3,7,11,17,4,8,12,18,5,9,13,19,14,20,15,21};
    private static final double[] HOME={0,0,.2,-1.25,0,-.5,.2,1.25,0,.5,-.15,0,0,.3,-.15,0,-.15,0,0,.3,-.15,0};
    public record Actor(String action,int index,String source,String sourceHash,
                        double forwardOffset,double leftOffset,double headingOffset,DensePolicy network) {}
    private final double[] kp,kd,effort;
    private final List<Actor> actors;
    public final String contract;

    public K1FootballPolicy(JsonObject profile,String[] joints,Function<String,byte[]> read) {
        check(text(profile,"format").equals("mujobots-booster-k1-football")&&integer(profile,"version")==1,"K1 football format");
        check(Arrays.equals(strings(profile,"joints"),joints)&&joints.length==22,"K1 football serial joint order");
        check(number(profile,"control_dt")==.02&&number(profile,"physics_dt")==.002
            &&integer(profile,"history")==10&&integer(profile,"frame_width")==71,"K1 football schedule/history");
        check(number(profile,"action_scale")==.25&&number(profile,"target_filter")==.8
            &&number(profile,"velocity_scale")==.1&&number(profile,"ball_distance_clip")==2
            &&number(profile,"clip_observation")==100&&number(profile,"clip_action")==10,"K1 football constants");
        check(Arrays.equals(numbers(profile.get("default"),22),HOME),"K1 football default pose");
        var order=profile.getAsJsonArray("action_indices");check(order.size()==20,"K1 football action mapping");
        for(int i=0;i<20;i++)check(order.get(i).getAsInt()==ORDER[i],"K1 football action order");
        kp=numbers(profile.get("kp"),22);kd=numbers(profile.get("kd"),22);effort=numbers(profile.get("effort"),22);
        for(int i=0;i<22;i++)check(kp[i]>0&&kp[i]<=100&&kd[i]>0&&kd[i]<=2&&effort[i]>0&&effort[i]<=50,"K1 football gains");
        var loaded=new ArrayList<Actor>();var seen=new HashSet<String>();
        for(var item:profile.getAsJsonArray("models")) {
            var model=item.getAsJsonObject();String action=text(model,"action");int index=integer(model,"index");
            check((action.equals("shoot")&&index>=0&&index<5)||(action.equals("pass")&&index>=0&&index<3),"K1 football model identity");
            check(seen.add(action+index),"K1 football duplicate model");
            byte[] bytes=read.apply(PackValidator.path(text(model,"network")));
            check(BoosterRecoveryPolicy.sha256(bytes).equals(text(model,"sha256")),"K1 football model hash");
            validateNetwork(bytes);
            double[] offset=numbers(model.get("ball_offset"),2);
            loaded.add(new Actor(action,index,text(model,"source"),text(model,"source_sha256"),
                offset[0],offset[1],number(model,"heading_offset"),DensePolicy.load(new ByteArrayInputStream(bytes))));
        }
        check(loaded.size()==8,"K1 football eight pinned actors");
        actors=List.copyOf(loaded);
        contract=BoosterRecoveryPolicy.sha256(profile.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    private static double number(JsonObject o,String key){return numbers(o.get(key),1)[0];}
    private static void validateNetwork(byte[] bytes) {
        var b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        check(b.getInt()==0x31564D52&&b.getInt()==2&&b.getInt()==710&&b.getInt()==20&&b.getInt()==4&&b.getFloat()==0,"K1 football network header");
        for(int i=0;i<1420;i++)check(b.getFloat()==(i<710?0:1),"K1 football identity normalizer");
        int[] widths={710,512,256,128,20};
        for(int l=0;l<4;l++) {
            check(b.getInt()==widths[l]&&b.getInt()==widths[l+1],"K1 football layer shape");
            for(int i=0;i<widths[l+1]*(widths[l]+1);i++)check(Float.isFinite(b.getFloat()),"K1 football finite weight");
        }
        check(!b.hasRemaining(),"K1 football trailing data");
    }
    public Actor actor(String action,int index) {
        return actors.stream().filter(a->a.action.equals(action)&&a.index==index).findFirst().orElseThrow();
    }
    public static double[] home(){return HOME.clone();}
    public static double[] frame(double[] q,double[] dq,double[] quaternion,double[] gyro,double[] action,
            double ballForward,double ballLeft,boolean visible,double heading,double power) {
        check(q.length==22&&dq.length==22&&gyro.length==3&&action.length==20,"K1 football observation widths");
        finite(q);finite(dq);finite(gyro);finite(action);
        check(Double.isFinite(ballForward)&&Double.isFinite(ballLeft)&&Double.isFinite(heading)&&Double.isFinite(power),"K1 football command");
        double[] out=new double[71],g=BoosterRecoveryPolicy.gravity(quaternion);
        System.arraycopy(gyro,0,out,0,3);System.arraycopy(g,0,out,3,3);
        for(int i=0;i<20;i++){out[6+i]=q[ORDER[i]]-HOME[ORDER[i]];out[26+i]=dq[ORDER[i]]*.1;out[46+i]=action[i];}
        double scale=Math.min(1,2/Math.max(Math.hypot(ballForward,ballLeft),1e-12));
        out[66]=Math.cos(heading)*power;out[67]=Math.sin(heading)*power;
        out[68]=ballForward*scale;out[69]=ballLeft*scale;out[70]=visible?1:-1;
        for(int i=0;i<out.length;i++)out[i]=Math.clamp(out[i],-100,100);
        return out;
    }
    public double[] desired(double[] action) {
        check(action.length==20,"K1 football action width");finite(action);double[] result=HOME.clone();
        for(int i=0;i<20;i++)result[ORDER[i]]+=Math.clamp(action[i],-10,10)*.25;
        return result;
    }
    public double[] torque(double[] targets,double[] q,double[] dq) {
        check(targets.length==22&&q.length==22&&dq.length==22,"K1 football torque width");finite(targets);finite(q);finite(dq);
        double[] out=new double[22];
        for(int i=0;i<22;i++)out[i]=Math.clamp(kp[i]*(targets[i]-q[i])-kd[i]*dq[i],-effort[i],effort[i]);
        return out;
    }
    static void finite(double[] values){for(double value:values)check(Double.isFinite(value),"K1 football finite state");}
}
