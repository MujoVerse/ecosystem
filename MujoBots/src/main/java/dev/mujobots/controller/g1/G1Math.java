package dev.mujobots.controller.g1;

/** Quaternion operations in MuJoCo's WXYZ convention, all in doubles. */
public final class G1Math {
    private G1Math() {}
    public static double yaw(double[] q) {return Math.atan2(2*(q[0]*q[3]+q[1]*q[2]),1-2*(q[2]*q[2]+q[3]*q[3]));}
    public static double[] yawQuaternion(double yaw) {return new double[]{Math.cos(yaw*.5),0,0,Math.sin(yaw*.5)};}
    public static double[] multiply(double[] a,double[] b) {
        return new double[]{a[0]*b[0]-a[1]*b[1]-a[2]*b[2]-a[3]*b[3],
            a[0]*b[1]+a[1]*b[0]+a[2]*b[3]-a[3]*b[2],
            a[0]*b[2]-a[1]*b[3]+a[2]*b[0]+a[3]*b[1],
            a[0]*b[3]+a[1]*b[2]-a[2]*b[1]+a[3]*b[0]};
    }
    public static double[] conjugate(double[] q) {return new double[]{q[0],-q[1],-q[2],-q[3]};}
    public static double[] inverseRotate(double[] q,double[] v) {
        double w=q[0],x=q[1],y=q[2],z=q[3];
        return new double[]{(1-2*(y*y+z*z))*v[0]+2*(x*y+w*z)*v[1]+2*(x*z-w*y)*v[2],
            2*(x*y-w*z)*v[0]+(1-2*(x*x+z*z))*v[1]+2*(y*z+w*x)*v[2],
            2*(x*z+w*y)*v[0]+2*(y*z-w*x)*v[1]+(1-2*(x*x+y*y))*v[2]};
    }
    /** First two matrix columns, flattened row-major as in SONIC's C++ gatherer. */
    public static double[] sixDimensions(double[] q) {
        double w=q[0],x=q[1],y=q[2],z=q[3];
        return new double[]{1-2*(y*y+z*z),2*(x*y-w*z),2*(x*y+w*z),1-2*(x*x+z*z),2*(x*z-w*y),2*(y*z+w*x)};
    }
    public static double[] slerp(double[] a,double[] b,double t) {
        double dot=0;for(int i=0;i<4;i++)dot+=a[i]*b[i];
        double sign=dot<0?-1:1;dot=Math.abs(dot);
        double[] result=new double[4];
        if(dot>.9995) for(int i=0;i<4;i++)result[i]=a[i]+t*(sign*b[i]-a[i]);
        else {double angle=Math.acos(Math.clamp(dot,-1,1)),denominator=Math.sin(angle);
            for(int i=0;i<4;i++)result[i]=(Math.sin((1-t)*angle)*a[i]+Math.sin(t*angle)*sign*b[i])/denominator;}
        double norm=0;for(double value:result)norm+=value*value;norm=Math.sqrt(norm);
        for(int i=0;i<4;i++)result[i]/=norm;
        return result;
    }
}
