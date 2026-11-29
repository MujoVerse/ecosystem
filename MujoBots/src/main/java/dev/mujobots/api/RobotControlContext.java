package dev.mujobots.api;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
/** A single native step's immutable observation and semantic command sinks. */
public final class RobotControlContext {
    @FunctionalInterface public interface Shoot {void apply(UUID ball,double heading,double speed);}
    private final RobotObservation observation;
    private final Function<UUID,BallObservation> balls;
    private final Consumer<double[]> walk,head;
    private final Shoot shoot;
    private final Runnable recovery;
    private final Function<FootballRequest,Boolean> football;
    public RobotControlContext(RobotObservation observation,Function<UUID,BallObservation> balls,Consumer<double[]> walk,Consumer<double[]> head,Shoot shoot) {
        this(observation,balls,walk,head,shoot,()->{});
    }
    public RobotControlContext(RobotObservation observation,Function<UUID,BallObservation> balls,Consumer<double[]> walk,Consumer<double[]> head,Shoot shoot,Runnable recovery) {
        this(observation,balls,walk,head,shoot,recovery,request->{
            if(request.action()!=FootballAction.SHOOT)return false;
            shoot.apply(request.ball(),request.worldHeading(),request.speed());return true;
        });
    }
    public RobotControlContext(RobotObservation observation,Function<UUID,BallObservation> balls,Consumer<double[]> walk,Consumer<double[]> head,Shoot shoot,Runnable recovery,Function<FootballRequest,Boolean> football) {
        this.observation=observation;this.balls=balls;this.walk=walk;this.head=head;this.shoot=shoot;
        this.recovery=recovery;
        this.football=football;
    }
    public RobotObservation observation() {return observation;}
    public BallObservation ball(UUID id) {return balls.apply(id);}
    public void walk(double forward,double lateral,double yawRate) {walk.accept(new double[]{forward,lateral,yawRate});}
    public void head(double yaw,double pitch) {head.accept(new double[]{yaw,pitch});}
    public void shoot(UUID ball,double worldHeading,double targetSpeed) {shoot.apply(ball,worldHeading,targetSpeed);}
    public void recover() {recovery.run();}
    public boolean football(FootballRequest request) {return football.apply(request);}
}
