package dev.mujobots.controller.g1;

import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtList;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;

/** SONIC G1 mode at50 Hz; PD torques at500 Hz. References never move the root. */
public final class G1SonicController {
    public static final double PHYSICS_DT=.002, POLICY_DT=.02;
    private static final int BLEND_FRAMES=8;
    private final G1Pack pack;
    private final Deque<double[]> history=new ArrayDeque<>();
    private G1Reference reference;
    private String name="stand",forwardReference="walk",pausedName="";
    private boolean loop=true,manual,headingInitialized,suppressNextPause;
    private double frame,heading,pausedFrame,rate=1;
    private int countdown,transitionRemaining;
    private long policySteps;
    private double[] command=new double[3],targets,lastAction=new double[29],transitionQ,transitionRotation;
    private float[] lastEncoder=new float[1762],lastDecoder=new float[994];
    private com.google.gson.JsonObject lastRecordingReference;

    public G1SonicController(G1Pack pack) {this.pack=pack;targets=pack.defaults.clone();}
    public double[] command(){return command.clone();}
    public double[] targets(){return targets.clone();}
    /** Decoder action reordered from Isaac Lab to MJCF joint order. */
    public double[] jointOrderedAction(){
        double[] result=new double[29];
        for(int i=0;i<29;i++)result[i]=lastAction[pack.labToMj[i]];
        return result;
    }
    public long policySteps(){return policySteps;}
    public String currentReference(){return name;}
    public double referenceFrame(){return frame;}
    /** Captured before advancing frame, so the phase belongs to this inference, not the next one. */
    public com.google.gson.JsonObject recordingReference(){return lastRecordingReference==null?null:lastRecordingReference.deepCopy();}
    public double worldHeading(){return heading;}
    /** Select a packaged forward gait without restarting its phase on every command. */
    public void forwardReference(String requested){pack.reference(requested);if(!requested.equals(forwardReference))clearForwardPhase();forwardReference=requested;}
    public String forwardReference(){return forwardReference;}
    /** Re-enter SONIC from another torque policy using current proprioception and a fresh transition. */
    public void resetHistoryForHandoff() {
        history.clear();lastAction=new double[29];countdown=0;
        transitionRemaining=BLEND_FRAMES;transitionQ=null;transitionRotation=null;
        if(!manual)headingInitialized=false;
        clearForwardPhase();
    }
    /** Discard a paused gait and inhibit caching on the next policy update, without changing playback. */
    public void clearForwardPhase(){discardPausedPhase();suppressNextPause=true;}
    private void discardPausedPhase(){pausedName="";pausedFrame=0;}
    public boolean referenceFinished(){return reference!=null&&!loop&&frame>=reference.frameCount()-1;}
    public boolean shooting(){return manual&&name.equals("kick");}
    public float[] lastEncoderObservation(){return lastEncoder.clone();}
    public float[] lastDecoderObservation(){return lastDecoder.clone();}

    /** A direction is enabled only when its own reference is in this package. */
    public void command(double forward,double lateral,double yawRate) {
        var envelope=dev.mujobots.api.RobotSpeedLimits.Envelope.of(pack.walkEnvelope());
        command=envelope.clamp(forward,lateral,yawRate);
        if(!pack.hasReference("backward"))command[0]=Math.max(0,command[0]);
        if(!pack.hasReference("left"))command[1]=Math.min(0,command[1]);
        if(!pack.hasReference("right"))command[1]=Math.max(0,command[1]);
        manual=false;
        String desired=automaticReference();
        if(!desired.equals(forwardReference)&&!isDedicatedTurn(desired))clearForwardPhase();
    }
    /** Explicit reference request; repeating this method deliberately restarts playback. */
    public void playReference(String requested,double worldHeading,boolean repeat) {
        reference=pack.reference(requested);name=requested;loop=repeat;frame=0;rate=1;
        clearForwardPhase();
        heading=worldHeading;headingInitialized=true;manual=true;command=new double[3];
        transitionRemaining=BLEND_FRAMES;transitionQ=null;transitionRotation=null;
    }
    /** The bundled kick is a reference skill, not a calibrated ball-speed controller. */
    public void shoot(double worldHeading) {
        if(!shooting())playReference("kick",worldHeading,false);
        else heading=worldHeading;
    }
    public void stop(){command(0,0,0);}

