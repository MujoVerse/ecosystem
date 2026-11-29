package dev.mujobots.football;

/** Exact Arena external horizontal-force contract, including its float32 arithmetic. */
public final class ArenaBallResistance {
    public static final double MASS_COEFFICIENT=.45, MU0=.001, GRAVITY=9.81, K=.5, EPS=.05, EXPONENT=.43, MIN_SPEED=1e-4;
    private ArenaBallResistance() {}
    /** MuJoCo world XYZ velocity -> world force XYZ, in N; vertical force and all torques are zero. */
    public static double[] force(double vxRaw, double vyRaw) {
        float vx=(float)vxRaw,vy=(float)vyRaw;
        float speed=(float)Math.sqrt(vx*vx+vy*vy);
        if ((double)speed<=MIN_SPEED) return new double[6];
        double a=MU0*GRAVITY+K/Math.pow((double)speed+EPS,EXPONENT);
        float scale=(float)(-MASS_COEFFICIENT*a);
        return new double[]{(scale*vx)/speed,(scale*vy)/speed,0,0,0,0};
    }
}
