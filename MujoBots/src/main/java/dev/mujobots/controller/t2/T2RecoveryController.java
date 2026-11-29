package dev.mujobots.controller.t2;

import dev.mujobots.api.RobotRecoveryStatus;
import dev.mujobots.api.RobotRecoveryStatus.State;
import net.minecraft.nbt.NbtCompound;

/** Fall protection, explicit learned get-up and physically verified zero-WALK handoff. */
public final class T2RecoveryController {
    private static final double DT=.002;
    private final T2Pack pack;
    private final T2RecoveryPolicy policy;
    private State state=State.READY;
    private int fallenSteps,uprightSteps,countdown,verifyingSteps;
    private boolean requested,handoff;
    private long episodes,totalInferences;
    private long protectionSteps;
    private boolean controlStep;
    private String message="Upright";

    public T2RecoveryController(T2Pack pack){this.pack=pack;policy=new T2RecoveryPolicy(pack,pack.defaults);}
    public RobotRecoveryStatus status() {
        return new RobotRecoveryStatus(state,state==State.FALLEN||state==State.FAILED,state!=State.READY,
            policy.variant(),totalInferences,message);
    }
    public boolean request() {
        if(!status().available()||requested)return false;
        requested=true;message="Recovery requested; awaiting native controls";return true;
    }
    /** Runs at native cadence; no entity display position participates in fall detection. */
    public void observe(double[] quaternion,double[] gyro) {
        double w=quaternion[0],x=quaternion[1],y=quaternion[2],z=quaternion[3];
        double roll=Math.atan2(2*(w*x+y*z),1-2*(x*x+y*y));
        double pitch=Math.asin(Math.clamp(2*(w*y-z*x),-1,1));
        double tilt=Math.hypot(roll,pitch);
        boolean stable=tilt<.1&&Math.sqrt(gyro[0]*gyro[0]+gyro[1]*gyro[1]+gyro[2]*gyro[2])<.5;
        uprightSteps=stable?uprightSteps+1:0;
        if(state==State.PREPARING||state==State.RECOVERING||state==State.VERIFYING)return;
        if(tilt>1.3) {
            fallenSteps++;
            if(state==State.READY){state=State.FALLING;message="Protective damping";}
            if(fallenSteps*DT>.4&&state==State.FALLING){state=State.FALLEN;message="Fallen; recovery available";}
        } else {
            fallenSteps=0;
            if(uprightSteps*DT>.4&&state!=State.READY){state=State.READY;handoff=true;message="Physically upright";}
        }
    }
    /** Returns protection/get-up torques only while recovery owns the body. */
    public double[] substep(double[] positions,double[] velocities,double[] quaternion,double[] gyro) {
        controlStep = false;
        double[] gravity=gravity(quaternion);
        if(requested) {
            requested=false;policy.start(positions,gravity);episodes++;
            countdown=0;verifyingSteps=0;uprightSteps=0;state=State.PREPARING;message="Preparing "+policy.variant()+" get-up";
        }
        if(state==State.PREPARING||state==State.RECOVERING) {
            if(countdown==0) {
                controlStep = true;
                long before=policy.inferences();
                policy.tick(positions,velocities,gyro,gravity);
                totalInferences+=policy.inferences()-before;countdown=10;
                state=policy.preparing()?State.PREPARING:State.RECOVERING;
                message=state==State.PREPARING?"Preparing "+policy.variant()+" get-up":"Learned "+policy.variant()+" get-up";
                if(policy.finished()){state=State.VERIFYING;message="Checking physical upright stability";}
            }
            countdown--;
            return policy.torque(positions,velocities);
        }
        if(state==State.VERIFYING) {
            controlStep = protectionSteps++ % 10 == 0;
            verifyingSteps++;
            double[] torque=policy.torque(positions,velocities);
            if(uprightSteps*DT>=.4){state=State.READY;handoff=true;message="Recovery complete; zero-WALK handoff";}
            else if(verifyingSteps*DT>2){state=State.FAILED;message="Get-up ended without stable upright; retry available";}
            return torque;
        }
        double[] torque=new double[31];
        controlStep = protectionSteps++ % 10 == 0;
        for(int i=0;i<31;i++)torque[i]=-pack.kd[i]*velocities[i];
        return torque;
    }
    public boolean consumeHandoff(){boolean value=handoff;handoff=false;return value;}
    public long episodes(){return episodes;}
    public boolean controlStep(){return controlStep;}
    public double[] lastAction(){return state==State.RECOVERING?policy.jointOrderedAction():new double[0];}
    /** Match setup may reset the actor; this is never used by recovery. */
    public void reset(){state=State.READY;requested=handoff=false;fallenSteps=uprightSteps=countdown=verifyingSteps=0;message="Upright";}
    public NbtCompound save() {
        NbtCompound out=new NbtCompound();out.putString("state",state.name());
        out.putInt("fallenSteps",fallenSteps);out.putInt("uprightSteps",uprightSteps);out.putInt("countdown",countdown);
        out.putInt("verifyingSteps",verifyingSteps);out.putBoolean("requested",requested);out.putBoolean("handoff",handoff);
        out.putLong("episodes",episodes);out.putLong("inferences",totalInferences);out.putString("message",message);out.put("policy",policy.save());
        return out;
    }
    public void restore(NbtCompound in) {
        state=State.valueOf(in.getString("state"));fallenSteps=in.getInt("fallenSteps");uprightSteps=in.getInt("uprightSteps");
        countdown=in.getInt("countdown");verifyingSteps=in.getInt("verifyingSteps");requested=in.getBoolean("requested");handoff=in.getBoolean("handoff");
        episodes=in.getLong("episodes");totalInferences=in.getLong("inferences");message=in.getString("message");policy.restore(in.getCompound("policy"));
    }
    private static double[] gravity(double[] q) {
        return new double[]{-2*(q[1]*q[3]-q[0]*q[2]),-2*(q[2]*q[3]+q[0]*q[1]),-(1-2*(q[1]*q[1]+q[2]*q[2]))};
    }
}
