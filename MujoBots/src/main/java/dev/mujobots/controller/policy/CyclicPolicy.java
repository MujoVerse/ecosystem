package dev.mujobots.controller.policy;

import com.google.gson.*;
import dev.mujobots.api.BallSkill;
import net.minecraft.nbt.*;
import java.util.*;
import static dev.mujobots.controller.policy.PolicySpec.*;

/** One cyclic walking/ball session; switching models preserves its physical state. */
public final class CyclicPolicy implements BallSkill {
    private final PolicySpec spec;
    private final JsonObject config,skill;
    private final int n,historyLength,frameWidth;
    private final float[] offset,minimum,maximum;
    private PolicyInference walkInference,ballInference;
    private double[] targets;
    private float[] previousQ,filteredVelocity,history,lastOutput,lastObservation;
    private float phase,rawFrequency,frequency,oldX,oldY;
    private double slowTime,ballAge,lastBallDistance;
    private double ballX,ballY,ballVx,ballVy,soleX,soleY,heading,speed,supportDifference;
    private boolean visible,requested,walking,kicking,trace;
    private final double[] command=new double[3];
    private int countdown;
    private long totalSteps,ballSteps;
    private Map<String,Object> lastCheckpoint;
    private double[] lastBall;

    public CyclicPolicy(PolicySpec spec) {
        this.spec=spec;config=spec.observation.getAsJsonObject("phase");
        skill=spec.data.has("ball_skill")?spec.data.getAsJsonObject("ball_skill"):null;
        n=spec.actionJoints.length;historyLength=integer(config,"history");frameWidth=8+2*n;
        offset=new float[n];minimum=new float[n];maximum=new float[n];
        var limits=config.getAsJsonArray("joint_limits");
        for(int i=0;i<n;i++) {
            offset[i]=(float)spec.offset[i];var pair=numbers(limits.get(i),2);minimum[i]=(float)pair[0];maximum[i]=(float)pair[1];
        }
        filteredVelocity=new float[spec.joints.length];lastOutput=new float[spec.actionWidth()];
        targets=spec.defaults.clone();for(int i=0;i<targets.length;i++)targets[i]=(float)targets[i];
        rawFrequency=frequency=value(config,"base_frequency");slowTime=config.get("stop_delay").getAsDouble();
        countdown=spec.data.has("initial_inference")&&text(spec.data,"initial_inference").equals("last_substep")?spec.period-1:0;
    }
    public void initialize(PolicyInference walk,PolicyInference ball){walkInference=walk;ballInference=ball;}
    public void trace(boolean trace){this.trace=trace;}
    public void walk(double[] values){System.arraycopy(values,0,command,0,3);}
    public void supportDifference(double value){supportDifference=value;}
    /** Semantic SHOOT approach, above the source-derived observation/action pipeline. */
    public double[] approachCommand() {
        double[] out=new double[3];
        if(skill==null||!skill.has("approach")||!requested||!visible||kicking
                ||ballAge>skill.getAsJsonObject("exit").get("unseen_seconds").getAsDouble())return out;
        var entry=skill.getAsJsonObject("entry");
        double x=ballX-soleX,y=ballY-soleY,distance=Math.hypot(x,y);
        double threshold=value(entry,"distance")+(lastBallDistance<value(entry,"distance")?value(entry,"hysteresis"):-value(entry,"hysteresis"));
        if(distance<=threshold)return out;
        var approach=skill.getAsJsonObject("approach");double angle=Math.atan2(y,x);
        if(Math.abs(angle)<=value(approach,"turn_before_angle"))
            out[0]=Math.min(spec.capabilities.maximumForward(),value(approach,"speed"))*Math.max(0,Math.cos(angle));
        out[2]=Math.clamp(angle*value(approach,"turn_gain"),-spec.capabilities.maximumYawRate(),spec.capabilities.maximumYawRate());
        return out;
    }
    public long totalPolicySteps(){return totalSteps;}
    public boolean kicking(){return kicking;}
    public float[] lastOutput(){return lastOutput.clone();}
    public float[] lastObservation(){return lastObservation.clone();}
    public Map<String,Object> lastCheckpoint(){return lastCheckpoint;}
    public double[] lastBall(){return lastBall==null?null:lastBall.clone();}
    @Override public void begin(Handoff state) {
        check(skill!=null,"no declared ball model");
        requested=true;
    }
    @Override public void command(double x,double y,boolean seen,double targetHeading,double targetSpeed,int foot) {
        ballX=x;ballY=y;visible=seen;heading=targetHeading;speed=targetSpeed;ballAge=0;
    }
    @Override public void ballKinematics(double vx,double vy,double sx,double sy){ballVx=vx;ballVy=vy;soleX=sx;soleY=sy;}
    @Override public void stop(){requested=false;}
    @Override public String modeLabel(){return "POLICY_"+spec.id+(kicking?"_BALL":"_WALK");}
    @Override public long policySteps(){return ballSteps;}
    @Override public int countdown(){return countdown;}
    @Override public double[] targets(){return targets.clone();}
    @Override public double[] lastAction() {
        double[] action=new double[spec.joints.length];var clip=range(kicking?skill.getAsJsonObject("action"):spec.action,"clip");
        for(int i=0;i<n;i++)action[spec.actionIndices[i]]=Math.clamp(lastOutput[i],clip[0],clip[1]);return action;
    }
    private static float value(JsonObject data,String key){return data.get(key).getAsFloat();}
    private void observe(double[] q,double[] dq) {
        float limit=value(config,"velocity_change_limit");
        for(int i=0;i<q.length;i++) {
            float velocity=previousQ==null?(float)dq[i]:((float)q[i]-previousQ[i])*500f;
            float old=filteredVelocity[i];filteredVelocity[i]+=Math.clamp(velocity-old,Math.min(-limit,-old),Math.max(limit,-old));
        }
        if(previousQ==null)previousQ=new float[q.length];for(int i=0;i<q.length;i++)previousQ[i]=(float)q[i];
    }
    /** Keep measured state/history current while another installed provider owns torque. */
    public void observeInactive(double[] q,double[] dq,double[] orientation,double[] gyro,double[] activeTargets,int activeCountdown) {
        observe(q,dq);targets=activeTargets.clone();slowTime=0;
        if(activeCountdown==0)pushHistory(q,orientation,gyro);
        countdown=activeCountdown;advance();
    }
    public void resume(Handoff state){targets=state.targets();countdown=state.countdown();requested=false;}
    @Override public double[] substep(double[] q,double[] dq,double[] orientation,double[] gyro) {
        observe(q,dq);
        if(countdown==0) {
            if(trace)lastCheckpoint=checkpoint();
            lastObservation=observation(q,orientation,gyro);
            lastOutput=(kicking?ballInference:walkInference).infer(lastObservation);
            transform(lastOutput);totalSteps++;if(kicking)ballSteps++;countdown=spec.period;
        }
        countdown--;advance();
        double[] torque=new double[q.length];
        for(int i=0;i<torque.length;i++)torque[i]=Math.clamp((float)((float)((float)spec.kp[i]*((float)targets[i]-(float)q[i]))
            -(float)((float)spec.kd[i]*(float)dq[i])),-spec.effort[i],spec.effort[i]);
        return torque;
    }
    private double[] gravity(double[] orientation) {
        double[] quat=orientation.clone(),imu=spec.imuQuaternion.clone();
        for(int i=0;i<4;i++){quat[i]=(float)quat[i];imu[i]=(float)imu[i];}
        return PolicyObservation.inverse(imu,PolicyObservation.inverse(quat,new double[]{0,0,-1},true),true);
    }
    private double[] gyro(double[] gyro) {
        var values=gyro.clone();var imu=spec.imuQuaternion.clone();
        for(int i=0;i<values.length;i++)values[i]=(float)values[i];for(int i=0;i<4;i++)imu[i]=(float)imu[i];
        return PolicyObservation.inverse(imu,values,true);
    }
    private void pushHistory(double[] q,double[] orientation,double[] gyro) {
        float[] frame=new float[frameWidth];double[] g=gravity(orientation),w=gyro(gyro);
        for(int i=0;i<3;i++){frame[i]=(float)g[i];frame[3+i]=(float)w[i];}
        for(int i=0;i<n;i++){frame[6+i]=Math.clamp((float)q[spec.actionIndices[i]],minimum[i],maximum[i])-offset[i];frame[6+n+i]=(float)targets[spec.actionIndices[i]]-offset[i];}
        if(history==null) {
            history=new float[historyLength*frameWidth];
            for(int h=0;h<historyLength;h++){System.arraycopy(frame,0,history,h*frameWidth,frameWidth);if(h<historyLength-1)Arrays.fill(history,h*frameWidth+3,h*frameWidth+6,0);}
        } else {
            System.arraycopy(history,frameWidth,history,0,history.length-frameWidth);
            System.arraycopy(frame,0,history,history.length-frameWidth,frameWidth);
        }
    }
    private float[] observation(double[] q,double[] orientation,double[] gyro) {
        long phaseStart=dev.mujocraft.physics.PhysicsTimings.start();
        try {
        pushHistory(q,orientation,gyro);
        double[] cmd=command.clone(),slow=numbers(config.get("slow_command"),3);
        if(requested||Math.abs(cmd[0])>=slow[0]||Math.abs(cmd[1])>=slow[1]||Math.abs(cmd[2])>=slow[2])slowTime=0;
        boolean moving=cmd[0]!=0||cmd[1]!=0||cmd[2]!=0||requested||slowTime<config.get("stop_delay").getAsDouble();
        if(moving&&!walking) {
            boolean left=cmd[1]!=0?cmd[1]>0:cmd[2]!=0?cmd[2]>0:supportDifference>0;
            phase=left?0:.5f;
        }
        walking=moving;
        if(!moving)phase=0;
        else if(cmd[0]==0&&cmd[1]==0&&cmd[2]==0&&!requested)cmd[0]=value(config,"stop_forward");
        float angle=2f*(float)Math.PI*phase,cos=moving?(float)Math.cos(angle):0,sin=moving?(float)Math.sin(angle):0;
        float x=(float)(ballX-soleX),y=(float)(ballY-soleY);float distance=(float)Math.sqrt(x*x+y*y);
        boolean fresh=visible&&(skill==null||ballAge<=skill.getAsJsonObject("exit").get("unseen_seconds").getAsDouble());
        if(skill!=null) {
            var entry=skill.getAsJsonObject("entry");float d=value(entry,"distance"),h=value(entry,"hysteresis");
            float threshold=d+(lastBallDistance<d?h:-h);
            kicking=requested&&fresh&&moving&&distance<=threshold;
            lastBallDistance=distance+(kicking?-h:h);
        } else kicking=false;
        float radius=value(config,"ball_position_limit");if(distance>radius){x*=radius/distance;y*=radius/distance;}
        float dx=x-oldX,dy=y-oldY;if((float)Math.sqrt(dx*dx+dy*dy)>value(config,"old_ball_reset_distance")){oldX=x;oldY=y;}
        var out=new Floats(kicking?23+3*n:spec.observationWidth);
        if(kicking) {
            var obs=skill.getAsJsonObject("observation");double[] g=gravity(orientation),w=gyro(gyro);
            for(double v:g)out.add((float)v);for(double v:w)out.add((float)v);
            float heading=(float)this.heading,pi=(float)Math.PI;
            if(heading< -pi||heading>=pi)heading-= (float)Math.floor((heading+pi)/(2f*pi))*(2f*pi);
            out.add(x*value(obs,"position_scale"));out.add(y*value(obs,"position_scale"));out.add(heading/pi);
            out.add(cos);out.add(sin);positions(out,q);velocities(out);lastTargets(out);out.add(rawFrequency);
            for(double flag:numbers(obs.get("flags"),3))out.add((float)flag);
            float vx=(float)ballVx,vy=(float)ballVy,norm=(float)Math.sqrt(vx*vx+vy*vy),limit=value(obs,"velocity_limit");
            if(norm>limit){vx*=limit/norm;vy*=limit/norm;}
            out.add(vx*value(obs,"velocity_scale"));out.add(vy*value(obs,"velocity_scale"));out.add(0);
            out.add((float)Math.sin(heading));out.add((float)Math.cos(heading));
            var speedRange=numbers(skill.get("speed"),2);out.add((float)Math.clamp(speed,speedRange[0],speedRange[1])*value(obs,"speed_scale"));
            out.add(oldX*value(obs,"position_scale"));out.add(oldY*value(obs,"position_scale"));
            clip(out.values,range(obs,"clip"));
        } else {
            for(float v:history)out.add(v);for(double v:cmd)out.add(moving?(float)v:0);
            out.add(cos);out.add(sin);velocities(out);out.add(rawFrequency);for(int i=0;i<6;i++)out.add(0);
            clip(out.values,range(spec.observation,"clip"));
        }
        if(trace)lastBall=new double[]{ballX-soleX,ballY-soleY,ballVx,ballVy,heading,speed,fresh?1:0,requested?1:0};
        oldX=x;oldY=y;return out.finish();
    
        } finally { dev.mujocraft.physics.PhysicsTimings.finish(dev.mujocraft.physics.PhysicsTimings.OBSERVATION,phaseStart); }
    }
    private void positions(Floats out,double[] q){for(int i=0;i<n;i++)out.add(Math.clamp((float)q[spec.actionIndices[i]],minimum[i],maximum[i])-offset[i]);}
    private void velocities(Floats out){for(int i:spec.actionIndices)out.add(filteredVelocity[i]*value(config,"velocity_scale"));}
    private void lastTargets(Floats out){for(int i=0;i<n;i++)out.add((float)targets[spec.actionIndices[i]]-offset[i]);}
    private static void clip(float[] values,double[] clip){for(int i=0;i<values.length;i++)values[i]=(float)Math.clamp(values[i],clip[0],clip[1]);}
    private void transform(float[] raw) {
        check(raw.length==n+1,"cyclic action width");for(float v:raw)check(Float.isFinite(v),"non-finite cyclic action");
        var action=kicking?skill.getAsJsonObject("action"):spec.action;
        double[] clip=range(action,"clip"),scale=numbers(action.has("scale")?action.get("scale"):new JsonPrimitive(1),n),
            bias=numbers(action.has("bias")?action.get("bias"):new JsonPrimitive(0),n),
            offset=numbers(action.has("offset")?action.get("offset"):new JsonPrimitive(0),n);
        double[] desired=spec.defaults.clone();for(int i=0;i<desired.length;i++)desired[i]=(float)desired[i];
        for(int i=0;i<n;i++)desired[spec.actionIndices[i]]=(float)(((float)Math.clamp(raw[i],clip[0],clip[1])+(float)bias[i])*(float)scale[i]+(float)offset[i]);
        float alpha=action.has("filter")?action.get("filter").getAsFloat():1;
        for(int i=0;i<targets.length;i++) {
            targets[i]=(float)((float)targets[i]+alpha*((float)desired[i]-(float)targets[i]));
            check(Double.isFinite(targets[i]),"non-finite cyclic target");
        }
        var frequencyClip=numbers(config.get("frequency_clip"),2);rawFrequency=(float)Math.clamp(raw[n],frequencyClip[0],frequencyClip[1]);
        frequency=value(config,"base_frequency")+rawFrequency;
    }
    private void advance(){slowTime+=.002;ballAge+=.002;if(walking)phase=(phase+.002f*frequency)%1f;}
    private static final class Floats {
        final float[] values;int index;
        Floats(int width){values=new float[width];}void add(float value){values[index++]=value;}
        float[] finish(){check(index==values.length,"cyclic observation width");return values;}
    }
    public Map<String,Object> checkpoint() {
        var out=new LinkedHashMap<String,Object>();out.put("phase",phase);out.put("raw_frequency",rawFrequency);out.put("frequency",frequency);
        out.put("filtered_velocity",filteredVelocity.clone());out.put("previous_q",previousQ==null?null:previousQ.clone());
        float[][] frames=null;if(history!=null){frames=new float[historyLength][frameWidth];for(int i=0;i<historyLength;i++)System.arraycopy(history,i*frameWidth,frames[i],0,frameWidth);}
        out.put("history",frames);out.put("old_ball",new float[]{oldX,oldY});out.put("walking",walking);out.put("slow_time",slowTime);out.put("kicking",kicking);out.put("last_ball_distance",lastBallDistance);out.put("sole_height_difference",supportDifference);
        out.put("prior_targets",targets.clone());
        return out;
    }
    private static void put(NbtCompound out,String key,double[] values){var list=new NbtList();for(double v:values)list.add(NbtDouble.of(v));out.put(key,list);}
    private static double[] doubles(float[] values){if(values==null)return new double[0];double[] out=new double[values.length];for(int i=0;i<out.length;i++)out[i]=values[i];return out;}
    private static double[] read(NbtCompound in,String key,int width){var list=in.getList(key,NbtElement.DOUBLE_TYPE);check(list.size()==width,"saved cyclic "+key);double[] out=new double[width];for(int i=0;i<width;i++){out[i]=list.getDouble(i);check(Double.isFinite(out[i]),"finite saved cyclic "+key);}return out;}
    private static float[] floats(double[] values){float[] out=new float[values.length];for(int i=0;i<out.length;i++){out[i]=(float)values[i];check(Float.isFinite(out[i]),"float32 cyclic saved state");}return out;}
    @Override public NbtCompound save() {
        var out=new NbtCompound();put(out,"targets",targets);put(out,"previousQ",doubles(previousQ));put(out,"filteredVelocity",doubles(filteredVelocity));put(out,"history",doubles(history));put(out,"lastOutput",doubles(lastOutput));put(out,"command",command);
        out.putFloat("phase",phase);out.putFloat("rawFrequency",rawFrequency);out.putFloat("frequency",frequency);out.putFloat("oldX",oldX);out.putFloat("oldY",oldY);
        out.putDouble("slowTime",slowTime);out.putDouble("ballAge",ballAge);out.putDouble("lastBallDistance",lastBallDistance);
        put(out,"ball",new double[]{ballX,ballY,ballVx,ballVy,soleX,soleY,heading,speed,supportDifference});
        out.putBoolean("visible",visible);out.putBoolean("requested",requested);out.putBoolean("walking",walking);out.putBoolean("kicking",kicking);
        out.putInt("countdown",countdown);out.putLong("totalSteps",totalSteps);out.putLong("ballSteps",ballSteps);return out;
    }
    @Override public void restore(NbtCompound in) {
        targets=read(in,"targets",spec.joints.length);filteredVelocity=floats(read(in,"filteredVelocity",spec.joints.length));
        for(double v:targets)check(Float.isFinite((float)v),"float32 cyclic saved target");
        previousQ=in.getList("previousQ",NbtElement.DOUBLE_TYPE).isEmpty()?null:floats(read(in,"previousQ",spec.joints.length));
        history=in.getList("history",NbtElement.DOUBLE_TYPE).isEmpty()?null:floats(read(in,"history",historyLength*frameWidth));
        lastOutput=floats(read(in,"lastOutput",n+1));System.arraycopy(read(in,"command",3),0,command,0,3);
        phase=in.getFloat("phase");rawFrequency=in.getFloat("rawFrequency");frequency=in.getFloat("frequency");oldX=in.getFloat("oldX");oldY=in.getFloat("oldY");
        slowTime=in.getDouble("slowTime");ballAge=in.getDouble("ballAge");lastBallDistance=in.getDouble("lastBallDistance");
        for(double v:new double[]{phase,rawFrequency,frequency,oldX,oldY,slowTime,ballAge,lastBallDistance})check(Double.isFinite(v),"finite saved cyclic scalar");
        check(phase>=0&&phase<1&&frequency>0&&slowTime>=0&&ballAge>=0,"saved cyclic phase/timers");
        var ball=read(in,"ball",9);ballX=ball[0];ballY=ball[1];ballVx=ball[2];ballVy=ball[3];soleX=ball[4];soleY=ball[5];heading=ball[6];speed=ball[7];supportDifference=ball[8];
        visible=in.getBoolean("visible");requested=in.getBoolean("requested");walking=in.getBoolean("walking");kicking=in.getBoolean("kicking");
        countdown=in.getInt("countdown");check(countdown>=0&&countdown<spec.period,"cyclic saved countdown");totalSteps=in.getLong("totalSteps");ballSteps=in.getLong("ballSteps");
        check(totalSteps>=0&&ballSteps>=0&&ballSteps<=totalSteps,"saved cyclic counters");
    }
}
