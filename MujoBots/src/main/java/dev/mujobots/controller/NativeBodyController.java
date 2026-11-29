package dev.mujobots.controller;

import dev.mujobots.api.*;
import dev.mujobots.entity.RobotEntity;
import dev.mujobots.render.*;
import dev.mujocraft.api.RobotModel;
import dev.mujocraft.physics.*;
import dev.mujocraft.world.PhysicsWorld;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.*;
import java.util.*;

/** Shared native-body host; inference, PD and handoffs remain in controller kinds. */
public abstract class NativeBodyController extends AbstractRobotController {
    protected RobotModel model;
    protected String[] jointNames, bodyNames;
    protected byte[] savedNative = new byte[0];
    protected double[] rootState;
    protected long physicsSteps;
    protected float spawnYaw;
    protected final PoseSynchronizer poses = new PoseSynchronizer();
    protected Box bounds;

    protected NativeBodyController(RobotEntity entity, RobotDefinition definition, double height) {
        super(entity, definition);
        rootState = new double[]{0,0,height,1,0,0,0,0,0,0,0,0,0};
    }
    protected abstract String[] localBodies();
    @Override public UUID physicsId() { return getUuid(); }
    @Override public long physicsSteps() { return physicsSteps; }
    @Override public double[] rootState() { return rootState.clone(); }
    @Override public byte[] nativeSnapshot() { return savedNative.clone(); }
    @Override public double uprightCosine() { return 1-2*(rootState[4]*rootState[4]+rootState[5]*rootState[5]); }
    @Override public int bodyIndex(String name) { return Arrays.asList(localBodies()).indexOf(name); }
    @Override public List<PhysicsPoseFrame> renderFrames() { return poses.frames(); }
    @Override public PoseTimeline.Sample renderSample(float delta) { return poses.sample(getWorld(),getUuid(),delta); }
    @Override public void acceptPoses(NbtCompound batch) { if(batch!=null)poses.accept(getWorld(),getUuid(),batch); }

    protected PhysicsPoseFrame captureFrame(double[] root,double[] nativePoses,Vec3d anchor,long step) {
        double[] position=Frames.toMinecraft(root[0],root[1],root[2]);
        float[] links=new float[nativePoses.length];
        for(int offset=0;offset<links.length;offset+=7) {
            double[] relative=Frames.toMinecraft(nativePoses[offset]-root[0],nativePoses[offset+1]-root[1],nativePoses[offset+2]-root[2]);
            double[] rotation=Frames.quaternionToMinecraft(nativePoses[offset+3],nativePoses[offset+4],nativePoses[offset+5],nativePoses[offset+6]);
            for(int j=0;j<3;j++)links[offset+j]=(float)relative[j];
            for(int j=0;j<4;j++)links[offset+3+j]=(float)rotation[j];
        }
        return new PhysicsPoseFrame(step,position[0]+anchor.x,position[1]+anchor.y,position[2]+anchor.z,links);
    }
    /** Keep terrain bounds in native double precision, independently of render packing. */
    protected long finishBodyTick(PhysicsBackend physics,Vec3d anchor,double margin) {
        rootState=physics.state(model.qualified(rootBody()));
        long step=PhysicsWorld.get((ServerWorld)getWorld()).substeps();
        double[] nativePoses=physics.bodyPoses(bodyNames);
        PhysicsPoseFrame frame=captureFrame(rootState,nativePoses,anchor,step);
        poses.capture(frame);
        setPosition(frame.rootX(),frame.rootY(),frame.rootZ());
        Box next=null;
        for(int i=0;i<localBodies().length;i++) {
            int offset=i*7;
            double[] position=Frames.toMinecraft(nativePoses[offset]-rootState[0],nativePoses[offset+1]-rootState[1],nativePoses[offset+2]-rootState[2]);
            Box piece=new Box(getX()+position[0]-margin,getY()+position[1]-margin,getZ()+position[2]-margin,
                              getX()+position[0]+margin,getY()+position[1]+margin,getZ()+position[2]+margin);
            next=next==null?piece:next.union(piece);
        }
        bounds=next;setBoundingBox(physicsBounds());
        NbtCompound batch=poses.batch(step,getWorld().getTime());
        decoratePoses(batch);
        if(publishBodyPoses())publishPoses(PoseSynchronizer.encode(batch));
        savedNative=physics.snapshot(model.prefix());
        return step;
    }
    protected void decoratePoses(NbtCompound batch) {}
    protected boolean publishBodyPoses() { return true; }
    protected RobotObservation observeBody(double[] root,Vec3d anchor,long step,double time,
            double headYaw,double headPitch,double yawRate,RobotProprioception proprioception) {
        double yaw=Math.atan2(2*(root[3]*root[6]+root[4]*root[5]),1-2*(root[5]*root[5]+root[6]*root[6]));
        double[] pos=Frames.toMinecraft(root[0],root[1],root[2]);
        return new RobotObservation(getUuid(),new Vec3d(pos[0]+anchor.x,pos[1]+anchor.y,pos[2]+anchor.z),yaw,
            Math.cos(yaw)*root[7]+Math.sin(yaw)*root[8],-Math.sin(yaw)*root[7]+Math.cos(yaw)*root[8],
            1-2*(root[4]*root[4]+root[5]*root[5]),physicsSteps,step,time,headYaw,headPitch,yawRate,recoveryStatus(),proprioception);
    }
    protected void saveBody(NbtCompound nbt) {
        nbt.putBoolean("externalControlled",controlSource()!=null);
        nbt.putByteArray("native",savedNative);nbt.putLong("physicsSteps",physicsSteps);
        nbt.putFloat("spawnYaw",spawnYaw);nbt.putString("poses",poseData());
    }
    protected void restoreBody(NbtCompound nbt) {
        model=null;bounds=null;savedNative=nbt.getByteArray("native");
        physicsSteps=nbt.getLong("physicsSteps");spawnYaw=nbt.getFloat("spawnYaw");
        if(nbt.contains("poses",net.minecraft.nbt.NbtElement.STRING_TYPE))publishPoses(nbt.getString("poses"));
        else if(nbt.contains("poses",net.minecraft.nbt.NbtElement.COMPOUND_TYPE))
            publishPoses(PoseSynchronizer.encode(nbt.getCompound("poses")));
    }
    @Override public void applyImpulse(Vec3d impulse,Vec3d worldPoint) {
        if(getWorld() instanceof ServerWorld world)PhysicsWorld.get(world).impulseAt(model().qualified(rootBody()),impulse,worldPoint);
    }
}
