package dev.mujobots.controller.policy;

import dev.mujobots.api.RobotRecoveryStatus;
import dev.mujobots.api.RobotRecoveryStatus.State;
import net.minecraft.nbt.NbtCompound;
import static dev.mujobots.controller.policy.PolicySpec.check;

/** Fall protection and torque-only get-up; WALK resumes only after physical verification. */
public final class BoosterRecoveryController {
    private final BoosterRecoveryPolicy policy;
    private State state=State.READY;
    private int fallenSteps,uprightSteps,verifySteps;
    private boolean requested,handoff,controlStep;
    private long inferences,protectionSteps;
    private String message="Upright";
    public BoosterRecoveryController(BoosterRecoveryPolicy policy){this.policy=policy;}
    public RobotRecoveryStatus status() {
        return new RobotRecoveryStatus(state,state==State.FALLEN||state==State.FAILED,state!=State.READY,policy.variant(),inferences,message);
    }
    public boolean request() {
        if(!status().available()||requested)return false;
        requested=true;message="Recovery requested";return true;
    }
    public void observe(double[] quaternion,double[] gyro) {
        double upright=-BoosterRecoveryPolicy.gravity(quaternion)[2],speed=0;
        for(double v:gyro){check(Double.isFinite(v),"recovery finite gyro");speed+=v*v;}
        uprightSteps=upright>.95&&speed<.25?uprightSteps+1:0;
        if(state==State.PREPARING||state==State.RECOVERING||state==State.VERIFYING)return;
        if(upright<.27) {
            fallenSteps++;
            if(state==State.READY){state=State.FALLING;message="Protective damping";}
            if(fallenSteps>=200&&state==State.FALLING){state=State.FALLEN;message="Fallen; recovery available";}
        } else {
            fallenSteps=0;
            if(uprightSteps>=200&&state!=State.READY){state=State.READY;requested=false;handoff=true;message="Physically upright";}
        }
    }
    public double[] substep(double[] q,double[] dq,double[] quaternion,double[] gyro) {
        controlStep=false;
        if(requested) {
            requested=false;policy.start(q,quaternion);uprightSteps=verifySteps=0;state=State.PREPARING;
        }
        if(state==State.PREPARING||state==State.RECOVERING||state==State.VERIFYING) {
            long before=policy.inferences();
            double[] torque=policy.substep(q,dq,quaternion,gyro);
            inferences+=policy.inferences()-before;controlStep=policy.controlStep();
            if(state!=State.VERIFYING) {
                state=policy.finished()?State.VERIFYING:policy.preparing()?State.PREPARING:State.RECOVERING;
                message=state==State.VERIFYING?"Checking physical upright stability":"Learned "+policy.variant()+" get-up";
            }
            if(state==State.VERIFYING) {
                verifySteps++;
                if(uprightSteps>=250){state=State.READY;handoff=true;message="Recovery complete; zero-WALK handoff";}
                else if(verifySteps>1500){state=State.FAILED;message="Get-up ended without stable upright; retry available";}
            }
            return torque;
        }
        controlStep=protectionSteps++%10==0;
        double[] torque=new double[policy.n];
        for(int i=0;i<torque.length;i++)torque[i]=Math.clamp(-policy.kd[i]*dq[i],-policy.effort[i],policy.effort[i]);
        return torque;
    }
    public boolean consumeHandoff(){boolean value=handoff;handoff=false;return value;}
    public boolean controlStep(){return controlStep;}
    public double[] lastAction(){return policy.lastAction();}
    public void reset(){state=State.READY;requested=handoff=false;fallenSteps=uprightSteps=verifySteps=0;message="Upright";}
    public void fail(String reason){state=State.FAILED;requested=false;message=reason;}
    public NbtCompound save() {
        var out=new NbtCompound();out.putString("state",state.name());out.putString("message",message);
        out.putInt("fallenSteps",fallenSteps);out.putInt("uprightSteps",uprightSteps);out.putInt("verifySteps",verifySteps);
        out.putBoolean("requested",requested);out.putBoolean("handoff",handoff);out.putLong("inferences",inferences);
        out.putLong("protectionSteps",protectionSteps);out.put("policy",policy.save());return out;
    }
    public void restore(NbtCompound in) {
        State next=State.valueOf(in.getString("state"));
        int fallen=in.getInt("fallenSteps"),upright=in.getInt("uprightSteps"),verify=in.getInt("verifySteps");
        long steps=in.getLong("inferences"),protection=in.getLong("protectionSteps");
        check(fallen>=0&&upright>=0&&verify>=0&&verify<=1501&&steps>=0&&protection>=0,"saved recovery counters");
        check(!in.getBoolean("requested")||next==State.FALLEN||next==State.FAILED,"saved recovery request");
        policy.restore(in.getCompound("policy"));state=next;fallenSteps=fallen;uprightSteps=upright;verifySteps=verify;
        inferences=steps;protectionSteps=protection;message=in.getString("message");
        requested=in.getBoolean("requested");handoff=in.getBoolean("handoff");
    }
}
