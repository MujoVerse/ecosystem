package dev.mujobots.controller.policy;

import com.google.gson.*;
import dev.mujobots.pack.PackValidator;
import java.nio.*;
import java.util.*;
import java.util.function.Function;
import static dev.mujobots.controller.policy.PolicySpec.*;

/** Source-aligned TCNRMA inference with an explicit serial-plant torque adapter. */
public final class T1FootballPolicy {
    private static final int[][] SHAPES={{228,64},{192,128},{384,128},{640,256},{256,64},{208,256},{256,128},{128,128},{128,21}};
    private static final int[][] FANCY_SHAPES={{228,64},{192,128},{384,256},{1280,256},{256,128},{268,512},{512,256},{256,128},{128,21}};
    public static final int[] MIRROR={4,5,6,7,0,1,2,3,8,15,16,17,18,19,20,9,10,11,12,13,14};
    public static final int[] SIGN={1,-1,1,-1,1,-1,1,-1,-1,1,-1,-1,1,1,-1,1,-1,-1,1,1,-1};
    private static final int[] ANKLES={15,16,21,22};
    private final Map<String,Actor> actors;
    private final Map<String,T1GoaliePolicy> goalies;
    private final boolean passing;
    public final String contract;
    private record Layer(int inputs,int outputs,float[] weights,float[] bias) {
        double[] apply(double[] input,boolean activate) {
            check(input.length==inputs,"T1 temporal layer input");
            double[] out=new double[outputs];
            for(int r=0;r<outputs;r++) {
                double x=bias[r];int offset=r*inputs;
                for(int c=0;c<inputs;c++)x+=weights[offset+c]*input[c];
                out[r]=activate&&x<0?Math.expm1(x):x;
            }
            K1FootballPolicy.finite(out);return out;
        }
    }
    public static final class Actor {
        private final Layer[] layers;
        private final double[][][] references;
        private final boolean fancy;
        private Actor(byte[] bytes,boolean fancy,boolean fancyForward) {
            this.fancy=fancy;
            var b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            check(b.remaining()>=24&&b.getInt()==0x314E4354&&b.getInt()==(fancy?2:fancyForward?3:1)&&b.getInt()==76&&b.getInt()==21&&b.getInt()==9,"T1 temporal header");
            int referenceCount=b.getInt();
            check(referenceCount==(fancy||fancyForward?1:4),"T1 reference count");
            int[][] shapes=fancy?FANCY_SHAPES:SHAPES;
            layers=new Layer[9];
            for(int i=0;i<9;i++) {
                check(b.remaining()>=8,"T1 truncated layer");
                int in=b.getInt(),out=b.getInt();
                check(in==shapes[i][0]&&out==shapes[i][1]
                    &&(long)out*(in+1)*4<=b.remaining(),"T1 temporal dimensions");
                float[] w=new float[in*out],bias=new float[out];
                for(int j=0;j<w.length;j++){w[j]=b.getFloat();check(Float.isFinite(w[j]),"T1 temporal finite weights");}
                for(int j=0;j<out;j++){bias[j]=b.getFloat();check(Float.isFinite(bias[j]),"T1 temporal finite bias");}
                layers[i]=new Layer(in,out,w,bias);
            }
            references=new double[referenceCount][][];
            for(int i=0;i<referenceCount;i++) {
                check(b.remaining()>=8,"T1 truncated reference");
                int rows=b.getInt(),cols=b.getInt();check(rows>=180&&rows<=400&&cols==64
                    &&(!fancy||rows==331)&&(!fancyForward||rows==291)&&(long)rows*cols*4<=b.remaining(),"T1 reference dimensions");
                references[i]=new double[rows][64];
                for(var row:references[i])for(int j=0;j<64;j++){row[j]=b.getFloat();check(Double.isFinite(row[j]),"T1 finite embedding");}
            }
            check(!b.hasRemaining(),"T1 temporal trailing bytes");
        }
        public int referenceLength(int index){return references[index].length;}
        public double[] reference(int index,int frame){return references[index][frame].clone();}
        public record Output(double[] latent,double[] action) {}
        public Output infer(double[] observation,double[] extra,History history) {
            check(observation.length==76&&extra.length==(fancy?64:68)&&history.fancy==fancy,"T1 actor inputs");
            K1FootballPolicy.finite(observation);K1FootballPolicy.finite(extra);
            double[] x=observation;
            for(int i=0;i<3;i++)x=layers[i].apply(history.push(i,x,1<<i,3),true);
            x=layers[3].apply(history.push(3,x,8,5),true);
            double[] latent=layers[4].apply(x,false);
            x=new double[fancy?268:208];System.arraycopy(observation,0,x,0,76);System.arraycopy(extra,0,x,76,extra.length);
            for(int i=0;i<latent.length;i++)x[76+extra.length+i]=latent[i]<0?Math.expm1(latent[i]):latent[i];
            for(int i=5;i<9;i++)x=layers[i].apply(x,i<8);
            return new Output(latent,x);
        }
    }
    /** Four finite histories, seeded exactly like original SetInitObs. */
    public static final class History {
        private static final int[] LENGTH={3,5,9,33};
        private final int[] widths;
        private final boolean fancy;
        private double[][] values=new double[4][];
        public History(){this(false);}
        public History(boolean fancy){this.fancy=fancy;widths=new int[]{76,64,128,fancy?256:128};}
        public double[] push(int layer,double[] input,int dilation,int count) {
            int width=widths[layer],length=LENGTH[layer];
            check(input.length==width,"T1 history input");
            if(values[layer]==null) {
                values[layer]=new double[width*length];
                for(int i=0;i<length;i++)System.arraycopy(input,0,values[layer],i*width,width);
            } else {
                System.arraycopy(values[layer],width,values[layer],0,width*(length-1));
                System.arraycopy(input,0,values[layer],width*(length-1),width);
            }
            double[] out=new double[count*width];
            for(int i=0;i<count;i++)System.arraycopy(values[layer],i*dilation*width,out,i*width,width);
            return out;
        }
        public double[][] snapshot(){return Arrays.stream(values).map(v->v==null?new double[0]:v.clone()).toArray(double[][]::new);}
        public void restore(double[][] saved) {
            check(saved.length==4,"T1 saved history layers");double[][] next=new double[4][];
            boolean empty=saved[0].length==0;
            for(int i=0;i<4;i++){check(saved[i].length==(empty?0:widths[i]*LENGTH[i]),"T1 saved history width");K1FootballPolicy.finite(saved[i]);next[i]=empty?null:saved[i].clone();}
            values=next;
        }
    }
    public T1FootballPolicy(JsonObject profile,String[] joints,Function<String,byte[]> read) {
        int version=integer(profile,"version");
        check(text(profile,"format").equals("mujobots-booster-t1-football")&&(version>=1&&version<=5),"T1 football format");
        passing=version>=4;
        check(passing?text(profile,"pass_adapter").equals("mujoverse-short-pass-blend-0.6-v1"):!profile.has("pass_adapter"),"T1 short-pass adapter");
        check(version>=5?text(profile,"fancy_forward_adapter").equals("mujoverse-reference-90-v1"):!profile.has("fancy_forward_adapter"),"T1 fancy-forward adapter");
        check(joints.length==23&&Arrays.equals(strings(profile,"joints"),joints),"T1 football joint order");
        for(var entry:Map.of("control_dt",.02,"physics_dt",.002,"frame_width",76.,"action_width",21.,"target_filter",.8,"velocity_scale",.1,"ankle_kp",50.,"ankle_kd",1.).entrySet())
            check(numbers(profile.get(entry.getKey()),1)[0]==entry.getValue(),"T1 football "+entry.getKey());
        check(text(profile,"serial_adapter").equals("native_pd_without_firmware_start_stop_hip_lock"),"T1 explicit serial adapter");
        check(Arrays.equals(numbers(profile.get("temporal_dilations"),3),new double[]{1,2,4})
            &&Arrays.equals(numbers(profile.get("stride"),3),new double[]{5,33,8}),"T1 temporal schedule");
        double[] kp=new double[23],kd=new double[23];Arrays.fill(kp,0,10,50);Arrays.fill(kp,10,23,100);
        Arrays.fill(kd,0,10,1);Arrays.fill(kd,10,23,2);
        check(Arrays.equals(numbers(profile.get("kp"),23),kp)&&Arrays.equals(numbers(profile.get("kd"),23),kd),"T1 pinned serial gains");
        check(Arrays.equals(numbers(profile.get("effort"),23),EFFORT),"T1 pinned torque bounds");
        check(Arrays.equals(numbers(profile.get("ankles"),4),new double[]{15,16,21,22}),"T1 ankle mapping");
        for(String key:List.of("g_offset_x","g_offset_y","ball_offset_x","ball_offset_y")) {
            double[] expected=new double[8];
            if(key.equals("g_offset_y")){expected[6]=.005;expected[7]=-.01;}
            if(key.equals("ball_offset_y"))expected[6]=.05;
            check(Arrays.equals(numbers(profile.get(key),8),expected),"T1 pinned "+key);
        }
        var loaded=new HashMap<String,Actor>();
        var loadedGoalies=new HashMap<String,T1GoaliePolicy>();
        for(var item:profile.getAsJsonArray("models")) {
            var m=item.getAsJsonObject();String kind=text(m,"kind");
            boolean goalie=kind.equals("goalie_left")||kind.equals("goalie_right");
            check(kind.equals("forward")||kind.equals("side")||(version>=2&&kind.equals("fancy"))
                ||version>=3&&goalie||version>=5&&kind.equals("fancy_forward"),"T1 model kind");
            String source=goalie?"lib/rma_run_goalie_"+(kind.equals("goalie_left")?"lateral":"lateral2"):"lib/T1_vmp_"+kind+"_kick";
            check(text(m,"source").equals(source),"T1 model source");
            byte[] bytes=read.apply(PackValidator.path(text(m,"network")));
            check(BoosterRecoveryPolicy.sha256(bytes).equals(text(m,"sha256")),"T1 model hash");
            if(goalie)check(loadedGoalies.put(kind,new T1GoaliePolicy(bytes))==null,"T1 duplicate goalie");
            else check(loaded.put(kind,new Actor(bytes,kind.equals("fancy"),kind.equals("fancy_forward")))==null,"T1 duplicate model");
        }
        check(loaded.size()==(version>=5?4:version>=2?3:2)&&loadedGoalies.size()==(version>=3?2:0),"T1 football actors");
        actors=Map.copyOf(loaded);goalies=Map.copyOf(loadedGoalies);
        contract=BoosterRecoveryPolicy.sha256(profile.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    public Actor actor(boolean forward){return actors.get(forward?"forward":"side");}
    public boolean hasFancy(){return actors.containsKey("fancy");}
    public Actor fancy(){check(hasFancy(),"T1 fancy actor absent");return actors.get("fancy");}
    public boolean hasGoalie(){return goalies.size()==2;}
    public boolean hasPass(){return passing;}
    public boolean hasFancyForward(){return actors.containsKey("fancy_forward");}
    public Actor fancyForward(){check(hasFancyForward(),"T1 fancy-forward absent");return actors.get("fancy_forward");}
    public T1GoaliePolicy goalie(boolean left){check(hasGoalie(),"T1 goalie actor absent");return goalies.get(left?"goalie_left":"goalie_right");}
    public static double fancyAnkleOffset(int frame){
        return frame<180||frame>=220?0:Math.min(1,Math.min((frame-180)*.2,(220-frame)*.2))*.5;
    }
    private static final double[] EFFORT={7,7,10,10,10,10,10,10,10,10,30,45,40,30,60,12,12,45,40,30,60,12,12};
    public static double[] mirrorAction(double[] input) {
        check(input.length==21,"T1 mirrored action");double[] out=new double[21];
        for(int i=0;i<21;i++)out[i]=input[MIRROR[i]]*SIGN[i];return out;
    }
    public static double[] frame(double[] q,double[] dq,double[] quat,double[] gyro,double[] action,double yaw,double gx,double gy,boolean mirrored) {
        check(q.length==23&&dq.length==23&&gyro.length==3&&action.length==21,"T1 observation width");
        K1FootballPolicy.finite(q);K1FootballPolicy.finite(dq);K1FootballPolicy.finite(gyro);K1FootballPolicy.finite(action);
        check(Double.isFinite(yaw)&&Double.isFinite(gx)&&Double.isFinite(gy),"T1 observation offsets");
        BoosterRecoveryPolicy.gravity(quat);
        double norm=Math.sqrt(1+gx*gx+gy*gy);
        double[] off={1/norm,-gy/norm,gx/norm,0};
        double[] r=multiply(multiply(new double[]{Math.cos(yaw/2),0,0,-Math.sin(yaw/2)},quat),off);
        double w=r[0],x=r[1],y=r[2],z=r[3];
        double[] out=new double[76];
        double[] rot={1-2*(y*y+z*z),2*(x*y-w*z),2*(x*y+w*z),1-2*(x*x+z*z),2*(x*z-w*y),2*(y*z+w*x)};
        System.arraycopy(rot,0,out,0,6);System.arraycopy(gyro,0,out,6,3);
        System.arraycopy(q,0,out,9,23);for(int i=0;i<23;i++)out[32+i]=dq[i]*.1;
        System.arraycopy(action,0,out,55,21);
        if(mirrored) {
            for(int i:new int[]{1,2,5,6,8,9,32})out[i]=-out[i];
            for(int base:new int[]{9,32})for(int i=0;i<21;i++)out[base+2+i]=qOrVelocity(q,dq,base,MIRROR[i]+2)*SIGN[i];
            double[] a=mirrorAction(action);System.arraycopy(a,0,out,55,21);
        }
        return out;
    }
    private static double qOrVelocity(double[] q,double[] dq,int base,int index){return base==9?q[index]:dq[index]*.1;}
    private static double[] multiply(double[] a,double[] b) {
        double w=a[0],x=a[1],y=a[2],z=a[3],v=b[0],i=b[1],j=b[2],k=b[3];
        return new double[]{w*v-x*i-y*j-z*k,w*i+x*v+y*k-z*j,w*j-x*k+y*v+z*i,w*k+x*j-y*i+z*v};
    }
    public static double[] torque(double[] targets,double[] q,double[] dq) {
        check(targets.length==23&&q.length==23&&dq.length==23,"T1 torque width");
        K1FootballPolicy.finite(targets);K1FootballPolicy.finite(q);K1FootballPolicy.finite(dq);
        double[] out=new double[23];
        for(int i=0;i<23;i++){double kp=i<10?50:100,kd=i<10?1:2;out[i]=Math.clamp(kp*(targets[i]-q[i])-kd*dq[i],-EFFORT[i],EFFORT[i]);}
        for(int i:ANKLES)out[i]=Math.clamp(50*(targets[i]-q[i]),-12,12)-dq[i];
        return out;
    }
}
