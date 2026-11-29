package dev.minepilot.control;

/** Pure input and robot-frame navigation rules, separate from sessions and physics. */
public final class DriveMath {
    private DriveMath() {}
    public record Command(double vx,double vy,double yaw) {}
    public static double clamp(double value,double lo,double hi) {return Math.max(lo,Math.min(hi,value));}
    public static double wrap(double value) {return Math.atan2(Math.sin(value),Math.cos(value));}
    public static double bodyTurn(double headYaw) {return Math.copySign(Math.min(1.5,Math.max(0,Math.abs(headYaw)-.35)*3),headYaw);}
    public static Command manual(int keys,double headYaw) {
        double x=((keys&DrivePayload.FORWARD)!=0?1:0)-((keys&DrivePayload.BACK)!=0?1:0);
        double y=((keys&DrivePayload.LEFT)!=0?1:0)-((keys&DrivePayload.RIGHT)!=0?1:0);
        double norm=Math.max(1,Math.hypot(x,y));
        double speed=(keys&DrivePayload.SNEAK)!=0?.5:(keys&DrivePayload.SPRINT)!=0?3:1.5;
        return new Command(x/norm*speed,clamp(y/norm*speed,-1,1),bodyTurn(headYaw));
    }
    public static Command chase(double dx,double dz,double yaw,double speed) {
        double distance=Math.hypot(dx,dz);
        if(distance<.25) return new Command(0,0,0);
        double localX=Math.cos(yaw)*dx-Math.sin(yaw)*dz;
        double localY=-Math.sin(yaw)*dx-Math.cos(yaw)*dz;
        double angle=Math.atan2(localY,localX);
        double turn=clamp(angle*3,-1.5,1.5);
        double magnitude=Math.min(speed,Math.max(.15,(distance-.2)*1.5));
        // Turn toward far targets; the original policy supports lateral walking.
        double forward=magnitude*Math.max(0,Math.cos(angle));
        double lateral=clamp(magnitude*Math.sin(angle),-1,1);
        return new Command(forward,lateral,turn);
    }
}
