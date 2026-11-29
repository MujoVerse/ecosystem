package dev.mujobots.remote;

import dev.mujobots.api.RobotObservation;
import dev.mujocraft.api.RobotModel;
import dev.mujocraft.physics.MjcfLayout;
import dev.mujocraft.physics.PhysicsBackend.JointType;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtList;
import java.util.Arrays;

/** Native samples are kept in pack order; no policy scaling or render interpolation. */
final class RemoteJointState {
    private RemoteJointState() {}

    static NbtCompound encode(RobotObservation observation,String[] names,RobotModel model,MjcfLayout layout) {
        NbtCompound sample=new NbtCompound();
        var state=observation.proprioception();
        var q=state.jointPositions();
        var dq=state.jointVelocities();
        if(names.length!=q.length||names.length!=dq.length||names.length==0||names.length>256)return sample;
        var joints=layout.joints(Arrays.stream(names).map(model::qualified).toArray(String[]::new));
        if(joints.stream().anyMatch(joint->joint.qposDimension()!=1||joint.qvelDimension()!=1))return sample;
        sample.putLong("step",observation.worldSubsteps());
        sample.putDouble("time",observation.nativeTime());
        sample.putDouble("upright",observation.upright());
        var gyro=state.bodyGyro();
        if(gyro.length==3){
            sample.putDouble("gyroX",gyro[0]);sample.putDouble("gyroY",gyro[1]);sample.putDouble("gyroZ",gyro[2]);
        }
        NbtList rows=new NbtList();
        for(int i=0;i<names.length;i++){
            NbtCompound row=new NbtCompound();
            row.putString("name",names[i]);row.putDouble("angle",q[i]);row.putDouble("velocity",dq[i]);
            row.putBoolean("linear",joints.get(i).type()==JointType.SLIDE);
            var range=layout.jointRange(joints.get(i).name());
            if(range!=null){row.putDouble("min",range.minimum());row.putDouble("max",range.maximum());}
            rows.add(row);
        }
        sample.put("rows",rows);
        return sample;
    }
}
