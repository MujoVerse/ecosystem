package dev.mujobots.controller.policy;

import java.nio.*;
import java.util.*;
import static dev.mujobots.controller.policy.PolicySpec.check;

/** The native 71 x 50 dense RMA contract, independent of kick TCNRMA state. */
public final class T1GoaliePolicy {
    private static final int[][] SHAPES={{3550,1024},{1024,128},{128,64},{135,256},{256,128},{128,128},{128,13}};
    private static final double[] HOME={0,0,.2,-1.35,0,-.5,.2,1.35,0,.5,0,-.55,0,0,.8,-.4,0,-.55,0,0,.8,-.4,0};
    private static final double[] LEG_LEFT={.37,1.2,0,-.6,.4,0,-.73,0,0,1.1,-.4,0};
    private static final double[] LEG_RIGHT={-.73,0,0,1.1,-.4,0,.37,-1.2,0,-.6,.4,0};
    private static final double[] EFFORT={7,7,10,10,10,10,10,10,10,10,30,45,25,30,65,24,6,45,25,30,65,24,6};
    private record Layer(int in,int out,float[] weight,float[] bias) {
        double[] apply(double[] x,boolean activate,boolean single) {
            check(x.length==in,"T1 goalie input");
            double[] result=new double[out];
            for(int r=0;r<out;r++){
                double value;
                if(single){
                    float sum=0;
                    for(int c=0;c<in;c++)sum+=weight[r*in+c]*(float)x[c];
                    value=sum+bias[r];
                }else{
                    value=bias[r];
                    for(int c=0;c<in;c++)value+=weight[r*in+c]*x[c];
                }
                result[r]=activate&&value<0?Math.expm1(value):value;
            }
            K1FootballPolicy.finite(result);return result;
        }
    }
    private final Layer[] layers=new Layer[7];
    public T1GoaliePolicy(byte[] bytes) {
        var b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        check(b.remaining()>=24&&b.getInt()==0x31414D52&&b.getInt()==1&&b.getInt()==71
            &&b.getInt()==50&&b.getInt()==13&&b.getInt()==7,"T1 goalie header");
        for(int i=0;i<layers.length;i++){
            check(b.remaining()>=8,"T1 goalie truncated layer");
            int in=b.getInt(),out=b.getInt();
            check(in==SHAPES[i][0]&&out==SHAPES[i][1]&&(long)out*(in+1)*4<=b.remaining(),"T1 goalie shape");
            float[] w=new float[in*out],bias=new float[out];
            for(int j=0;j<w.length;j++){w[j]=b.getFloat();check(Float.isFinite(w[j]),"T1 goalie weights");}
            for(int j=0;j<out;j++){bias[j]=b.getFloat();check(Float.isFinite(bias[j]),"T1 goalie bias");}
            layers[i]=new Layer(in,out,w,bias);
        }
        check(!b.hasRemaining(),"T1 goalie trailing bytes");
    }
    public record Output(double[] latent,double[] action){}
    public Output infer(double[] obs,History history) {
        check(obs.length==71,"T1 goalie observation");K1FootballPolicy.finite(obs);
        double[] x=history.push(obs);
        for(int i=0;i<3;i++)x=layers[i].apply(x,i<2,true);
        double[] latent=x;x=new double[135];
        System.arraycopy(obs,0,x,0,71);System.arraycopy(latent,0,x,71,64);
        for(int i=3;i<7;i++)x=layers[i].apply(x,i<6,false);
        for(int i=0;i<13;i++)x[i]=Math.clamp(x[i],-1,1);
        return new Output(latent,x);
    }
    public static final class History {
        private double[] values;
        public double[] push(double[] obs) {
            check(obs.length==71,"T1 goalie history");
            if(values==null){
                values=new double[3550];
                for(int i=0;i<50;i++)System.arraycopy(obs,0,values,i*71,71);
            }else System.arraycopy(values,0,values,71,3479);
            System.arraycopy(obs,0,values,0,71);return values;
        }
        public double[] snapshot(){return values==null?new double[0]:values.clone();}
        public void restore(double[] saved) {
            check(saved.length==0||saved.length==3550,"T1 goalie saved history");
            K1FootballPolicy.finite(saved);values=saved.length==0?null:saved.clone();
        }
    }
    public static double[] frame(double[] q,double[] dq,double[] quat,double[] gyro,double[] action,
                                 double phase,double stride,boolean left,boolean returning) {
        check(q.length==23&&dq.length==23&&gyro.length==3&&action.length==13,"T1 goalie sensors");
        K1FootballPolicy.finite(q);K1FootballPolicy.finite(dq);K1FootballPolicy.finite(gyro);K1FootballPolicy.finite(action);
        check(Double.isFinite(phase)&&Double.isFinite(stride)&&phase>=0&&phase<=1&&stride>=0&&stride<=1.2,"T1 goalie phase");
        double[] obs=new double[71],g=BoosterRecoveryPolicy.gravity(quat);
        g[0]+=left?(returning?.1:-.03):(returning?0:.03);
        System.arraycopy(g,0,obs,0,3);System.arraycopy(gyro,0,obs,3,3);
        obs[9]=Math.cos(Math.PI*phase);obs[10]=Math.cos(Math.PI*stride);obs[11]=2;
        for(int i=0;i<23;i++){obs[12+i]=(i<2?0:q[i])-HOME[i];obs[35+i]=i<2?0:dq[i]*.1;}
        System.arraycopy(action,0,obs,58,13);return obs;
    }
    public static double[] target(double[] action,double phase,double stride,boolean left,double delay) {
        check(action.length==13&&Double.isFinite(phase)&&Double.isFinite(stride)&&Double.isFinite(delay),"T1 goalie target");
        K1FootballPolicy.finite(action);double[] out=HOME.clone(),leg=left?LEG_LEFT:LEG_RIGHT;
        double amount=.5-.5*Math.cos(Math.PI*phase);
        out[3]+=(left?1:.15)*amount;out[7]-=(left?.15:1)*amount;
        double delayed=.5-.5*Math.cos(Math.PI*Math.clamp(stride-delay,0,1));
        for(int i=0;i<12;i++)out[11+i]+=leg[i]*(i<6?delayed:amount)+action[i+1];
        return out;
    }
    public static double[] torque(double[] targets,double[] q,double[] dq) {
        check(targets.length==23&&q.length==23&&dq.length==23,"T1 goalie torque");
        K1FootballPolicy.finite(targets);K1FootballPolicy.finite(q);K1FootballPolicy.finite(dq);
        double[] out=new double[23];
        for(int i=0;i<23;i++){
            double kp=i<2?20:i<10?50:150,kd=i<2?2:i<10?.6:2,effort=EFFORT[i];
            if(i==4||i==8){kp=20;kd=2;}
            if(i==15||i==16||i==21||i==22){kp=80;kd=5;effort=150;}
            out[i]=Math.clamp(kp*(targets[i]-q[i])-kd*dq[i],-effort,effort);
        }
        return out;
    }
}
