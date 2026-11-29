package dev.mujobots.api;
/** Supported semantic command envelope of this robot package. */
public record RobotCapabilities(double minimumForward,double maximumForward,double maximumLateral,double maximumYawRate,
                                double minimumHeadYaw,double maximumHeadYaw,double minimumHeadPitch,double maximumHeadPitch,
                                boolean shooting,double minimumShotSpeed,double maximumShotSpeed,
                                boolean recovery,boolean dribble) {
    public RobotCapabilities(double minimumForward,double maximumForward,double maximumLateral,double maximumYawRate,
            double minimumHeadYaw,double maximumHeadYaw,double minimumHeadPitch,double maximumHeadPitch,
            boolean shooting,double minimumShotSpeed,double maximumShotSpeed) {
        this(minimumForward,maximumForward,maximumLateral,maximumYawRate,minimumHeadYaw,maximumHeadYaw,minimumHeadPitch,maximumHeadPitch,
            shooting,minimumShotSpeed,maximumShotSpeed,false,false);
    }
    public static final RobotCapabilities NONE = new RobotCapabilities(0,0,0,0,0,0,0,0,false,0,0);
    public boolean walking() { return maximumForward > 0 || minimumForward < 0 || maximumLateral > 0 || maximumYawRate > 0; }
    public RobotCapabilities withFootball(FootballCapabilities football) {
        var speed = football.actions().get(FootballAction.SHOOT);
        return new RobotCapabilities(minimumForward,maximumForward,maximumLateral,maximumYawRate,
            minimumHeadYaw,maximumHeadYaw,minimumHeadPitch,maximumHeadPitch,speed!=null,
            speed==null?0:speed.minimum(),speed==null?0:speed.maximum(),recovery,dribble);
    }
}
