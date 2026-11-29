package dev.mujobots.controller.policy;

import dev.mujobots.api.*;
import net.minecraft.nbt.*;
import java.util.*;
import static dev.mujobots.controller.policy.PolicySpec.check;

/** Per-robot state for the physically accepted close-range official K1 actors. */
public final class K1FootballSkill implements BallSkill {
    private final K1FootballPolicy policy;
    private FootballAction mode=FootballAction.SHOOT;
    private double[] history=new double[710],action=new double[20],targets=K1FootballPolicy.home(),desired=targets.clone();
    private double ballForward,ballLeft,heading;
    private boolean visible,initialized,active;
    private int countdown;
    private long steps;

    public K1FootballSkill(K1FootballPolicy policy){this.policy=policy;}
    @Override public boolean select(FootballAction requested) {
        if(requested!=FootballAction.SHOOT&&requested!=FootballAction.PASS)return false;
        mode=requested;return true;
    }
    @Override public boolean accepts(FootballRequest request){return request.preferredFoot()==0;}
    @Override public void begin(Handoff handoff) {
        double[] start=handoff.targets();check(start.length==22&&handoff.countdown()>=0&&handoff.countdown()<10,"K1 football handoff");
        K1FootballPolicy.finite(start);targets=start;desired=start.clone();countdown=handoff.countdown();
        history=new double[710];action=new double[20];initialized=false;visible=false;active=true;
    }
    @Override public void command(double forward,double left,boolean seen,double relativeHeading,double speed,int foot) {
        check(Double.isFinite(forward)&&Double.isFinite(left)&&Double.isFinite(relativeHeading)&&Double.isFinite(speed)&&foot==0,"K1 football command");
        ballForward=forward;ballLeft=left;heading=relativeHeading;visible=seen;
    }
    @Override public double[] substep(double[] q,double[] dq,double[] orientation,double[] gyro) {
        check(active,"K1 football inactive");
        if(countdown==0) {
            var actor=policy.actor(mode==FootballAction.PASS?"pass":"shoot",0);
            var frame=K1FootballPolicy.frame(q,dq,orientation,gyro,action,
                ballForward+actor.forwardOffset(),ballLeft+actor.leftOffset(),visible,
                heading+actor.headingOffset(),mode==FootballAction.PASS?.5:1);
            if(!initialized){for(int i=0;i<10;i++)System.arraycopy(frame,0,history,i*71,71);initialized=true;}
            else{System.arraycopy(history,71,history,0,639);System.arraycopy(frame,0,history,639,71);}
            float[] raw=actor.network().predict(history);
            for(int i=0;i<20;i++){check(Float.isFinite(raw[i]),"K1 football finite action");action[i]=Math.clamp(raw[i],-10,10);}
            desired=policy.desired(action);countdown=10;steps++;
        }
        for(int i=0;i<22;i++)targets[i]=.8*targets[i]+.2*desired[i];
        countdown--;return policy.torque(targets,q,dq);
    }
    @Override public double[] targets(){return targets.clone();}
    @Override public double[] lastAction() {
        double[] result=new double[22];for(int i=0;i<20;i++)result[K1FootballPolicy.ORDER[i]]=action[i];return result;
    }
    @Override public int countdown(){return countdown;}
    @Override public long policySteps(){return steps;}
    @Override public String modeLabel(){return active?"official_k1_"+mode.name().toLowerCase(Locale.ROOT):"walk";}
    @Override public void stop(){active=false;}
    private static NbtList list(double[] values){var out=new NbtList();for(double value:values)out.add(NbtDouble.of(value));return out;}
    private static double[] read(NbtCompound state,String key,int size) {
        var list=state.getList(key,NbtElement.DOUBLE_TYPE);check(list.size()==size,"K1 football saved "+key);
        double[] out=new double[size];for(int i=0;i<size;i++)out[i]=list.getDouble(i);K1FootballPolicy.finite(out);return out;
    }
    @Override public NbtCompound save() {
        var out=new NbtCompound();out.putString("contract",policy.contract);out.putString("mode",mode.name());
        out.putInt("countdown",countdown);out.putLong("steps",steps);out.putBoolean("initialized",initialized);out.putBoolean("active",active);
        out.put("history",list(history));out.put("action",list(action));out.put("targets",list(targets));out.put("desired",list(desired));
        out.put("command",list(new double[]{ballForward,ballLeft,heading}));out.putBoolean("visible",visible);return out;
    }
    @Override public void restore(NbtCompound state) {
        check(state.getString("contract").equals(policy.contract),"K1 football saved contract");
        var nextMode=FootballAction.valueOf(state.getString("mode"));
        check(nextMode==FootballAction.SHOOT||nextMode==FootballAction.PASS,"K1 football saved action");
        int nextCountdown=state.getInt("countdown");long nextSteps=state.getLong("steps");
        check(nextCountdown>=0&&nextCountdown<10&&nextSteps>=0,"K1 football saved schedule");
        double[] nextHistory=read(state,"history",710),nextAction=read(state,"action",20),
            nextTargets=read(state,"targets",22),nextDesired=read(state,"desired",22),nextCommand=read(state,"command",3);
        for(double value:nextHistory)check(Math.abs(value)<=100,"K1 football saved observation range");
        for(double value:nextAction)check(Math.abs(value)<=10,"K1 football saved action range");
        history=nextHistory;action=nextAction;targets=nextTargets;desired=nextDesired;mode=nextMode;countdown=nextCountdown;steps=nextSteps;
        initialized=state.getBoolean("initialized");active=state.getBoolean("active");visible=state.getBoolean("visible");
        ballForward=nextCommand[0];ballLeft=nextCommand[1];heading=nextCommand[2];
    }
}
