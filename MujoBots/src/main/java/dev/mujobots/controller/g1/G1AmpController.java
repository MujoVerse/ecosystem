package dev.mujobots.controller.g1;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.nbt.NbtCompound;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Source AMP absolute targets at30Hz, source PD/effort at500Hz, no root writes. */
public final class G1AmpController {
    public static final int PHYSICS_HZ=500;
    public static final double PHYSICS_DT=.002;
    private final Path bundle;
    private final JsonObject profile;
    private final G1Inference.Amp actor;
    private final G1AmpObservation observer;
    private final double[] kp,kd,effort,initialJointPositions,initialRootQuaternion;
    private final String[] joints,bodies;
    private final int policyHz;
    private double[] targets;
    private float[] lastObservation=new float[246];
    private long physicsSteps,nextInferenceNumerator,inferenceSteps;
    private boolean forceInference=true;

    public G1AmpController(Path bundle) {
        this.bundle=bundle.toAbsolutePath().normalize();
        try{profile=JsonParser.parseString(Files.readString(this.bundle.resolve("profile.json"))).getAsJsonObject();}
        catch(IOException error){throw new IllegalStateException("Cannot read G1 controller profile "+bundle,error);}
        kp=doubles("kp");kd=doubles("kd");effort=doubles("effort");initialJointPositions=doubles("initialJointPositions");initialRootQuaternion=doubles("initialRootQuaternion");
        joints=strings("joints");bodies=strings("renderBodyNames");policyHz=profile.get("policyHz").getAsInt();
        targets=initialJointPositions.clone();observer=new G1AmpObservation(profile);actor=G1Inference.amp(this.bundle.resolve("actor.onnx"));
    }
    public Path modelPath(){return bundle.resolve("model.xml");}
    public String[] jointNames(){return joints.clone();}
    public String[] bodyNames(){return bodies.clone();}
    public double initialRootHeight(){return profile.get("initialRootHeight").getAsDouble();}
    public double[] initialJointPositions(){return initialJointPositions.clone();}
    public double[] initialRootQuaternion(){return initialRootQuaternion.clone();}
    public long inferenceSteps(){return inferenceSteps;}
    public double[] targets(){return targets.clone();}
    public float[] lastObservation(){return lastObservation.clone();}
    public void forceNextInference(){forceInference=true;}

    /** All positions/vectors are MuJoCo scene coordinates. Target direction is world unit XY. */
    public double[] substep(double[] q,double[] dq,double[] root,double[] rootWorldComVelocity,double[] renderBodyPoses,
                            double[] ballPosition,double[] ballWorldVelocity,double floorZ,double[] worldTargetDirection,double targetSpeed) {
        long now=physicsSteps*policyHz;
        if(forceInference)nextInferenceNumerator=now;
        if(now>=nextInferenceNumerator) {
            lastObservation=observer.build(q,dq,root,rootWorldComVelocity,renderBodyPoses,ballPosition,ballWorldVelocity,floorZ,worldTargetDirection,targetSpeed);
            float[] predicted=actor.targets(lastObservation);for(int i=0;i<29;i++)targets[i]=predicted[i];
            inferenceSteps++;nextInferenceNumerator+=PHYSICS_HZ;forceInference=false;
        }
        physicsSteps++;
        double[] torque=new double[29];
        for(int i=0;i<29;i++)torque[i]=Math.clamp(kp[i]*(targets[i]-q[i])-kd[i]*dq[i],-effort[i],effort[i]);
        return torque;
    }

    public NbtCompound save() {
        NbtCompound state=new NbtCompound();state.putLong("physicsSteps",physicsSteps);state.putLong("nextInferenceNumerator",nextInferenceNumerator);
        state.putLong("inferenceSteps",inferenceSteps);state.putBoolean("forceInference",forceInference);
        state.putLongArray("targets",Arrays.stream(targets).mapToLong(Double::doubleToRawLongBits).toArray());return state;
    }
    public void restore(NbtCompound state) {
        if(state.isEmpty())return;
        physicsSteps=state.getLong("physicsSteps");nextInferenceNumerator=state.getLong("nextInferenceNumerator");inferenceSteps=state.getLong("inferenceSteps");forceInference=state.getBoolean("forceInference");
        targets=Arrays.stream(state.getLongArray("targets")).mapToDouble(Double::longBitsToDouble).toArray();
    }
    private double[] doubles(String key){return profile.getAsJsonArray(key).asList().stream().mapToDouble(value -> value.getAsDouble()).toArray();}
    private String[] strings(String key){return profile.getAsJsonArray(key).asList().stream().map(value -> value.getAsString()).toArray(String[]::new);}
}
