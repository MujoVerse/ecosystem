package dev.minearena.football;

import dev.minearena.arena.ArenaLayout;
import dev.minearena.arena.ArenaScene;
import dev.minearena.gc.GameControlPacket;
import dev.minearena.gc.OfficialGameController;
import dev.mujocraft.world.PhysicsWorld;
import dev.mujobots.MujoBots;
import dev.mujobots.api.ControllableRobot;
import dev.mujobots.api.PhysicalRobot;
import dev.mujobots.api.RefereeResettable;
import dev.mujobots.api.RobotAppearance;
import dev.mujobots.api.RobotRegistry;
import dev.mujobots.api.RobotControllerKinds;
import dev.mujobots.entity.FootballBallEntity;
import dev.mujobots.entity.RobotEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtList;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Football scene adapter: geometry/contact events in, official GC decisions out. */
public final class FootballMatch implements AutoCloseable {
    public static final int HOME=1,AWAY=2;
    public enum Slot {
        BUILTIN, CHAMPION, PLAYER;
        public static Slot parse(String name) {
            try{return valueOf(name.toUpperCase(java.util.Locale.ROOT));}
            catch(IllegalArgumentException e){throw failure("message.minearena.match.invalid_slot",name);}
        }
    }
    public static final class Player {
        public final UUID robot;public final int team,number;public int color;public Slot slot=Slot.BUILTIN;
        public long touches,falls,fallenSteps,pickups;
        private long consecutiveFallenSteps;
        private boolean touching,fallen,recoveryRequested,pickupPending;
        private int lastPenalty;
        public Player(UUID robot,int team,int number,int color){this.robot=robot;this.team=team;this.number=number;this.color=color;}
    }
    private final ArenaLayout field;
    private final UUID ball;
    private final List<Player> players;
    private final OfficialGameController gc;
    private String robotId;
    private boolean showcase,waiting;
    private long stageStarted=-1,refereeSequence;
    private int previousShowcaseState=-1;
    private AutoCloseable contactListener;
    private record ContactCandidate(Player player,List<String> feet) {}
    private List<ContactCandidate> contactCandidates=List.of();
    private UUID lastNativeTouch,lastRootTouch;
    private double lastRootTouchTime=-1;
    private net.minecraft.entity.boss.ServerBossBar clock;
    private net.minecraft.scoreboard.ScoreboardObjective scoreboard;
    private ServerWorld displayWorld;
    private net.minecraft.scoreboard.ScoreboardObjective previousSidebar;
    private static final java.util.Map<net.minecraft.server.MinecraftServer,FootballMatch> SIDEBAR_OWNER=new java.util.WeakHashMap<>();
    private GameControlPacket state,robotState;
    private long previousStep;
    private Vec3d previousBall;
    private boolean ballOut;
    private boolean pendingTouchLine;
    private Vec3d pendingExitPoint;
    private int pendingRestartSide=-1,pendingSetPlay;
    private Vec3d restartPoint;
    // HSL PenaltyCall::RequestForPickUp=5 maps to v19 Penalty::PickedUp=6.
    private static final int PICK_UP_CALL=5,PICKED_UP=6;
    private static final long PICKUP_AFTER_STEPS=2500,RECOVERY_GRACE_STEPS=7500;
    private Text refereeAnnouncement;
    private long announcementUntil;
    private int pendingRefereeSetup;
    private ServerWorld ticketWorld;
    private boolean ticketsHeld;
    private static final net.minecraft.server.world.ChunkTicketType<UUID> TICKET=net.minecraft.server.world.ChunkTicketType.create("minearena_match",java.util.Comparator.<UUID>naturalOrder());
    private String notice="INITIAL: select READY to enter the pitch";
    private FootballMatch(ArenaLayout field,UUID ball,List<Player> players,OfficialGameController gc,long step){this.field=field;this.ball=ball;this.players=players;this.gc=gc;previousStep=step;refresh();}
    public static final class AdmissionException extends IllegalArgumentException {
        private final Text feedback;
        private AdmissionException(Text feedback){super(feedback.getString());this.feedback=feedback;}
        public Text feedback(){return feedback;}
    }
    public static AdmissionException failure(String key,Object... arguments){return new AdmissionException(Text.translatable(key,arguments));}
    public static Text admissionFailure(String robotId) {
        var definition=RobotRegistry.get(robotId);
        if(definition==null)return RobotRegistry.missingMessage(robotId);
        if(!definition.live())return Text.translatable("message.minearena.match.unsupported_robot",robotId);
        var kind=RobotControllerKinds.get(definition.kind());
        return definition.capabilities().walking()
            ?null:Text.translatable("message.minearena.match.unsupported_robot",robotId);
    }
    public static String defaultRobot() {
        return RobotRegistry.all().stream().filter(r->r.live()&&admissionFailure(r.id())==null)
            .sorted(java.util.Comparator.<dev.mujobots.api.RobotDefinition,Boolean>comparing(r->{var k=RobotControllerKinds.get(r.kind());return !(k.supportsAppearance()&&k.supportsRefereeReset());})
                .thenComparing(dev.mujobots.api.RobotDefinition::dribble)
                .thenComparing(dev.mujobots.api.RobotDefinition::id))
            .map(dev.mujobots.api.RobotDefinition::id).findFirst()
            .orElseThrow(()->new AdmissionException(Text.translatable("message.minearena.match.no_robot")));
    }
    public static boolean available() {
        try{defaultRobot();return true;}catch(AdmissionException failure){return false;}
    }
    public static FootballMatch create(ServerWorld world,BlockPos center,int count){
        return create(world,center,count,defaultRobot());
    }
    public static FootballMatch create(ServerWorld world,BlockPos center,int count,String robotId){
        List<String> ids=new ArrayList<>();for(int i=0;i<count*2;i++)ids.add(robotId);
        return create(world,center,ids,java.util.Collections.nCopies(count*2,Slot.BUILTIN),ArenaLayout.STANDARD,false);
    }
    /** Selects by installed walking capability; an absent preferred pack falls back to K1. */
    public static String showcaseRobot(String preferred,java.util.function.Predicate<String> installed) {
        return installed.test(preferred)?preferred:"booster_k1";
    }
    public static FootballMatch showcase(ServerWorld world,BlockPos center) {
        Text admission=admissionFailure("booster_k1");if(admission!=null)throw new AdmissionException(admission);
        List<String> ids=List.of("booster_k1","booster_k1","booster_k1",
            showcaseRobot("t2",id->admissionFailure(id)==null),showcaseRobot("g1",id->admissionFailure(id)==null),"booster_k1");
        return create(world,center,ids,List.of(Slot.CHAMPION,Slot.CHAMPION,Slot.CHAMPION,Slot.BUILTIN,Slot.BUILTIN,Slot.PLAYER),ArenaLayout.ADULT,true);
    }
    public static FootballMatch create(ServerWorld world,BlockPos center,List<String> ids,List<Slot> slots,ArenaLayout.Dimensions dimensions,boolean showcase) {
        if(ids.size()<2||ids.size()%2!=0||ids.size()>10||slots.size()!=ids.size())throw new IllegalArgumentException("Two equal teams of 1..5 robots are required");
        for(String id:ids){Text failure=admissionFailure(id);if(failure!=null)throw new AdmissionException(failure);}
        int count=ids.size()/2;
        OfficialGameController gc=new OfficialGameController(count,HOME,AWAY,false,dimensions.equals(ArenaLayout.ADULT)?1:2);
        List<net.minecraft.entity.Entity> spawned=new ArrayList<>();
        try {
            ArenaLayout field=ArenaScene.build(world,center,dimensions);List<Player> roster=new ArrayList<>();
            FootballTask.removeAt(world,center);
            FootballBallEntity ball=new FootballBallEntity(MujoBots.BALL,world);ball.setPosition(field.ballCenter(FootballBallEntity.RADIUS));world.spawnEntity(ball);spawned.add(ball);
            for(int i=0;i<ids.size();i++) {
                int team=i<count?HOME:AWAY,n=i%count+1,color=team==HOME?0x2789e8:0xe54b48;
                double direction=team==HOME?1:-1;
                Vec3d feet=showcase?field.fieldPosition(direction*(n==3?-field.length()/2+1.3:-1.2-(n-1)*1.7),n==2?direction*2:0)
                    :field.fieldPosition(-direction*(3+(n-1)*1.4),-field.width()/2-1);
                RobotEntity robot=RobotRegistry.spawnLive(world,ids.get(i),feet,spawnYaw(team,showcase,dimensions));spawned.add(robot);
                if(appearance(robot)!=null)appearance(robot).appearance(color,n);
                robot.setCustomName(Text.translatable("entity.minearena.team_player",Text.translatable(team==HOME?"team.minearena.home":"team.minearena.away"),n));
                robot.setCustomNameVisible(true);
                Player p=new Player(robot.getUuid(),team,n,color);p.slot=slots.get(i);roster.add(p);
            }
            var match=new FootballMatch(field,ball.getUuid(),roster,gc,PhysicsWorld.get(world).substeps());
            match.robotId=ids.getFirst();match.showcase=showcase;match.waiting=showcase;return match;
        }catch(RuntimeException failure){for(var entity:spawned)entity.discard();gc.close();throw failure;}
    }
    public void slot(ServerWorld world,int team,int number,Slot slot) {
        Player p=players.stream().filter(v->v.team==team&&v.number==number).findFirst().orElseThrow(()->failure("message.minearena.match.missing_slot",team,number));
        if(world.getEntity(p.robot) instanceof ControllableRobot robot&&robot.controlSource() instanceof FootballPlayerSource)robot.releaseControl("Match slot changed");
        p.slot=slot;
    }
    public boolean waiting(){return waiting;}
    static float spawnYaw(int team,boolean showcase,ArenaLayout.Dimensions dimensions){return showcase&&dimensions.equals(ArenaLayout.ADULT)?(float)(-90-(team==AWAY?180:0)):0;}
    boolean samplesNativeContacts(){return showcase;}
    static long pickupGrace(boolean recoveryInstalled,dev.mujobots.api.RobotRecoveryStatus.State recoveryState){
        return recoveryInstalled&&recoveryState!=dev.mujobots.api.RobotRecoveryStatus.State.FAILED?RECOVERY_GRACE_STEPS:PICKUP_AFTER_STEPS;
    }
    double boundaryLineWidth(){return field.dimensions().equals(ArenaLayout.ADULT)?ArenaLayout.SOURCE_LINE_WIDTH:ArenaLayout.LINE_WIDTH;}
    boolean outsideField(Vec3d at){var c=field.centerTop();double edge=boundaryLineWidth()/2+FootballBallEntity.RADIUS;return Math.abs(at.x-c.x)>field.length()/2+edge||Math.abs(at.z-c.z)>field.width()/2+edge;}
    public long refereeSequence(){return refereeSequence;}
    public ArenaLayout field(){return field;}
    public UUID ballId(){return ball;}
    public List<Player> players(){return List.copyOf(players);}
    int attacker(int team){return players.stream().filter(p->p.team==team&&state.team(team).players().get(p.number-1).penalty()==0).mapToInt(p->p.number).min().orElse(1);}
    boolean allPlayersPlay(){return state.playersPerTeam()==5||showcase&&field.dimensions().equals(ArenaLayout.ADULT)&&state.playersPerTeam()>=3;}
    public GameControlPacket state(){return state;}
    public GameControlPacket robotState(){return robotState;}
    public String notice(){return notice;}
    public Player player(UUID id){return players.stream().filter(p->p.robot.equals(id)).findFirst().orElse(null);}
    public boolean motionAllowed(UUID id){Player p=player(id);return p==null||robotState.walkingAllowed(p.team,p.number);}
    public boolean ballAllowed(UUID id){Player p=player(id);return p==null||robotState.ballTasksAllowed(p.team,p.number);}
    private void refresh(){state=gc.state(true);robotState=gc.state(false);refereeSequence++;}
    public boolean action(String name,int side,int value,int other){
        if(name.equals("stop"))pendingRestartSide=-1;
        boolean accepted=gc.action(name,side,value,other);refresh();
        if(accepted){
            if(name.equals("half")||name.equals("extra")){pendingRefereeSetup=1;ballOut=false;}
            if(name.equals("ready")||name.equals("goal")&&state.phase()!=1){pendingRefereeSetup=4;ballOut=false;}
            if(name.equals("waitshot")||name.equals("selectshot")){pendingRefereeSetup=2;ballOut=false;}
            if(name.equals("setplay")&&value==4){pendingRefereeSetup=3;ballOut=false;}
        }
        notice=accepted?"Official GC: "+name:"Official GC rejected "+name+" in "+state.stateName();return accepted;
    }
    public void appearance(ServerWorld world,int team,int number,int color){
        Player p=players.stream().filter(r->r.team==team&&r.number==number).findFirst().orElseThrow(()->failure("message.minearena.match.missing_slot",team,number));
        p.color=color;var look=appearance(world.getEntity(p.robot));if(look!=null)look.appearance(color,number);
    }
    public void tick(ServerWorld world){
        if(dev.mujobots.api.RobotRegistry.get(robotId)==null){notice=dev.mujobots.api.RobotRegistry.missingMessage(robotId).getString();return;}
        if(!ticketsHeld){world.getChunkManager().addTicket(TICKET,new net.minecraft.util.math.ChunkPos(field.center()),5,ball);ticketWorld=world;ticketsHeld=true;}
        if(samplesNativeContacts()&&contactListener==null)contactListener=PhysicsWorld.addStepListener((w,physics,index,time)->{if(w==world)sampleContacts(world,physics);});
        long step=PhysicsWorld.get(world).substeps(),elapsed=step-previousStep;previousStep=step;
        boolean wasFirstHalf=state.firstHalf();
        if(elapsed>0){
            // The upstream native timer is correct but assumes bounded seeks.
            // A 5v5 world can fall behind while ten articulated bodies are
            // stepping; split the simulation clock advance into small official
            // chunks instead of passing one large catch-up delta.
            long remaining=elapsed*2;
            while(remaining>0){long chunk=Math.min(remaining,20);gc.advance(chunk);remaining-=chunk;}
        }
        refresh();
        if(showcase){prepareContactSamples(world,elapsed);advancePickups(world,step);advanceShowcase(world,step);updateDisplay(world);}
        if(wasFirstHalf!=state.firstHalf()&&state.phase()!=1){pendingRefereeSetup=1;ballOut=false;}
        // The official roster includes substitutes up to20; materialize newly selected players on demand.
        for(int team:new int[]{HOME,AWAY})for(int number=1;number<=20;number++){
            int teamId=team,playerNumber=number;int penalty=state.team(team).players().get(number-1).penalty();
            if(penalty==12||penalty==13||players.stream().anyMatch(p->p.team==teamId&&p.number==playerNumber))continue;
            int color=players.stream().filter(p->p.team==teamId).findFirst().map(p->p.color).orElse(team==HOME?0x2789e8:0xe54b48);
            RobotEntity robot=dev.mujobots.api.RobotRegistry.spawnLive(world,robotId,field.fieldPosition((team==HOME?-1:1)*(2+number*.3),-field.width()/2-1),0);
            if(appearance(robot)!=null)appearance(robot).appearance(color,number);players.add(new Player(robot.getUuid(),team,number,color));
        }
        for(Player p:players)if(world.getEntity(p.robot) instanceof ControllableRobot robot&&MujoBots.packAvailable(world.getEntity(p.robot))){
            var look=appearance(robot);if(look!=null)look.appearance(p.color,p.number);
            if(p.slot==Slot.BUILTIN&&robot.controlSource()==null)robot.claimControl(new FootballPlayerSource(this,p,robot.capabilities().shooting()));int penalty=state.team(p.team).players().get(p.number-1).penalty();
            if(penalty!=p.lastPenalty){
                if(robot instanceof PhysicalRobot body)body.stopMotion();
                if(penalty!=0&&penalty!=2)refereeReset(robot,sideline(p),0);
                if(penalty==0&&p.lastPenalty!=0)refereeReset(robot,sideline(p),0);
                p.lastPenalty=penalty;
            }
        }
        if(!(world.getEntity(ball) instanceof FootballBallEntity entity)){notice="Waiting for saved ball chunk";return;}
        if(pendingRefereeSetup!=0){
            int setup=pendingRefereeSetup;pendingRefereeSetup=0;
            if(setup==1||setup==4){restartPoint=field.ballCenter(FootballBallEntity.RADIUS);if(setup==1)for(Player p:players)refereeReset(world.getEntity(p.robot),sideline(p),0);}
            else{
                int kicking=state.kickingTeam();boolean right=state.teams().getFirst().number()==kicking;double direction=right?1:-1;
                Vec3d ballSpot=field.fieldPosition(direction*(field.length()/2-field.penaltyDistance()),0);
                restartPoint=ballSpot.add(0,FootballBallEntity.RADIUS,0);
                for(Player p:players)if(state.team(p.team).players().get(p.number-1).penalty()==0){
                    var robot=referee(world.getEntity(p.robot));if(robot==null)continue;
                    boolean striker=p.team==kicking;
                    if(setup==3){
                        boolean selected=striker?p.number==attacker(kicking):p.number==state.team(p.team).keeper();
                        if(!selected){robot.refereeReset(field.fieldPosition(direction*(striker?-2:2),(p.number-3)*1.0),(float)(-90-Math.toDegrees(right?0:Math.PI)));continue;}
                    }
                    Vec3d feet=striker?ballSpot.add(-direction*.4,0,0):field.fieldPosition(direction*(field.length()/2-.15),0);
                    double heading=striker?(right?0:Math.PI):(right?Math.PI:0);robot.refereeReset(feet,(float)(-90-Math.toDegrees(heading)));
                }
            }
            entity.refereePlace(restartPoint);previousBall=restartPoint;return;
        }
        Vec3d at=entity.getPos();
        if(state.state()!=3||state.stopped()){
            previousBall=at;
            // One explicit placement on entry to a restart; never pin or teleport during live play.
            if(restartPoint!=null){entity.refereePlace(restartPoint);previousBall=restartPoint;restartPoint=null;}
            return;
        }
        if(ballOut){previousBall=at;return;}
        Vec3d center=field.centerTop();
        if(previousBall!=null){
            GoalDetector.Crossing right=GoalDetector.crossing(previousBall,at,center.x+field.length()/2,boundaryLineWidth(),center.z,center.y,field.goalWidth(),ArenaLayout.GOAL_HEIGHT,FootballBallEntity.RADIUS);
            Vec3d mirrorFrom=new Vec3d(-previousBall.x,previousBall.y,previousBall.z),mirrorTo=new Vec3d(-at.x,at.y,at.z);
            GoalDetector.Crossing left=GoalDetector.crossing(mirrorFrom,mirrorTo,-(center.x-field.length()/2),boundaryLineWidth(),center.z,center.y,field.goalWidth(),ArenaLayout.GOAL_HEIGHT,FootballBallEntity.RADIUS);
            if(right!=null||left!=null){int defending=state.teams().get(right!=null?1:0).number();int scoring=defending==HOME?AWAY:HOME;
                if(action("goal",scoring==HOME?0:1,0,0)){
                    if(state.phase()!=1){restartPoint=field.ballCenter(FootballBallEntity.RADIUS);entity.refereePlace(restartPoint);previousBall=restartPoint;notice="GOAL · team "+scoring+" · official kickoff for opponents";}
                    else{previousBall=at;notice="Penalty shot scored · official shot FINISHED";}
                    return;
                }
            }
        }
        double x=at.x-center.x,z=at.z-center.z,r=FootballBallEntity.RADIUS;
        if(outsideField(at)){
            if(state.phase()==1){action("finishshot",0,0,0);notice="Penalty shot missed: ball out · official shot FINISHED";previousBall=at;return;}
            BallBoundary.Exit exit=BallBoundary.first(previousBall,at,center,field.length(),field.width(),boundaryLineWidth(),r);
            pendingTouchLine=exit!=null?exit.touchLine():Math.abs(z)>field.width()/2+boundaryLineWidth()/2+r;
            pendingExitPoint=exit!=null?exit.point():at;
            Player touch=showcase&&lastNativeTouch!=null?player(lastNativeTouch):entity.lastTouchRobot()==null?null:player(entity.lastTouchRobot());ballOut=true;
            if(touch==null){pendingRestartSide=-1;action("stop",0,0,0);notice="Ball out: referee must identify last touch via /minearena match lasttouch home|away";}
            else restartForOut(world,touch.team,pendingExitPoint);
        }
        previousBall=at;
    }
    /** Appearance and referee placement are optional controller contracts. */
    private static RobotAppearance appearance(Object robot){return robot instanceof RobotEntity entity?entity.appearance():robot instanceof RobotAppearance look?look:null;}
    private static RefereeResettable referee(Object robot){return robot instanceof RobotEntity entity?entity.referee():robot instanceof RefereeResettable placed?placed:null;}
    private static void refereeReset(Object robot,Vec3d feet,float yaw){var placed=referee(robot);if(placed!=null)placed.refereeReset(feet,yaw);}
    private Vec3d sideline(Player p){return field.fieldPosition((p.team==HOME?-1:1)*(2+(p.number-1)*1.2),-field.width()/2-1);}
    public void lastTouch(ServerWorld world,int team){
        if(!ballOut)throw failure("message.minearena.match.no_pending_out");
        if(world.getEntity(ball) instanceof FootballBallEntity e)restartForOut(world,team,pendingExitPoint==null?e.getPos():pendingExitPoint);
    }
    void restartForOut(ServerWorld world,int touchedTeam,Vec3d at){
        Vec3d c=field.centerTop();int receiving=touchedTeam==HOME?AWAY:HOME;
        if(pendingTouchLine){
            pendingSetPlay=5;restartPoint=field.fieldPosition(Math.clamp(at.x-c.x,-field.length()/2+.5,field.length()/2-.5),Math.copySign(field.width()/2-.2,at.z-c.z));
        }else{
            boolean right=at.x>c.x;int defending=state.teams().get(right?1:0).number();
            boolean corner=touchedTeam==defending;pendingSetPlay=corner?7:6;receiving=corner?(defending==HOME?AWAY:HOME):defending;
            restartPoint=field.fieldPosition((right?1:-1)*(field.length()/2-(corner?.2:2)),corner?Math.copySign(field.width()/2-.2,at.z-c.z):0);
        }
        pendingRestartSide=receiving==HOME?0:1;
        // Wire setPlay=0 also represents the active KickOff. Always ask the official core to finish it.
        action("finishplay",0,0,0);
        if(action("setplay",pendingRestartSide,pendingSetPlay,0)){
            if(showcase)stageStarted=PhysicsWorld.get(world).substeps();
            if(world.getEntity(ball) instanceof FootballBallEntity e){restartPoint=restartPoint.add(0,FootballBallEntity.RADIUS,0);e.refereePlace(restartPoint);}
            notice="Official restart "+pendingSetPlay+" for team "+receiving+" · /minearena match resume";
        }else{
            pendingRestartSide=-1;action("stop",0,0,0);notice="Restart pending: official GC rejected setup; use referee console and lasttouch to retry";
        }
    }
    public boolean resume(){pendingRestartSide=-1;boolean ok=action("resume",0,0,0);if(ok){ballOut=false;restartPoint=null;}return ok;}
    /** Falls use the completed tick pose. Only nearby feet need native substep contact queries. */
    private void prepareContactSamples(ServerWorld world,long elapsed) {
        var candidates=new ArrayList<ContactCandidate>();var football=world.getEntity(ball);
        for(Player p:players)if(world.getEntity(p.robot) instanceof PhysicalRobot robot&&MujoBots.packAvailable(world.getEntity(p.robot))) {
            boolean fallen=robot.uprightCosine()<.5;
            if(fallen&&!p.fallen)p.falls++;p.fallen=fallen;
            if(fallen){p.fallenSteps+=Math.max(0,elapsed);p.consecutiveFallenSteps+=Math.max(0,elapsed);}
            else{p.consecutiveFallenSteps=0;p.recoveryRequested=false;}
            // Three metres includes foot reach and motion during the next 50 ms.
            if(football!=null&&world.getEntity(p.robot).squaredDistanceTo(football)<9)candidates.add(new ContactCandidate(p,robot.footBodies()));
            else p.touching=false;
        }
        contactCandidates=List.copyOf(candidates);
    }
    /** Only the showcase referee requests pick-up; the GC owns penalties and their timers. */
    private void advancePickups(ServerWorld world,long step) {
        if(waiting||state.state()==0||state.state()==4)return;
        for(Player p:players) {
            var entity=world.getEntity(p.robot);
            if(!(entity instanceof ControllableRobot robot)||!MujoBots.packAvailable(entity))continue;
            var penalty=state.team(p.team).players().get(p.number-1);
            int side=p.team==HOME?0:1;
            if(p.pickupPending) {
                if(penalty.penalty()==0){p.pickupPending=false;continue;}
                if(penalty.penalty()==PICKED_UP&&penalty.secondsRemaining()==0&&action("unpenalty",side,p.number,0)) {
                    p.pickupPending=false;announcePickup(p,false,step);
                }
                continue;
            }
            if(penalty.penalty()!=0||!p.fallen)continue;
            var recovery=robot.recoveryStatus();
            if(recovery.available()&&!p.recoveryRequested){p.recoveryRequested=true;robot.requestRecovery();}
            long grace=pickupGrace(robot.capabilities().recovery(),recovery.state());
            if(p.consecutiveFallenSteps>=grace&&action("penalty",side,p.number,PICK_UP_CALL)) {
                p.pickups++;p.pickupPending=true;
                // First unpenalize starts the official duration; a later call releases
                // the player after that timer reaches zero (never a forced clearance).
                action("unpenalty",side,p.number,0);announcePickup(p,true,step);
            }
        }
    }
    private void announcePickup(Player player,boolean pickedUp,long step) {
        refereeAnnouncement=Text.translatable(pickedUp?"message.minearena.showcase.pickup":"message.minearena.showcase.return",
            Text.translatable(player.team==HOME?"team.minearena.home":"team.minearena.away"),player.number);
        announcementUntil=step+2500;notice=refereeAnnouncement.getString();
    }
    private void sampleContacts(ServerWorld world,dev.mujocraft.physics.PhysicsBackend physics) {
        if(!(world.getEntity(ball) instanceof FootballBallEntity football))return;
        UUID rootTouch=football.lastTouchRobot();double rootTime=football.lastTouchTime();
        boolean newRoot=rootTouch!=null&&(!rootTouch.equals(lastRootTouch)||rootTime!=lastRootTouchTime);
        for(ContactCandidate candidate:contactCandidates) {
            Player p=candidate.player();
            var entity=world.getEntity(p.robot);
            if(!(entity instanceof PhysicalRobot)||entity.isRemoved()||!MujoBots.packAvailable(entity)){p.touching=false;continue;}
            boolean touching=false;
            for(String foot:candidate.feet()) {
                double[] wrench=physics.contactWrenchBetween(football.bodyName(),foot);
                if(wrench[0]*wrench[0]+wrench[1]*wrench[1]+wrench[2]*wrench[2]>1){touching=true;break;}
            }
            if(touching){lastNativeTouch=p.robot;if(!p.touching)p.touches++;}p.touching=touching;
        }
        // The ball owns torso-contact attribution; a newer torso contact supersedes earlier foot touches.
        if(newRoot){lastNativeTouch=rootTouch;lastRootTouch=rootTouch;lastRootTouchTime=rootTime;}
    }
    private void advanceShowcase(ServerWorld world,long step) {
        if(waiting) {
            boolean connected=players.stream().allMatch(p->{
                if(!(world.getEntity(p.robot) instanceof ControllableRobot robot)||!MujoBots.packAvailable(world.getEntity(p.robot)))return false;
                if(p.slot==Slot.BUILTIN)return true;
                var source=robot.controlSource();var entity=world.getEntity(p.robot);
                return source!=null&&!(source instanceof FootballPlayerSource)
                    &&(p.slot==Slot.PLAYER?entity.hasPassengers():!entity.hasPassengers());
            });
            if(!connected)return;
            waiting=false;action("ready",0,0,0);stageStarted=step;previousShowcaseState=1;return;
        }
        // HSL keeps a running clock past zero until the referee ends the half.
        if(state.phase()!=1&&state.state()==3&&state.secondsRemaining()<=0){action("finish",0,0,0);return;}
        if(previousShowcaseState!=state.state()){previousShowcaseState=state.state();stageStarted=step;}
        if(state.state()==1&&step-stageStarted>=1500)action("set",0,0,0);
        else if(state.state()==2&&step-stageStarted>=500)action("play",0,0,0);
        else if(ballOut&&state.stopped()&&pendingRestartSide>=0&&step-stageStarted>=1000){resume();stageStarted=step;}
    }
    private void updateDisplay(ServerWorld world) {
        displayWorld=world;
        if(clock==null)clock=new net.minecraft.entity.boss.ServerBossBar(Text.empty(),net.minecraft.entity.boss.BossBar.Color.BLUE,net.minecraft.entity.boss.BossBar.Style.PROGRESS);
        for(var player:List.copyOf(clock.getPlayers()))if(player.getWorld()!=world||!world.getPlayers().contains(player))clock.removePlayer(player);
        for(var player:world.getPlayers())clock.addPlayer(player);
        clock.setName(waiting?Text.translatable("message.minearena.showcase.waiting"):
            Text.translatable("message.minearena.showcase.clock",state.team(HOME).score(),state.team(AWAY).score(),Math.max(0,state.secondsRemaining())/60,String.format(java.util.Locale.ROOT,"%02d",Math.max(0,state.secondsRemaining())%60),Text.translatable("state.minearena."+state.stateName().toLowerCase(java.util.Locale.ROOT))));
        clock.setPercent(Math.clamp(state.secondsRemaining()/600f,0f,1f));
        if(refereeAnnouncement!=null&&PhysicsWorld.get(world).substeps()<announcementUntil)clock.setName(clock.getName().copy().append(" · ").append(refereeAnnouncement));
        var board=world.getScoreboard();
        if(scoreboard==null){
            scoreboard=board.getNullableObjective("ma_"+ball.toString().substring(0,8));
            if(scoreboard==null)scoreboard=board.addObjective("ma_"+ball.toString().substring(0,8),net.minecraft.scoreboard.ScoreboardCriterion.DUMMY,Text.translatable("title.minearena.champion"),net.minecraft.scoreboard.ScoreboardCriterion.RenderType.INTEGER,false,null);
        }
        // Minecraft's sidebar is server-global. The first active showcase owns it; each dimension has its own bossbar.
        if(SIDEBAR_OWNER.get(world.getServer())==null){SIDEBAR_OWNER.put(world.getServer(),this);previousSidebar=board.getObjectiveForSlot(net.minecraft.scoreboard.ScoreboardDisplaySlot.SIDEBAR);}
        if(SIDEBAR_OWNER.get(world.getServer())==this)board.setObjectiveSlot(net.minecraft.scoreboard.ScoreboardDisplaySlot.SIDEBAR,scoreboard);
        board.getOrCreateScore(net.minecraft.scoreboard.ScoreHolder.fromName("A"),scoreboard).setScore(state.team(HOME).score());
        board.getOrCreateScore(net.minecraft.scoreboard.ScoreHolder.fromName("B"),scoreboard).setScore(state.team(AWAY).score());
    }
    public NbtCompound save(){
        NbtCompound n=new NbtCompound();n.putString("robotId",robotId==null?"":robotId);n.put("layout",field.save());n.putBoolean("showcase",showcase);n.putBoolean("waiting",waiting);if(lastNativeTouch!=null)n.putUuid("nativeTouch",lastNativeTouch);if(lastRootTouch!=null)n.putUuid("rootTouch",lastRootTouch);n.putDouble("rootTouchTime",lastRootTouchTime);n.putLong("center",field.center().asLong());n.putUuid("ball",ball);n.put("gc",gc.save());n.putLong("previousStep",previousStep);n.putBoolean("ballOut",ballOut);n.putString("notice",notice);
        n.putBoolean("pendingTouchLine",pendingTouchLine);putVec(n,"pendingExitPoint",pendingExitPoint);n.putInt("pendingRefereeSetup",pendingRefereeSetup);n.putInt("restartSide",pendingRestartSide);n.putInt("setPlay",pendingSetPlay);putVec(n,"previousBall",previousBall);putVec(n,"restartPoint",restartPoint);
        NbtList list=new NbtList();for(Player p:players){NbtCompound r=new NbtCompound();r.putUuid("robot",p.robot);r.putInt("team",p.team);r.putInt("number",p.number);r.putInt("color",p.color);r.putInt("penalty",p.lastPenalty);r.putString("slot",p.slot.name());r.putLong("touches",p.touches);r.putLong("falls",p.falls);r.putLong("fallenSteps",p.fallenSteps);r.putLong("consecutiveFallenSteps",p.consecutiveFallenSteps);r.putLong("pickups",p.pickups);r.putBoolean("pickupPending",p.pickupPending);r.putBoolean("recoveryRequested",p.recoveryRequested);r.putBoolean("touching",p.touching);r.putBoolean("fallen",p.fallen);list.add(r);}n.put("players",list);return n;
    }
    public static FootballMatch restore(NbtCompound n){
        List<Player> roster=new ArrayList<>();NbtList list=n.getList("players",10);for(int i=0;i<list.size();i++){NbtCompound r=list.getCompound(i);Player p=new Player(r.getUuid("robot"),r.getInt("team"),r.getInt("number"),r.getInt("color"));p.lastPenalty=r.getInt("penalty");p.slot=r.contains("slot")?Slot.valueOf(r.getString("slot")):Slot.BUILTIN;p.touches=r.getLong("touches");p.falls=r.getLong("falls");p.fallenSteps=r.getLong("fallenSteps");p.consecutiveFallenSteps=r.getLong("consecutiveFallenSteps");p.pickups=r.getLong("pickups");p.pickupPending=r.getBoolean("pickupPending");p.recoveryRequested=r.getBoolean("recoveryRequested");p.touching=r.getBoolean("touching");p.fallen=r.getBoolean("fallen");roster.add(p);}
        FootballMatch m=new FootballMatch((n.contains("layout")?ArenaLayout.restore(n.getCompound("layout")):new ArenaLayout(BlockPos.fromLong(n.getLong("center")))),n.getUuid("ball"),roster,OfficialGameController.restore(n.getCompound("gc")),n.getLong("previousStep"));
        m.lastNativeTouch=n.containsUuid("nativeTouch")?n.getUuid("nativeTouch"):null;m.lastRootTouch=n.containsUuid("rootTouch")?n.getUuid("rootTouch"):null;m.lastRootTouchTime=n.contains("rootTouchTime")?n.getDouble("rootTouchTime"):-1;m.showcase=n.getBoolean("showcase");m.waiting=n.getBoolean("waiting");m.robotId=n.getString("robotId");m.previousBall=getVec(n,"previousBall");m.restartPoint=getVec(n,"restartPoint");m.ballOut=n.getBoolean("ballOut");m.notice=n.getString("notice");m.pendingRestartSide=n.getInt("restartSide");m.pendingSetPlay=n.getInt("setPlay");m.pendingTouchLine=n.getBoolean("pendingTouchLine");m.pendingExitPoint=getVec(n,"pendingExitPoint");m.pendingRefereeSetup=n.getInt("pendingRefereeSetup");return m;
    }
    private static void putVec(NbtCompound n,String key,Vec3d v){if(v==null)return;NbtCompound p=new NbtCompound();p.putDouble("x",v.x);p.putDouble("y",v.y);p.putDouble("z",v.z);n.put(key,p);}
    private static Vec3d getVec(NbtCompound n,String key){if(!n.contains(key))return null;NbtCompound p=n.getCompound(key);return new Vec3d(p.getDouble("x"),p.getDouble("y"),p.getDouble("z"));}
    public void removeOwnedEntities(ServerWorld world){for(Player p:players)if(world.getEntity(p.robot)!=null)world.getEntity(p.robot).discard();if(world.getEntity(ball)!=null)world.getEntity(ball).discard();close();}
    @Override public void close(){if(ticketsHeld&&ticketWorld!=null)ticketWorld.getChunkManager().removeTicket(TICKET,new net.minecraft.util.math.ChunkPos(field.center()),5,ball);ticketsHeld=false;if(contactListener!=null){try{contactListener.close();}catch(Exception e){throw new IllegalStateException(e);}contactListener=null;}
        if(clock!=null)clock.clearPlayers();if(scoreboard!=null&&displayWorld!=null){var board=displayWorld.getScoreboard();if(SIDEBAR_OWNER.get(displayWorld.getServer())==this){if(board.getObjectiveForSlot(net.minecraft.scoreboard.ScoreboardDisplaySlot.SIDEBAR)==scoreboard)board.setObjectiveSlot(net.minecraft.scoreboard.ScoreboardDisplaySlot.SIDEBAR,previousSidebar);SIDEBAR_OWNER.remove(displayWorld.getServer());}if(board.getNullableObjective(scoreboard.getName())==scoreboard)board.removeObjective(scoreboard);}gc.close();}
}
