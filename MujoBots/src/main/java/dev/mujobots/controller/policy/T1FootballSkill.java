package dev.mujobots.controller.policy;

import dev.mujobots.api.*;
import net.minecraft.nbt.*;
import java.util.*;
import static dev.mujobots.controller.policy.PolicySpec.check;

/** A finite official reference-conditioned kick, with per-entity temporal state. */
public final class T1FootballSkill implements BallSkill {
    private final T1FootballPolicy policy;
    private final T1GoalieSkill goalie;
    private T1FootballPolicy.History history=new T1FootballPolicy.History();
    private double[] targets=new double[23],desired=new double[23],action=new double[21],kick=new double[4];
    private double forward,left,heading,yaw,gx,gy;
    private boolean visible,active,initialized,finished,usingForward=true,mirrored;
    private int preferredFoot;
    private int countdown,reference,index,end;
    private double[] passAnchor=new double[21];
    private long steps;
    private FootballAction mode=FootballAction.SHOOT;
    public T1FootballSkill(T1FootballPolicy policy){this.policy=policy;goalie=new T1GoalieSkill(policy);}
    @Override public boolean select(FootballAction requested){
        if(requested!=FootballAction.SHOOT&&!(requested==FootballAction.KICK&&policy.hasFancy())
            &&!(requested==FootballAction.GOALKEEP&&policy.hasGoalie())&&!(requested==FootballAction.PASS&&policy.hasPass())
            &&!(requested==FootballAction.FANCY_FORWARD_KICK&&policy.hasFancyForward()))return false;
        mode=requested;return true;
    }
    @Override public boolean accepts(FootballRequest request){
        return goalie.accepts(request)||request.action()==FootballAction.SHOOT
            ||request.action()==FootballAction.PASS&&policy.hasPass()&&request.preferredFoot()==0
            ||request.action()==FootballAction.FANCY_FORWARD_KICK&&policy.hasFancyForward()&&request.preferredFoot()==0
            ||(request.action()==FootballAction.KICK&&policy.hasFancy()&&request.preferredFoot()!=1);
    }
    @Override public void begin(Handoff handoff) {
        if(mode==FootballAction.GOALKEEP){goalie.begin(handoff);return;}
        double[] start=handoff.targets();
        check(start.length==23&&handoff.countdown()>=0&&handoff.countdown()<10,"T1 football handoff");
        K1FootballPolicy.finite(start);
        targets=start;desired=start.clone();action=new double[21];kick=new double[4];
        passAnchor=new double[21];
        countdown=handoff.countdown();history=new T1FootballPolicy.History(mode==FootballAction.KICK);
        visible=false;active=true;initialized=false;finished=false;reference=0;index=0;end=0;yaw=0;gx=0;gy=0;
        preferredFoot=0;usingForward=true;mirrored=false;
    }
    @Override public void command(double forward,double left,boolean seen,double heading,double speed,int foot) {
        if(mode==FootballAction.GOALKEEP){goalie.command(forward,left,seen,heading,speed,foot);return;}
        check(Double.isFinite(forward)&&Double.isFinite(left)&&Double.isFinite(heading)&&Double.isFinite(speed)&&foot>=0&&foot<=2,"T1 kick command");
        this.forward=forward;this.left=left;this.heading=heading;preferredFoot=foot;
        // The native fancy trajectory is fixed to the entry heading, with no approach controller.
        visible=seen&&(mode!=FootballAction.KICK||forward>=.45&&forward<=.75&&Math.abs(left)<=.12
            &&Math.abs(Math.atan2(Math.sin(heading),Math.cos(heading)))<=.15);
        if(mode==FootballAction.PASS)visible=seen&&forward>=.26&&forward<=.30&&left>=.08&&left<=.12
            &&Math.abs(Math.atan2(Math.sin(heading),Math.cos(heading)))<=.1;
        if(mode==FootballAction.FANCY_FORWARD_KICK)visible=seen&&forward>=.22&&forward<=.34&&left>=.08&&left<=.12
            &&Math.abs(Math.atan2(Math.sin(heading),Math.cos(heading)))<=.1;
    }
    private void initialize(double[] q,double[] orientation) {
        if(mode==FootballAction.PASS)passAnchor=Arrays.copyOfRange(q,2,23);
        if(mode==FootballAction.FANCY_FORWARD_KICK){
            usingForward=true;mirrored=false;reference=0;index=90;end=policy.fancyForward().referenceLength(0)-20;
            gx=0;gy=-.005;kick=new double[]{forward,left+.04,Math.cos(heading),Math.sin(heading)};
            yaw=Math.atan2(2*(orientation[0]*orientation[3]+orientation[1]*orientation[2]),
                1-2*(orientation[2]*orientation[2]+orientation[3]*orientation[3]));
            action=Arrays.copyOfRange(q,2,23);initialized=true;return;
        }
        if(mode==FootballAction.KICK) {
            usingForward=true;mirrored=false;reference=0;index=0;end=policy.fancy().referenceLength(0)-20;
            yaw=Math.atan2(2*(orientation[0]*orientation[3]+orientation[1]*orientation[2]),
                1-2*(orientation[2]*orientation[2]+orientation[3]*orientation[3]));
            action=Arrays.copyOfRange(q,2,23);initialized=true;return;
        }
        usingForward=Math.abs(heading)<.4;
        mirrored=preferredFoot==2||(preferredFoot==0&&(heading<-.4||(usingForward&&forward>0)));
        double x=Math.clamp(forward,.2,.8),y=Math.clamp(left,-.4,.4);
        if(mirrored)y=-y;
        int slot;
        if(usingForward) {
            if(y<-.05){reference=x<.25?0:1;index=x<.25?90:110;slot=x<.25?0:1;}
            else{reference=x<.4?2:1;index=x<.4?70:110;slot=x<.4?2:1;}
            end=policy.actor(true).referenceLength(reference)-(reference==0?110:90);
        } else {
            if(y<-.05){reference=x<.25?0:1;index=x<.25?90:110;slot=x<.25?4:5;}
            else{reference=x<.4?2:1;index=x<.4?70:110;slot=x<.4?6:5;}
            end=policy.actor(false).referenceLength(reference)-(reference==0?110:reference==2?70:90);
        }
        gx=0;gy=slot==6?.005:0;
        if(mirrored)gy=-gy;
        kick=new double[]{x,y+(slot==6?.05:0),Math.cos(heading),(mirrored?-1:1)*Math.sin(heading)};
        double w=orientation[0],qx=orientation[1],qy=orientation[2],qz=orientation[3];
        yaw=Math.atan2(2*(w*qz+qx*qy),1-2*(qy*qy+qz*qz));
        action=Arrays.copyOfRange(q,2,23);initialized=true;
    }
    @Override public double[] substep(double[] q,double[] dq,double[] orientation,double[] gyro) {
        if(mode==FootballAction.GOALKEEP){
            long previous=goalie.policySteps();double[] torque=goalie.substep(q,dq,orientation,gyro);
            steps+=goalie.policySteps()-previous;return torque;
        }
        check(active,"T1 football inactive");
        if(countdown==0) {
            if(!initialized&&visible)initialize(q,orientation);
            if(initialized) {
                if(index>end)finished=true;
                else {
                    boolean fancy=mode==FootballAction.KICK;
                    double[] observed=q.clone();
                    if(fancy)observed[21]-=T1FootballPolicy.fancyAnkleOffset(index);
                    double[] obs=T1FootballPolicy.frame(observed,dq,orientation,gyro,action,yaw,gx,gy,mirrored);
                    double[] extra=new double[fancy?64:68];
                    var actor=fancy?policy.fancy():mode==FootballAction.FANCY_FORWARD_KICK?policy.fancyForward():policy.actor(usingForward);
                    System.arraycopy(actor.reference(reference,index),0,extra,0,64);
                    if(!fancy)System.arraycopy(kick,0,extra,64,4);
                    action=actor.infer(obs,extra,history).action();
                    if(mirrored)action=T1FootballPolicy.mirrorAction(action);
                    if(mode==FootballAction.PASS)for(int i=0;i<21;i++)action[i]=passAnchor[i]+.6*(action[i]-passAnchor[i]);
                    System.arraycopy(action,0,desired,2,21);
                    if(fancy)desired[21]+=T1FootballPolicy.fancyAnkleOffset(index);
                    index++;steps++;
                }
            }
            countdown=10;
        }
        for(int i=0;i<23;i++)targets[i]=.8*targets[i]+.2*desired[i];
        countdown--;return T1FootballPolicy.torque(targets,q,dq);
    }
    @Override public boolean finished(){return mode==FootballAction.GOALKEEP?goalie.finished():finished;}
    @Override public double[] targets(){return mode==FootballAction.GOALKEEP?goalie.targets():targets.clone();}
    @Override public double[] lastAction(){if(mode==FootballAction.GOALKEEP)return goalie.lastAction();double[] out=new double[23];System.arraycopy(action,0,out,2,21);return out;}
    @Override public int countdown(){return mode==FootballAction.GOALKEEP?goalie.countdown():countdown;}
    @Override public long policySteps(){return steps;}
    @Override public String modeLabel(){if(mode==FootballAction.GOALKEEP)return goalie.modeLabel();if(mode==FootballAction.PASS)return active?"mujoverse_t1_short_pass":"walk";if(mode==FootballAction.FANCY_FORWARD_KICK)return active?"adapted_t1_fancy_forward_kick":"walk";return active?"official_t1_"+(mode==FootballAction.KICK?"fancy":usingForward?"forward":"side")+"_kick":"walk";}
    @Override public void stop(){active=false;goalie.stop();}
    private static NbtList list(double[] values){var out=new NbtList();for(double value:values)out.add(NbtDouble.of(value));return out;}
    private static double[] read(NbtCompound state,String key,int size) {
        var values=state.getList(key,NbtElement.DOUBLE_TYPE);check(values.size()==size,"T1 saved "+key);
        double[] out=new double[size];for(int i=0;i<size;i++)out[i]=values.getDouble(i);K1FootballPolicy.finite(out);return out;
    }
    @Override public NbtCompound save() {
        if(mode==FootballAction.GOALKEEP){var out=goalie.save();out.putString("mode",mode.name());out.putLong("totalSteps",steps);return out;}
        var out=new NbtCompound();out.putString("contract",policy.contract);out.putString("mode",mode.name());
        out.put("targets",list(targets));out.put("desired",list(desired));out.put("action",list(action));out.put("kick",list(kick));
        if(mode==FootballAction.PASS)out.put("passAnchor",list(passAnchor));
        out.put("command",list(new double[]{forward,left,heading,yaw,gx,gy}));
        double[][] histories=history.snapshot();for(int i=0;i<4;i++)out.put("history"+i,list(histories[i]));
        out.putInt("countdown",countdown);out.putLong("steps",steps);out.putInt("reference",reference);
        out.putInt("index",index);out.putInt("end",end);out.putBoolean("visible",visible);
        out.putBoolean("active",active);out.putBoolean("initialized",initialized);out.putBoolean("finished",finished);
        out.putBoolean("forward",usingForward);
        out.putInt("preferredFoot",preferredFoot);out.putBoolean("mirrored",mirrored);return out;
    }
    @Override public void restore(NbtCompound out) {
        if(out.getString("mode").equals("GOALKEEP")){
            goalie.restore(out);long total=out.getLong("totalSteps");
            check(total>=goalie.policySteps(),"T1 goalie total inference count");steps=total;mode=FootballAction.GOALKEEP;return;
        }
        check(out.getString("contract").equals(policy.contract),"T1 saved contract");
        double[] t=read(out,"targets",23),d=read(out,"desired",23),a=read(out,"action",21),
            k=read(out,"kick",4),c=read(out,"command",6);
        var savedMode=out.contains("mode")?FootballAction.valueOf(out.getString("mode")):FootballAction.SHOOT;
        check(savedMode==FootballAction.SHOOT||savedMode==FootballAction.KICK&&policy.hasFancy()
            ||savedMode==FootballAction.PASS&&policy.hasPass()
            ||savedMode==FootballAction.FANCY_FORWARD_KICK&&policy.hasFancyForward(),"T1 saved action");
        double[] anchor=savedMode==FootballAction.PASS?read(out,"passAnchor",21):new double[21];
        boolean fancy=savedMode==FootballAction.KICK;
        boolean fancyForward=savedMode==FootballAction.FANCY_FORWARD_KICK;
        var h=new T1FootballPolicy.History(fancy);double[][] hs=new double[4][];
        for(int i=0;i<4;i++)hs[i]=read(out,"history"+i,out.getList("history"+i,NbtElement.DOUBLE_TYPE).size());
        h.restore(hs);
        int count=out.getInt("countdown"),ref=out.getInt("reference"),frame=out.getInt("index"),last=out.getInt("end");
        long n=out.getLong("steps");boolean init=out.getBoolean("initialized"),fwd=out.getBoolean("forward"),
            done=out.getBoolean("finished");
        check(count>=0&&count<10&&n>=0&&ref>=0&&ref<4,"T1 saved timing/reference");
        if(init) {
            check(fancy||fancyForward?ref==0:ref<3,"T1 selected reference");
            int expected=fancyForward?policy.fancyForward().referenceLength(0)-20:fancy?policy.fancy().referenceLength(0)-20:
                policy.actor(fwd).referenceLength(ref)-(ref==0?110:ref==2&&!fwd?70:90);
            int start=fancy?0:ref==0?90:ref==1?110:70;
            check(last==expected&&frame>=start&&frame<=last+1&&hs[0].length>0,"T1 saved trajectory");
            check(!done||frame==last+1,"T1 saved completion");
        } else check(hs[0].length==0&&!done,"T1 uninitialized history");
        check(k[0]>=0&&k[0]<=.8&&Math.abs(k[1])<=.45&&Math.abs(k[2])<=1&&Math.abs(k[3])<=1,"T1 saved kick command");
        check(c[4]==0&&Math.abs(c[5])<=.01,"T1 saved gravity offset");
        targets=t;desired=d;action=a;kick=k;forward=c[0];left=c[1];heading=c[2];yaw=c[3];gx=c[4];gy=c[5];
        history=h;countdown=count;steps=n;reference=ref;index=frame;end=last;initialized=init;finished=done;
        usingForward=fwd;mode=savedMode;preferredFoot=out.getInt("preferredFoot");
        check(preferredFoot>=0&&preferredFoot<=2,"T1 saved foot");
        mirrored=out.getBoolean("mirrored");visible=out.getBoolean("visible");active=out.getBoolean("active");
        check(!fancy||preferredFoot!=1&&!mirrored&&usingForward&&gx==0&&gy==0,"T1 fancy saved options");
        check(savedMode!=FootballAction.PASS||preferredFoot==0&&(!init||usingForward&&mirrored&&ref<=1),"T1 pass saved options");
        check(!fancyForward||preferredFoot==0&&!mirrored&&usingForward&&(!init||gx==0&&gy==-.005),"T1 fancy-forward saved options");
        passAnchor=anchor;
    }
}
