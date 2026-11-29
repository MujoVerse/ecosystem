package dev.mujobots.controller.g1;

import com.google.gson.JsonObject;
import java.util.Arrays;

/** Raw source246 observations from native MuJoCo scene coordinates (WXYZ). */
public final class G1AmpObservation {
    private final double[][] axes;
    private final double[] headLocalPosition;
    private final int leftFoot,rightFoot,torso,leftHand,rightHand;

    public G1AmpObservation(JsonObject profile) {
        axes=profile.getAsJsonArray("jointAxes").asList().stream().map(row ->
            row.getAsJsonArray().asList().stream().mapToDouble(value -> value.getAsDouble()).toArray()).toArray(double[][]::new);
        headLocalPosition=profile.getAsJsonArray("headLocalPosition").asList().stream().mapToDouble(value -> value.getAsDouble()).toArray();
        String[] bodies=profile.getAsJsonArray("renderBodyNames").asList().stream().map(value -> value.getAsString()).toArray(String[]::new);
        leftFoot=index(bodies,"left_ankle_roll_link");rightFoot=index(bodies,"right_ankle_roll_link");torso=index(bodies,"torso_link");
        leftHand=index(bodies,"left_wrist_yaw_link");rightHand=index(bodies,"right_wrist_yaw_link");
    }

    /** root velocity is inertial-COM WORLD linearXYZ then WORLD angularXYZ. */
    public float[] build(double[] q,double[] dq,double[] root,double[] rootWorldComVelocity,double[] renderBodyPoses,
                         double[] ballPosition,double[] ballWorldVelocity,double floorZ,double[] worldDirection,double speed) {
        long phaseStart=dev.mujocraft.physics.PhysicsTimings.start();
        try {
        float[] result=new float[246];double[] rotation=Arrays.copyOfRange(root,3,7);
        double heading=G1Math.yaw(rotation),cos=Math.cos(heading),sin=Math.sin(heading);
        result[0]=(float)(root[2]-floorZ);
        six(result,1,G1Math.multiply(G1Math.yawQuaternion(-heading),rotation));
        headingVector(result,7,rootWorldComVelocity,0,cos,sin);
        headingVector(result,10,rootWorldComVelocity,3,cos,sin);
        int offset=13;
        for(int slot=0;slot<30;slot++) {
            if(slot==15)six(result,offset,new double[]{1,0,0,0});
            else {
                int joint=slot<15?slot:slot-1;double half=q[joint]*.5,scale=Math.sin(half);
                six(result,offset,new double[]{Math.cos(half),axes[joint][0]*scale,axes[joint][1]*scale,axes[joint][2]*scale});
            }
            offset+=6;
        }
        for(int i=0;i<29;i++)result[193+i]=(float)dq[i];
        keyPosition(result,222,leftFoot,renderBodyPoses,root,cos,sin);
        keyPosition(result,225,rightFoot,renderBodyPoses,root,cos,sin);
        // Renderer poses contain pelvis and omit the fixed head. Source FK's head
        // is torso + Rtorso*[.015,0,.43]; subtract scene positions before casting.
        int at=torso*7;double[] torsoRotation=Arrays.copyOfRange(renderBodyPoses,at+3,at+7);
        double[] headOffset=G1Math.inverseRotate(G1Math.conjugate(torsoRotation),headLocalPosition);
        double[] headRelative={renderBodyPoses[at]-root[0]+headOffset[0],renderBodyPoses[at+1]-root[1]+headOffset[1],renderBodyPoses[at+2]-root[2]+headOffset[2]};
        headingVector(result,228,headRelative,0,cos,sin);
        keyPosition(result,231,leftHand,renderBodyPoses,root,cos,sin);
        keyPosition(result,234,rightHand,renderBodyPoses,root,cos,sin);
        double[] ballRelative={ballPosition[0]-root[0],ballPosition[1]-root[1],ballPosition[2]-root[2]};
        headingVector(result,237,ballRelative,0,cos,sin);
        headingVector(result,240,ballWorldVelocity,0,cos,sin);
        result[243]=(float)(cos*worldDirection[0]+sin*worldDirection[1]);
        result[244]=(float)(-sin*worldDirection[0]+cos*worldDirection[1]);result[245]=(float)speed;
        return result;
    
        } finally { dev.mujocraft.physics.PhysicsTimings.finish(dev.mujocraft.physics.PhysicsTimings.OBSERVATION,phaseStart); }
    }

    private static int index(String[] names,String requested) {
        for(int i=0;i<names.length;i++)if(names[i].equals(requested))return i;
        throw new IllegalArgumentException("AMP observation body missing: "+requested);
    }
    private static void keyPosition(float[] result,int offset,int body,double[] poses,double[] root,double cos,double sin) {
        int at=body*7;double[] relative={poses[at]-root[0],poses[at+1]-root[1],poses[at+2]-root[2]};
        headingVector(result,offset,relative,0,cos,sin);
    }
    private static void headingVector(float[] result,int offset,double[] vector,int at,double cos,double sin) {
        result[offset]=(float)(cos*vector[at]+sin*vector[at+1]);
        result[offset+1]=(float)(-sin*vector[at]+cos*vector[at+1]);result[offset+2]=(float)vector[at+2];
    }
    /** Source quat_to_tan_norm concatenates Rx then Rz, unlike SONIC's XY gather. */
    private static void six(float[] result,int offset,double[] q) {
        double w=q[0],x=q[1],y=q[2],z=q[3];
        double[] values={1-2*(y*y+z*z),2*(x*y+w*z),2*(x*z-w*y),2*(x*z+w*y),2*(y*z-w*x),1-2*(x*x+y*y)};
        for(int i=0;i<6;i++)result[offset+i]=(float)values[i];
    }
}
