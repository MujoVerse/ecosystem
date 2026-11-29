package dev.mujobots.remote;

import net.minecraft.util.math.Vec3d;

/** Pinhole depth image in mount axes: +X forward, +Y up, +Z right. */
public final class RemoteDepthProjection {
    public static final int WIDTH=41,HEIGHT=31,HORIZONTAL_FOV=75;
    public static final double NEAR=.08,FAR=12;
    private static final double HALF_WIDTH=Math.tan(Math.toRadians(HORIZONTAL_FOV*.5));

    private RemoteDepthProjection() {}

    public static Vec3d ray(int column,int row) {
        return new Vec3d(1,(HEIGHT-1-2*row)*HALF_WIDTH/WIDTH,(2*column+1-WIDTH)*HALF_WIDTH/WIDTH);
    }

    /** Camera-axis distance, not slant range. A zero code means no return. */
    public static int encode(double depth) {
        if(!Double.isFinite(depth)||depth<NEAR-1e-6||depth>FAR+1e-6)return 0;
        return 1+(int)Math.round(254*Math.clamp((depth-NEAR)/(FAR-NEAR),0,1));
    }

    public static double metres(int code) {
        return NEAR+(code-1)*(FAR-NEAR)/254;
    }
}
