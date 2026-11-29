package dev.minearena.football;

import dev.mujobots.api.InterruptibleRobotControlSource;
import dev.mujobots.api.RobotControlContext;
import net.minecraft.util.math.Vec3d;

/** Minimal scene-coordinate opponent. Uses real WALK/SHOOT (WALK-only dribbling when SHOOT is absent); its truth input is explicit in the HUD/docs. */
final class FootballPlayerSource implements InterruptibleRobotControlSource {
    private final FootballMatch match;
    private final FootballMatch.Player player;
    private final boolean shooting;
    /** @param shooting the robot's {@code capabilities().shooting()}; without SHOOT the player dribbles with WALK. */
    FootballPlayerSource(FootballMatch match,FootballMatch.Player player,boolean shooting){this.match=match;this.player=player;this.shooting=shooting;}
    @Override public void beforeStep(RobotControlContext context){
        var state=match.robotState();var observation=context.observation();
        if(observation.recovery().ownsBody()){context.walk(0,0,0);return;}
        if(!match.motionAllowed(player.robot)){context.walk(0,0,0);return;}
        boolean attacksRight=state.teams().getFirst().number()==player.team;
        double direction=attacksRight?1:-1;
        Vec3d center=match.field().centerTop(),at=observation.rootPosition();
        if(state.state()==1&&state.setPlay()==3){context.walk(0,0,0);return;}
        if(state.state()==1){
            Vec3d formation=center.add(direction*(-2-(player.number-1)*1.3),0,(player.number%2==0?1:-1)*Math.min(3,player.number*.7));
            walkTo(context,formation,observation.yaw(),.7);return;
        }
        if((state.phase()==1||state.setPlay()==3)&&player.team!=state.kickingTeam()){context.walk(0,0,0);return;}
        var ball=context.ball(match.ballId());if(ball==null){context.walk(0,0,0);return;}
        // The 1v1 demo keeps one attacker. A real 5v5 scene gives every
        // player a lane while crossing the field, then converges each lane
        // before SHOOT so all ten bodies can make native contact.
        if(!match.allPlayersPlay()&&player.number!=match.attacker(player.team)){context.walk(0,0,0);return;}
        double heading=attacksRight?0:Math.PI;
        double distance=Math.hypot(ball.position().x-at.x,ball.position().z-at.z);
        if(distance<.75){
            if(shooting){context.shoot(match.ballId(),heading,6);return;}
            // Without shooting capability, dribble toward the goal with walking contacts.
            double error=Math.atan2(Math.sin(heading-observation.yaw()),Math.cos(heading-observation.yaw()));
            context.walk(Math.abs(error)>.65?.2:.8,0,Math.clamp(error*1.6,-1,1));return;
        }
        Vec3d target=ballTarget(ball.position(),at,direction,player.number);
        walkTo(context,target,observation.yaw(),match.allPlayersPlay() ? .9 : 1.2);
    }
    /**
     * Keep the five players spread while they cross the field, then converge
     * on the same contact point. A fixed lane offset leaves the outer four
     * players more than the SHOOT contact radius from the ball forever.
     */
    static Vec3d ballTarget(Vec3d ball,Vec3d robot,double direction,int number){
        double lane=(number-3)*1.05;
        double distance=Math.hypot(ball.x-robot.x,ball.z-robot.z);
        double contactLane=Math.copySign(Math.min(Math.abs(lane),Math.max(0,distance-.75)),lane);
        return ball.add(-direction*.4,0,contactLane);
    }
    private static void walkTo(RobotControlContext context,Vec3d target,double yaw,double speed){
        Vec3d delta=target.subtract(context.observation().rootPosition());double distance=Math.hypot(delta.x,delta.z);
        if(distance<.18){context.walk(0,0,0);return;}
        double desired=Math.atan2(-delta.z,delta.x),error=Math.atan2(Math.sin(desired-yaw),Math.cos(desired-yaw));
        double forward=Math.abs(error)>.65?.12:Math.min(speed,distance*.8);
        context.walk(forward,0,Math.clamp(error*1.6,-1,1));
    }
}