    public double[] substep(double[] q,double[] dq,double[] quaternion,double[] gyro) {
        if(countdown==0) {
            prepare(q,quaternion);
            double[][] future=new double[10][],velocity=new double[10][];
            for(int i=0;i<10;i++) {
                double at=i*5;
                future[i]=referencePose(at);
                double before=at==0&&frame==0?0:at-1;
                double[] from=referencePose(before),to=referencePose(at+1);
                velocity[i]=new double[29];
                for(int j=0;j<29;j++)velocity[i][j]=(to[j+7]-from[j+7])/((at+1-before)*POLICY_DT);
            }
            lastRecordingReference=new com.google.gson.JsonObject();
            lastRecordingReference.addProperty("kind","g1_reference");
            lastRecordingReference.addProperty("name",name);
            lastRecordingReference.addProperty("frame_offset",frame);
            lastRecordingReference.addProperty("fps",reference.fps);
            lastRecordingReference.addProperty("loop",loop);
            infer(q,dq,quaternion,gyro,future,velocity);
            frame+=reference.fps*POLICY_DT*rate;
            if(transitionRemaining>0)transitionRemaining--;
            policySteps++;countdown=10;
        }
        countdown--;
        double[] torque=new double[29];
        for(int i=0;i<29;i++) {
            double effort=4*pack.kp[i]*pack.scale[i];
            torque[i]=Math.clamp(pack.kp[i]*(targets[i]-q[i])-pack.kd[i]*dq[i],-effort,effort);
        }
        return torque;
    }

    private void prepare(double[] q,double[] quaternion) {
        if(!headingInitialized){heading=G1Math.yaw(quaternion);headingInitialized=true;}
        if(!manual) {
            command(command[0],command[1],command[2]);
            double forward=Math.abs(command[0]),lateral=Math.abs(command[1]);
            String desired=automaticReference();
            if(reference==null||!name.equals(desired)) {
                if(isDedicatedTurn(desired)&&!suppressNextPause&&reference!=null&&name.equals(forwardReference)) {
                    pausedName=name;pausedFrame=frame;
                }
                double nextFrame=desired.equals(forwardReference)&&desired.equals(pausedName)?pausedFrame:0;
                if(!isDedicatedTurn(desired))discardPausedPhase();
                reference=pack.reference(desired);name=desired;frame=nextFrame;loop=true;
                transitionRemaining=BLEND_FRAMES;transitionQ=q.clone();transitionRotation=quaternion.clone();
            }
            heading+=command[2]*POLICY_DT;
            if(lateral>forward&&lateral>.015)rate=Math.clamp(lateral/Math.max(.05,reference.nominalSpeed),.2,1.5);
            else if(forward>.015)rate=Math.clamp(forward/Math.max(.05,reference.nominalSpeed),.2,1.5);
            else if(!name.equals("stand")) {
                rate=name.equals("walk")?.45:Math.clamp(Math.abs(command[2])/Math.max(.05,Math.abs(reference.nominalYawRate)),.2,1.5);
            } else rate=1;
        }
        suppressNextPause=false;
        if(reference==null)reference=pack.reference(name);
        if(transitionQ==null){transitionQ=q.clone();transitionRotation=quaternion.clone();}
    }

    private String automaticReference() {
        double forward=Math.abs(command[0]),lateral=Math.abs(command[1]);
        if(lateral>forward&&lateral>.015)return command[1]>0?"left":"right";
        if(forward>.015)return command[0]>=0?forwardReference:"backward";
        if(Math.abs(command[2])>.02)return turnReference(command[2]);
        return "stand";
    }

    private static boolean isDedicatedTurn(String requested) {
        return requested.equals("turn_left")||requested.equals("turn_right")||requested.equals("turn");
    }

    private String turnReference(double yawRate) {
        String directional=yawRate>0?"turn_left":"turn_right";
        if(pack.hasReference(directional))return directional;
        if(pack.hasReference("turn")&&pack.reference("turn").nominalYawRate*yawRate>0)return "turn";
        // Preserve the previous stepping-turn path until a matching turn is packaged.
        return "walk";
    }

    private double[] referencePose(double futurePolicyFrames) {
        double[] pose=reference.sample(frame+futurePolicyFrames*reference.fps*POLICY_DT*rate,loop);
        double[] rawRotation=Arrays.copyOfRange(pose,3,7);
        double requestedHeading=heading;
        double referenceHeading=reference.initialHeading;
        if(!manual) {
            requestedHeading+=futurePolicyFrames*POLICY_DT*command[2];
            // Direction comes from actual joints of walk/backward/left/right,
            // while this anchor preserves the requested body heading and tilt.
            referenceHeading=G1Math.yaw(rawRotation);
        }
        double[] rotation=G1Math.multiply(G1Math.yawQuaternion(requestedHeading-referenceHeading),rawRotation);
        double alpha=Math.clamp((BLEND_FRAMES-transitionRemaining+futurePolicyFrames)/BLEND_FRAMES,0,1);
        if(alpha<1) {
            for(int i=0;i<29;i++)pose[7+i]=transitionQ[i]+alpha*(pose[7+i]-transitionQ[i]);
            rotation=G1Math.slerp(transitionRotation,rotation,alpha);
        }
        System.arraycopy(rotation,0,pose,3,4);
        return pose;
    }

