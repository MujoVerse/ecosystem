package dev.mujobots.api;

/** Same-step native sensor snapshot. Joints use the installed pack's declared order. */
public record RobotProprioception(double[] bodyGyro,double[] projectedGravity,
    double[] jointPositions,double[] jointVelocities,double[] previousWalkCommand) {
    public RobotProprioception {
        bodyGyro=bodyGyro.clone();projectedGravity=projectedGravity.clone();
        jointPositions=jointPositions.clone();jointVelocities=jointVelocities.clone();
        previousWalkCommand=previousWalkCommand.clone();
    }
    @Override public double[] bodyGyro(){return bodyGyro.clone();}
    @Override public double[] projectedGravity(){return projectedGravity.clone();}
    @Override public double[] jointPositions(){return jointPositions.clone();}
    @Override public double[] jointVelocities(){return jointVelocities.clone();}
    @Override public double[] previousWalkCommand(){return previousWalkCommand.clone();}
}
