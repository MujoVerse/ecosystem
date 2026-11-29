package dev.mujobots.controller.policy;

import dev.mujobots.api.*;
import net.minecraft.nbt.*;
import static dev.mujobots.controller.policy.PolicySpec.check;

/** A finite lateral save: crouch, hold, recover, then release to locomotion. */
public final class T1GoalieSkill implements BallSkill {
    private final T1FootballPolicy policy;
    private T1GoaliePolicy.History history=new T1GoaliePolicy.History();
    private double[] targets=new double[23],desired=new double[23],action=new double[13];
    private double phase,stride,ballLeft;
    private boolean active,visible,initialized,left,finished;
    private int countdown,index;
    private long steps;
    public T1GoalieSkill(T1FootballPolicy policy){this.policy=policy;}
    @Override public boolean select(FootballAction action){return action==FootballAction.GOALKEEP&&policy.hasGoalie();}
    @Override public boolean accepts(FootballRequest request){return select(request.action())&&request.preferredFoot()==0;}
    @Override public void begin(Handoff handoff) {
        double[] start=handoff.targets();
        check(start.length==23&&handoff.countdown()>=0&&handoff.countdown()<10,"T1 goalie handoff");
        K1FootballPolicy.finite(start);targets=start;desired=start.clone();action=new double[13];
        countdown=handoff.countdown();history=new T1GoaliePolicy.History();phase=stride=0;index=0;
        visible=initialized=finished=false;active=true;ballLeft=0;
    }
    @Override public void command(double forward,double left,boolean seen,double heading,double speed,int foot) {
        check(Double.isFinite(forward)&&Double.isFinite(left)&&Double.isFinite(heading)&&Double.isFinite(speed),"T1 goalie command");
        visible=seen&&forward>=.4&&forward<=3&&Math.abs(left)<=.6;ballLeft=left;
    }
    @Override public double[] substep(double[] q,double[] dq,double[] quat,double[] gyro) {
        check(active,"T1 goalie inactive");
        if(countdown==0){
            if(!initialized&&visible){left=ballLeft>=0;initialized=true;}
            if(initialized&&!finished){
                if(index>=80)finished=true;
                else{
                    boolean returning=index>=55;
                    double delta=returning?-.04:.04;
                    phase=Math.clamp(phase+delta,0,1);stride=Math.clamp(stride+delta,0,1.2);
                    double[] obs=T1GoaliePolicy.frame(q,dq,quat,gyro,action,phase,stride,left,returning);
                    action=policy.goalie(left).infer(obs,history).action();
                    desired=T1GoaliePolicy.target(action,phase,stride,left,.2);
                    index++;steps++;
                }
            }
            countdown=10;
        }
        for(int i=0;i<23;i++)targets[i]=.6*targets[i]+.4*desired[i];
        countdown--;return T1GoaliePolicy.torque(targets,q,dq);
    }
    @Override public boolean finished(){return finished;}
    @Override public double[] targets(){return targets.clone();}
    @Override public double[] lastAction(){double[] out=new double[23];System.arraycopy(action,0,out,10,13);return out;}
    @Override public int countdown(){return countdown;}
    @Override public long policySteps(){return steps;}
    @Override public String modeLabel(){return active?"official_t1_goalie_"+(!initialized?"waiting":left?"left":"right"):"walk";}
    @Override public void stop(){active=false;}
    private static NbtList list(double[] values){var out=new NbtList();for(double v:values)out.add(NbtDouble.of(v));return out;}
    private static double[] read(NbtCompound tag,String key,int length) {
        var values=tag.getList(key,NbtElement.DOUBLE_TYPE);check(values.size()==length,"T1 goalie saved "+key);
        double[] out=new double[length];for(int i=0;i<length;i++)out[i]=values.getDouble(i);K1FootballPolicy.finite(out);return out;
    }
    @Override public NbtCompound save() {
        var out=new NbtCompound();out.putString("contract",policy.contract);
        out.put("targets",list(targets));out.put("desired",list(desired));out.put("action",list(action));out.put("history",list(history.snapshot()));
        out.putDouble("phase",phase);out.putDouble("stride",stride);out.putDouble("ballLeft",ballLeft);
        out.putInt("countdown",countdown);out.putInt("index",index);out.putLong("steps",steps);
        out.putBoolean("active",active);out.putBoolean("visible",visible);out.putBoolean("initialized",initialized);
        out.putBoolean("left",left);out.putBoolean("finished",finished);return out;
    }
    @Override public void restore(NbtCompound tag) {
        check(tag.getString("contract").equals(policy.contract)&&policy.hasGoalie(),"T1 goalie saved contract");
        double[] t=read(tag,"targets",23),d=read(tag,"desired",23),a=read(tag,"action",13);
        var h=new T1GoaliePolicy.History();
        h.restore(read(tag,"history",tag.getList("history",NbtElement.DOUBLE_TYPE).size()));
        double p=tag.getDouble("phase"),s=tag.getDouble("stride"),b=tag.getDouble("ballLeft");
        int c=tag.getInt("countdown"),i=tag.getInt("index");long n=tag.getLong("steps");
        boolean init=tag.getBoolean("initialized"),done=tag.getBoolean("finished");
        check(Double.isFinite(p)&&Double.isFinite(s)&&Double.isFinite(b)&&p>=0&&p<=1&&s>=0&&s<=1.2
            &&c>=0&&c<10&&i>=0&&i<=80&&n>=i,"T1 goalie saved timing");
        check((h.snapshot().length>0)==(i>0)&&(!done||i==80)&&(!init?i==0:true),"T1 goalie saved state");
        targets=t;desired=d;action=a;history=h;phase=p;stride=s;ballLeft=b;
        countdown=c;index=i;steps=n;active=tag.getBoolean("active");visible=tag.getBoolean("visible");
        initialized=init;left=tag.getBoolean("left");finished=done;
    }
}