    /** Mirrors the pinned Python/C++ G1 observation contract for deterministic parity tests. */
    void infer(double[] q,double[] dq,double[] quaternion,double[] gyro,double[][] future,double[][] velocity) {
        double[] item=new double[93];
        System.arraycopy(gyro,0,item,0,3);
        for(int j=0;j<29;j++) {
            int mj=pack.mjToLab[j];item[3+j]=q[mj]-pack.defaults[mj];item[32+j]=dq[mj];item[61+j]=lastAction[j];
        }
        System.arraycopy(G1Math.inverseRotate(quaternion,new double[]{0,0,-1}),0,item,90,3);
        history.addLast(item);if(history.size()>10)history.removeFirst();

        lastEncoder=new float[1762];
        for(int i=0;i<10;i++) {
            for(int j=0;j<29;j++) {
                lastEncoder[4+i*29+j]=(float)future[i][7+pack.mjToLab[j]];
                lastEncoder[294+i*29+j]=(float)velocity[i][pack.mjToLab[j]];
            }
            double[] orientation=G1Math.sixDimensions(G1Math.multiply(G1Math.conjugate(quaternion),Arrays.copyOfRange(future[i],3,7)));
            for(int j=0;j<6;j++)lastEncoder[601+i*6+j]=(float)orientation[j];
        }
        float[] token=G1Inference.sonic(pack).encode(lastEncoder);
        lastDecoder=new float[994];System.arraycopy(token,0,lastDecoder,0,64);
        double[][] rows=new double[10][];
        int missing=10-history.size();
        for(int i=0;i<missing;i++){rows[i]=new double[93];rows[i][92]=1;}
        int row=missing;for(double[] entry:history)rows[row++]=entry;
        int offset=64;
        for(int[] component:new int[][]{{0,3},{3,29},{32,29},{61,29},{90,3}})
            for(double[] entry:rows)for(int i=0;i<component[1];i++)lastDecoder[offset++]=(float)entry[component[0]+i];
        float[] action=G1Inference.sonic(pack).decode(lastDecoder);
        for(int i=0;i<29;i++){lastAction[i]=action[i];targets[i]=pack.defaults[i]+action[pack.labToMj[i]]*pack.scale[i];}
    }

    public NbtCompound save() {
        NbtCompound nbt=new NbtCompound();nbt.putString("reference",name);nbt.putBoolean("loop",loop);nbt.putBoolean("manual",manual);
        nbt.putString("forwardReference",forwardReference);
        nbt.putString("pausedName",pausedName);nbt.putDouble("pausedFrame",pausedFrame);
        nbt.putBoolean("suppressNextPause",suppressNextPause);
        nbt.putBoolean("headingInitialized",headingInitialized);nbt.putDouble("frame",frame);nbt.putDouble("heading",heading);nbt.putDouble("rate",rate);
        nbt.putInt("countdown",countdown);nbt.putInt("transitionRemaining",transitionRemaining);nbt.putLong("policySteps",policySteps);
        put(nbt,"command",command);put(nbt,"targets",targets);put(nbt,"lastAction",lastAction);
        if(transitionQ!=null){put(nbt,"transitionQ",transitionQ);put(nbt,"transitionRotation",transitionRotation);}
        NbtList entries=new NbtList();for(double[] entry:history){NbtCompound saved=new NbtCompound();put(saved,"values",entry);entries.add(saved);}nbt.put("history",entries);
        return nbt;
    }
    public void restore(NbtCompound nbt) {
        if(nbt.isEmpty())return;
        name=nbt.getString("reference");reference=pack.reference(name);loop=nbt.getBoolean("loop");manual=nbt.getBoolean("manual");
        forwardReference=nbt.contains("forwardReference")?nbt.getString("forwardReference"):"walk";
        pausedName=nbt.contains("pausedName")?nbt.getString("pausedName"):"";pausedFrame=nbt.getDouble("pausedFrame");
        suppressNextPause=nbt.getBoolean("suppressNextPause");
        headingInitialized=nbt.getBoolean("headingInitialized");frame=nbt.getDouble("frame");heading=nbt.getDouble("heading");rate=nbt.getDouble("rate");
        countdown=nbt.getInt("countdown");transitionRemaining=nbt.getInt("transitionRemaining");policySteps=nbt.getLong("policySteps");
        command=get(nbt,"command");targets=get(nbt,"targets");lastAction=get(nbt,"lastAction");
        if(nbt.contains("transitionQ")){transitionQ=get(nbt,"transitionQ");transitionRotation=get(nbt,"transitionRotation");}
        history.clear();NbtList entries=nbt.getList("history",10);for(int i=0;i<entries.size();i++)history.addLast(get(entries.getCompound(i),"values"));
    }
    private static void put(NbtCompound nbt,String key,double[] values) {nbt.putLongArray(key,Arrays.stream(values).mapToLong(Double::doubleToRawLongBits).toArray());}
    private static double[] get(NbtCompound nbt,String key) {return Arrays.stream(nbt.getLongArray(key)).mapToDouble(Double::longBitsToDouble).toArray();}
}
