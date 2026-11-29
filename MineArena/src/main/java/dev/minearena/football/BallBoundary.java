package dev.minearena.football;

import net.minecraft.util.math.Vec3d;

/** First whole-ball crossing of the actual floor-line outer edges, including corner diagonals. */
public final class BallBoundary {
    public record Exit(boolean touchLine,double fraction,Vec3d point) {}
    private BallBoundary() {}
    public static Exit first(Vec3d previous,Vec3d current,Vec3d center,double length,double width,double lineWidth,double radius){
        if(previous==null)return null;
        double x=length/2+lineWidth/2+radius,z=width/2+lineWidth/2+radius;
        Exit result=null;
        for(int axis=0;axis<2;axis++)for(int sign:new int[]{-1,1}){
            double before=((axis==0?previous.x-center.x:previous.z-center.z))*sign;
            double after=((axis==0?current.x-center.x:current.z-center.z))*sign;
            double limit=axis==0?x:z;
            if(before<=limit&&after>limit&&after>before){double fraction=(limit-before)/(after-before);if(result==null||fraction<result.fraction())result=new Exit(axis==1,fraction,previous.lerp(current,fraction));}
        }
        return result;
    }
}
