package dev.minepilot.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.minepilot.control.DrivePayload;
import dev.mujobots.api.ControllableRobot;
import dev.mujobots.api.PhysicalRobot;
import dev.mujobots.entity.FootballBallEntity;
import dev.minearena.football.FootballTask;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.option.Perspective;
import net.minecraft.client.util.InputUtil;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.entity.Entity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.text.Text;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Synthetic intents through production input/network paths in one dedicated save. */
public final class DriveClientSmoke {
    private record Snapshot(UUID robot, Vec3d position, long steps, double upright, double[] command,
                            boolean externalOwner, String taskState, double footImpulse, double ballSpeed) {}
    private final String mode;
    private volatile Snapshot snapshot;
    private volatile String failure;
    private volatile String serverPitchState="",serverGoalState="";
    private boolean initialized, setup, queued, finished, checked;
    private int startup, ticks, stage, stageTicks, pendingCaptures;
    private final List<String> screenshots=new ArrayList<>();
    private final JsonArray observations=new JsonArray();
    private UUID robotId;
    private Vec3d start, manualStart, chaseTarget;
    private double manualDistance;
    private double turnStartYaw, headFollowYawChange;
    private double shotBaseline, shotImpulse, maximumShotBallSpeed;
    private boolean shotApplied, shotContact;
    private boolean shotUnavailable;
    private long initialSteps;
    private InputUtil.Key originalTakeover;
    private boolean chaseAcknowledged, chaseArrived, interrupted, released, left, reloadPassed;
    private boolean neckDidNotOpenPointer, neckAtPhysicalLimit, commandPointerExplicit, cancelledDraftKeptTask;
    private double neckObservedYaw, neckRequestedYaw;
    private boolean movementTookOver, stopCancelledDraft, focusRequiredTakeover;
    private boolean poseArrived, poseHeadingHeld, poseGestureSubmitted, toggleStayedOpen, toggleClosed, toggleStopCancelled;
    private boolean poseBrakingCaptured;
    private long poseSequence;
    private Vec3d poseTarget;
    private double posePositionError, poseHeadingError, poseActualSpeed, poseStableSeconds, completedYaw;
    private double[] poseDragEnd;
    private long draftSequence;
    private JsonObject previous;
    private boolean ordinaryReachWithoutDwell,precisionChoiceSubmitted,flowHandoff,flowNaturallyStopped,watchLookWithoutBodySteering;
    private double ordinaryReachSpeed,ordinaryStableSeconds,flowReachSpeed,flowReachStableSeconds,minimumHandoffSpeed=Double.POSITIVE_INFINITY;
    private double handoffStarted,watchBodyYaw,watchHeadYaw;
    private double watchBodyYawChange,watchHeadYawChange;
    private int handoffConfirmationTicks;
    private long flowFirstSequence,flowNextSequence;
    private Vec3d flowNextTarget;
    private double[] flowDraftPoint;

    private DriveClientSmoke(String mode) {
        if(!Set.of("verify","reload","demo").contains(mode))throw new IllegalArgumentException("Unknown drive smoke mode");
        this.mode=mode;
    }
    public static void install(String mode) {
        DriveClientSmoke smoke=new DriveClientSmoke(mode);
        ClientTickEvents.END_CLIENT_TICK.register(smoke::tick);
    }
    private void tick(MinecraftClient client) {
        if(finished)return;
        try {
            if(!initialized) {
                client.options.pauseOnLostFocus=false;
                client.getWindow().setTitle("MinePilot — "+mode);
                if(!mode.equals("demo")&&!Boolean.getBoolean("minepilot.driveSmoke.show"))GLFW.glfwHideWindow(client.getWindow().getHandle());
                initialized=true;
            }
            if(client.world==null||client.player==null||client.getServer()==null) {
                if(++startup>1800)throw new IllegalStateException("Dedicated MinePilot world did not load");
                return;
            }
            if(!checked) {
                String name=mode.equals("demo")?"MinePilot AR Playground":"MinePilot AR Verification";
                Path expected=client.runDirectory.toPath().resolve("saves").resolve(name).toAbsolutePath().normalize();
                Path actual=client.getServer().getSavePath(WorldSavePath.ROOT).toAbsolutePath().normalize();
                require(expected.equals(actual),"Refusing actions outside the dedicated MinePilot save");
                client.options.hudHidden=false;
                client.setScreen(null);
                if(mode.equals("reload"))previous=JsonParser.parseString(Files.readString(receipt(client,"verify"))).getAsJsonObject();
                else setup(client);
                checked=true;
            }
            ticks++;requestSnapshot(client);
            if(failure!=null)throw new IllegalStateException(failure);
            Snapshot s=snapshot;
            if(s==null){if(ticks>600)throw new IllegalStateException("No robot in dedicated fixture");return;}
            robotId=s.robot;
            Entity robot=find(client,s.robot);
            if(robot==null)return;
            if(mode.equals("demo")) {
                if(!setup && ticks>60) {
                    setup=true;DriveClient.takeover(robot);
                    client.player.sendMessage(Text.translatable("hud.minepilot.actions",
                        DriveClient.COMMAND.getBoundKeyLocalizedText(),DriveClient.TAKEOVER.getBoundKeyLocalizedText(),DriveClient.STOP.getBoundKeyLocalizedText(),
                        DriveClient.LEAVE.getBoundKeyLocalizedText(),client.options.togglePerspectiveKey.getBoundKeyLocalizedText(),
                        DriveClient.SETTINGS.getBoundKeyLocalizedText()),false);
                }
                return;
            }
            if(mode.equals("reload")) {
                if(initialSteps==0)initialSteps=s.steps;
                require(s.robot.toString().equals(previous.get("robotUuid").getAsString()),"Reload must retain the same robot");
                require(!s.externalOwner,"Transient driver authority must not survive restart");
                require(allZero(s.command),"Reload must not retain driver movement");
                if(ticks>60 && s.steps>initialSteps+500){
                    reloadPassed=true;capture(client,"drive-reload.png");stage=99;
                }
                if(stage==99&&pendingCaptures==0)finish(client,s);
                return;
            }
            DriveClient.setVerificationInput(0);
            stageTicks++;
            NbtCompound status=DriveClient.status(robot);
            if(ticks>2800)throw new IllegalStateException("Driving verification timed out at stage "+stage+" / "+status);
            switch(stage) {
                case 0 -> {
                    if(ticks==60)client.worldRenderer.reload();
                    if(ticks<80)return;
                    require(s.upright>.8,"Robot must settle upright before control");
                    originalTakeover=InputUtil.fromTranslationKey(DriveClient.TAKEOVER.getBoundKeyTranslationKey());
                    if(DriveClient.takeoverConflicts(client)){
                        DriveClient.TAKEOVER.setBoundKey(InputUtil.Type.KEYSYM.createFromCode(GLFW.GLFW_KEY_J));
                        KeyBinding.updateKeysByCode();
                    }
                    require(!DriveClient.takeoverConflicts(client),"Verification takeover key must not steal another mod's binding");
                    capture(client,"drive-takeover-preview.png");
                    KeyBinding.onKeyPressed(InputUtil.fromTranslationKey(DriveClient.TAKEOVER.getBoundKeyTranslationKey()));
                    next();
                }
                case 1 -> {
                    if(!"MANUAL".equals(status.getString("mode")))return;
                    require(status.getString("owner").equals(client.player.getUuidAsString()),"Server must confirm this driver");
                    if(stageTicks<12||status.getLong("appliedSequence")<0)return;
                    DriveClient.TAKEOVER.setBoundKey(InputUtil.Type.KEYSYM.createFromCode(GLFW.GLFW_KEY_F6));
                    KeyBinding.updateKeysByCode();
                    require(DriveClient.TAKEOVER.getBoundKeyTranslationKey().equals("key.keyboard.f6"),"Takeover binding must be remapped");
                    require(DriveClient.TAKEOVER.getBoundKeyLocalizedText().getString().equalsIgnoreCase("f6"),"HUD binding label must reflect F6");
                    start=manualStart=s.position;initialSteps=s.steps;
                    capture(client,"drive-first-person.png");next();
                }
                case 2 -> {
                    DriveClient.setVerificationInput(DrivePayload.FORWARD);
                    if(stageTicks==15)require(close(status.getDouble("commandVx"),1.5),"Normal requested speed must be 1.5");
                    if(stageTicks<45)return;
                    manualDistance=s.position.distanceTo(manualStart);
                    require(manualDistance>.6,"Production input must produce physical forward motion");
                    observe(status,"normal");next();
                }
                case 3 -> {
                    DriveClient.setVerificationInput(DrivePayload.FORWARD|DrivePayload.SPRINT);
                    if(stageTicks<25)return;
                    require(close(status.getDouble("commandVx"),3),"Sprint requested speed must be 3");
                    observe(status,"sprint");capture(client,"drive-sprint.png");next();
                }
                case 4 -> {
                    client.options.sneakKey.setPressed(true);
                    DriveClient.setVerificationInput(DrivePayload.FORWARD|DrivePayload.SNEAK);
                    if(stageTicks<40)return;
                    require(close(status.getDouble("commandVx"),.5),"Sneak requested speed must be 0.5");
                    require(client.player.getVehicle()==robot,"Sneak must not eject the driver");
                    observe(status,"sneak");next();
                }
                case 5 -> {
                    client.options.sneakKey.setPressed(false);
                    if(stageTicks<45)return;
                    require(s.upright>.65,"Robot must remain upright after manual movement");
                    capture(client,"drive-standing.png");
                    turnStartYaw=status.getDouble("bodyYaw");
                    DriveClient.mouseTurn(-200,0);next();
                }
                case 6 -> {
                    if(stageTicks<25)return;
                    headFollowYawChange=Math.abs(Math.atan2(Math.sin(status.getDouble("bodyYaw")-turnStartYaw),Math.cos(status.getDouble("bodyYaw")-turnStartYaw)));
                    require(headFollowYawChange>.02,"Mouse head yaw beyond deadzone must produce native body turning");
                    observe(status,"head-body-follow");
                    DriveClient.mouseTurn(DriveClient.headYaw()/.0025,0);
                    next();
                }
                case 7 -> {
                    DriveClient.COMMAND.setPressed(true);
                    if(stageTicks<30)return;
                    require(client.currentScreen instanceof DriveTaskScreen,"Holding command must open the pointer");
                    // Select using the same rendered-camera collision ray as an actual click.
                    double x=client.getWindow().getScaledWidth()/2.;
                    double y=client.getWindow().getScaledHeight()*.6;
                    DriveClient.updateTarget(x,y);
                    Vec3d selected=DriveClient.preview();
                    if(selected==null||DriveClient.previewBall()!=null) {
                        y=client.getWindow().getScaledHeight()*.68;DriveClient.updateTarget(x,y);selected=DriveClient.preview();
                    }
                    require(selected!=null,"Rendered camera ray must select ground");
                    chaseTarget=selected;capture(client,"drive-chase-preview.png");
                    var pointer=(DriveTaskScreen)client.currentScreen;
                    pointer.mouseClicked(x,y,0);pointer.mouseReleased(x,y,0);next();
                }
                case 8 -> {
                    DriveClient.COMMAND.setPressed(false);
                    if("CHASE".equals(status.getString("mode"))) {
                        chaseAcknowledged=true;
                        if(stageTicks==12)capture(client,"drive-chase-active.png");
                    }
                    if(chaseAcknowledged&&"reached".equals(status.getString("taskState"))) {
                        require(s.position.subtract(chaseTarget).horizontalLength()<.3,"CHASE must physically reach selected ground");
                        require(!status.getBoolean("preciseArrival"),"Ordinary click must not silently request precise settling");
                        ordinaryReachSpeed=status.getDouble("resultSpeed");ordinaryStableSeconds=status.getDouble("resultStableSeconds");
                        require(ordinaryStableSeconds<.6,"Ordinary arrival must not wait for the stability window");
                        ordinaryReachWithoutDwell=true;
                        chaseArrived=true;observe(status,"chase-arrived");
                        stage=81;stageTicks=0;
                    }else if(stageTicks>400)throw new IllegalStateException("CHASE did not arrive: "+status);
                }
                case 81 -> {
                    if(stageTicks<3)return;
                    capture(client,"drive-reached.png");
                    client.options.setPerspective(Perspective.THIRD_PERSON_BACK);stage=9;stageTicks=0;
                }
                case 9 -> {
                    if(stageTicks<15)return;
                    capture(client,"drive-third-person.png");
                    DriveClient.chase(new Vec3d(s.position.x+2,-60,s.position.z),1.5);next();
                }
                case 10 -> {
                    if(stageTicks==1)client.options.setPerspective(Perspective.THIRD_PERSON_FRONT);
                    if(stageTicks<15||!"CHASE".equals(status.getString("mode")))return;
                    capture(client,"drive-third-person-front.png");
                    KeyBinding.onKeyPressed(InputUtil.Type.KEYSYM.createFromCode(GLFW.GLFW_KEY_F6));next();
                }
                case 11 -> {
                    if(!"MANUAL".equals(status.getString("mode")))return;
                    interrupted=true;DriveClient.release();next();
                }
                case 12 -> {
                    if(!"WATCH".equals(status.getString("mode")))return;
                    require(allZero(s.command),"Released control must request zero WALK");
                    released=true;capture(client,"drive-released.png");
                    DriveClient.takeover(robot);next();
                }
                case 13 -> {
                    if(!"MANUAL".equals(status.getString("mode")))return;
                    DriveClient.leave();next();
                }
                case 14 -> {
                    if(client.player.hasVehicle()||s.externalOwner)return;
                    require(allZero(s.command),"Leaving must clear movement");
                    left=true;
                    DriveClient.setVerificationInput(null);
                    if(originalTakeover!=null){DriveClient.TAKEOVER.setBoundKey(originalTakeover);KeyBinding.updateKeysByCode();}
                    next();
                }
                case 15 -> {
                    if(stageTicks<25||pendingCaptures!=0)return;
                    require(s.steps>initialSteps,"MuJoCo must continue while driving and after exit");
                    DriveClient.takeover(robot);next();
                }
                case 16 -> {
                    if(!"MANUAL".equals(status.getString("mode")))return;
                    DriveClient.setVerificationInput(DrivePayload.FORWARD|DrivePayload.SNEAK);
                    if(stageTicks<25)return;
                    FootballBallEntity ball=null;
                    for(var entity:client.world.getEntities())if(entity instanceof FootballBallEntity candidate){ball=candidate;break;}
                    require(ball!=null,"Dedicated stadium must retain its football");
                    if(!DriveClient.shootAvailable(robot)){
                        shotUnavailable=true;stage=18;stageTicks=0;return;
                    }
                    shotBaseline=s.footImpulse;
                    DriveClient.shoot(ball,new Vec3d(12.5,-60,.5),6);next();
                }
                case 17 -> {
                    if("SHOOT".equals(status.getString("mode")))shotApplied=true;
                    maximumShotBallSpeed=Math.max(maximumShotBallSpeed,s.ballSpeed);
                    shotImpulse=s.footImpulse-shotBaseline;
                    if(shotApplied&&shotImpulse>.02&&maximumShotBallSpeed>.5){
                        shotContact=true;capture(client,"drive-shoot.png");DriveClient.takeover(robot);next();
                    } else if(stageTicks>250)throw new IllegalStateException("Player SHOOT must make physical foot contact: impulse="+shotImpulse+", speed="+maximumShotBallSpeed);
                }
                case 18 -> {
                    if(!"MANUAL".equals(status.getString("mode")))return;
                    if(stageTicks<20||pendingCaptures!=0)return;
                    client.options.setPerspective(Perspective.THIRD_PERSON_BACK);
                    DriveClient.chase(new Vec3d(s.position.x+12,-60,s.position.z),.5);
                    DriveClient.mouseTurn(-1000,0);next();
                }
                case 19 -> {
                    if(stageTicks<12||!"CHASE".equals(status.getString("mode")))return;
                    if(!status.getBoolean("headAtLimit")&&stageTicks<40)return;
                    require(status.getBoolean("headAtLimit"),"Physical head must reach its declared yaw envelope before the pointer check");
                    require(client.currentScreen==null,"Neck limit must not release the pointer");
                    neckAtPhysicalLimit=true;neckDidNotOpenPointer=true;
                    neckObservedYaw=status.getDouble("actualHeadYaw");neckRequestedYaw=status.getDouble("headYaw");
                    DriveClient.COMMAND.setPressed(true);next();
                }
                case 20 -> {
                    DriveClient.COMMAND.setPressed(true);
                    if(stageTicks==3&&client.currentScreen instanceof DriveTaskScreen){
                        double[] point=groundPoint(client);
                        ((dev.mujobots.client.mixin.MouseAccessor)client.mouse).mujobots$cursor(client.getWindow().getHandle(),
                            point[0]*client.getWindow().getWidth()/client.getWindow().getScaledWidth(),
                            point[1]*client.getWindow().getHeight()/client.getWindow().getScaledHeight());
                    }
                    if(stageTicks<4)return;
                    require(client.currentScreen instanceof DriveTaskScreen,"Only explicit command input opens the pointer");
                    commandPointerExplicit=true;capture(client,"drive-command-pointer.png");
                    var pointer=(DriveTaskScreen)client.currentScreen;
                    double[] point=groundPoint(client);
                    draftSequence=status.getLong("actionSequence");
                    pointer.mouseClicked(point[0],point[1],0);
                    DriveClient.COMMAND.setPressed(false);
                    pointer.keyReleased(InputUtil.fromTranslationKey(DriveClient.COMMAND.getBoundKeyTranslationKey()).getCode(),0,0);
                    pointer.mouseReleased(point[0],point[1],0);next();
                }
                case 21 -> {
                    if(stageTicks<5)return;
                    require(client.currentScreen==null,"Command release must close the pointer");
                    require("CHASE".equals(status.getString("mode"))&&status.getLong("actionSequence")==draftSequence,
                        "Cancelled draft must not replace the running task");
                    cancelledDraftKeptTask=true;
                    DriveClient.setVerificationInput(DrivePayload.FORWARD);next();
                }
                case 22 -> {
                    DriveClient.setVerificationInput(DrivePayload.FORWARD);
                    if(stageTicks<6)return;
                    require("MANUAL".equals(status.getString("mode"))&&status.getDouble("commandVx")>0,
                        "Fresh movement must cancel CHASE and apply movement without takeover key");
                    movementTookOver=true;capture(client,"drive-movement-takeover.png");
                    DriveClient.setVerificationInput(0);DriveClient.COMMAND.setPressed(true);next();
                }
                case 23 -> {
                    DriveClient.COMMAND.setPressed(true);
                    if(stageTicks<4)return;
                    require(client.currentScreen instanceof DriveTaskScreen,"Command must open again after release");
                    var pointer=(DriveTaskScreen)client.currentScreen;
                    double[] point=groundPoint(client);
                    pointer.mouseClicked(point[0],point[1],0);
                    int stop=InputUtil.fromTranslationKey(DriveClient.STOP.getBoundKeyTranslationKey()).getCode();
                    pointer.keyPressed(stop,0,0);
                    pointer.mouseReleased(point[0],point[1],0);
                    DriveClient.COMMAND.setPressed(false);next();
                }
                case 24 -> {
                    if(stageTicks<5)return;
                    require("WATCH".equals(status.getString("mode"))&&client.currentScreen==null,
                        "Stop must cancel the draft before residual mouse release");
                    stopCancelledDraft=true;
                    client.setScreen(new net.minecraft.client.gui.screen.ChatScreen(""));next();
                }
                case 25 -> {
                    if(stageTicks<3)return;
                    client.setScreen(null);next();
                }
                case 26 -> {
                    DriveClient.setVerificationInput(DrivePayload.FORWARD|DrivePayload.SNEAK);
                    if(stageTicks<6)return;
                    require("WATCH".equals(status.getString("mode"))&&allZero(s.command),
                        "Returning from chat must not resume held movement");
                    focusRequiredTakeover=true;DriveClient.takeover(robot);next();
                }
                case 27 -> {
                    if(!"MANUAL".equals(status.getString("mode")))return;
                    DriveClient.setVerificationInput(DrivePayload.FORWARD|DrivePayload.SNEAK);
                    if(stageTicks<20||pendingCaptures!=0)return;
                    DriveClient.setVerificationInput(0);
                    DriveClient.mouseTurn(DriveClient.headYaw()/.0025,(.4-DriveClient.headPitch())/.0025);
                    FootballBallEntity ball=null;
                    for(var entity:client.world.getEntities())if(entity instanceof FootballBallEntity candidate){ball=candidate;break;}
                    require(ball!=null,"Pose workflow needs the actual football");
                    poseTarget=new Vec3d(ball.getX()-1.3,-60,ball.getZ());
                    DriveClient.pose(poseTarget,0,.8,true);next();
                }
                case 28 -> {
                    if("pose".equals(status.getString("taskKind"))&&"CHASE".equals(status.getString("mode"))){
                        poseSequence=status.getLong("taskSequence");
                        if("braking".equals(status.getString("taskPhase"))&&!poseBrakingCaptured){
                            observe(status,"pose-braking");capture(client,"drive-pose-braking.png");poseBrakingCaptured=true;
                        }
                    }
                    if("completed".equals(status.getString("taskState"))&&status.getLong("taskSequence")==poseSequence&&poseSequence>0){
                        posePositionError=s.position.subtract(poseTarget).horizontalLength();
                        poseHeadingError=Math.abs(status.getDouble("headingError"));
                        poseActualSpeed=Math.hypot(status.getDouble("actualVx"),status.getDouble("actualVy"));
                        poseStableSeconds=status.getDouble("stableSeconds");
                        require(posePositionError<=.27&&poseHeadingError<=.12&&poseActualSpeed<=.18&&poseStableSeconds>=.6,
                            "Behind-ball pose must satisfy measured position, heading, speed and stability");
                        require("WATCH".equals(status.getString("mode")),"Pose completion must hold, not enable head-follow");
                        poseArrived=true;completedYaw=status.getDouble("bodyYaw");
                        observe(status,"pose-arrived");next();
                    }else if(stageTicks>850)throw new IllegalStateException("Behind-ball pose did not converge: "+status);
                }
                case 29 -> {
                    if(stageTicks<20)return;
                    require(Math.abs(Math.atan2(Math.sin(status.getDouble("bodyYaw")-completedYaw),Math.cos(status.getDouble("bodyYaw")-completedYaw)))<.15,
                        "Completed heading must not be undone by head-follow");
                    poseHeadingHeld=true;capture(client,"drive-pose-completed.png");
                    DriveClient.hudOptions().toggleCommand=true;DriveClient.saveHudOptions();
                    DriveClient.COMMAND.setPressed(true);next();
                }
                case 30 -> {
                    if(stageTicks<4)return;
                    require(client.currentScreen instanceof DriveTaskScreen,"Toggle press must open pointer");
                    DriveClient.COMMAND.setPressed(false);next();
                }
                case 31 -> {
                    if(stageTicks<4)return;
                    require(client.currentScreen instanceof DriveTaskScreen&&DriveClient.taskInputAllowed(),"Toggle release must keep pointer actionable");
                    toggleStayedOpen=true;
                    var pointer=(DriveTaskScreen)client.currentScreen;
                    net.minecraft.client.gui.widget.CheckboxWidget choice=null;
                    for(var element:pointer.children())if(element instanceof net.minecraft.client.gui.widget.CheckboxWidget box){choice=box;break;}
                    require(choice!=null,"Command pointer must expose the one-shot positioning checkbox");
                    double choiceX=choice.getX()+8,choiceY=choice.getY()+8;
                    pointer.mouseClicked(choiceX,choiceY,0);pointer.mouseReleased(choiceX,choiceY,0);
                    require(DriveClient.preciseRequested(),"One-shot positioning choice must be visible and selectable");
                    double[] point=groundPoint(client),end=headingPoint(client,point);
                    pointer.mouseClicked(point[0],point[1],0);
                    pointer.mouseDragged(end[0],end[1],0,end[0]-point[0],end[1]-point[1]);
                    require(pointer.moveHeading()!=null,"Left drag must create a world-heading draft");
                    ((dev.mujobots.client.mixin.MouseAccessor)client.mouse).mujobots$cursor(client.getWindow().getHandle(),
                        end[0]*client.getWindow().getWidth()/client.getWindow().getScaledWidth(),
                        end[1]*client.getWindow().getHeight()/client.getWindow().getScaledHeight());
                    poseDragEnd=end;
                    draftSequence=status.getLong("actionSequence");
                    stage=310;stageTicks=0;
                }
                case 310 -> {
                    if(stageTicks<4)return;
                    capture(client,"drive-pose-draft.png");
                    ((DriveTaskScreen)client.currentScreen).mouseReleased(poseDragEnd[0],poseDragEnd[1],0);
                    require(!DriveClient.preciseRequested(),"Precision choice must reset immediately after submission");
                    stage=32;stageTicks=0;
                }
                case 32 -> {
                    if(stageTicks<5)return;
                    require(status.getLong("actionSequence")>draftSequence&&"pose".equals(status.getString("taskKind"))
                        &&status.contains("targetHeading"),"Left-drag release must submit the pose payload");
                    require(status.getBoolean("preciseArrival"),"One-shot choice must explicitly request precise positioning");
                    precisionChoiceSubmitted=true;
                    poseGestureSubmitted=true;
                    var pointer=(DriveTaskScreen)client.currentScreen;
                    double[] point=groundPoint(client);pointer.mouseClicked(point[0],point[1],0);
                    draftSequence=status.getLong("actionSequence");
                    pointer.keyPressed(InputUtil.fromTranslationKey(DriveClient.COMMAND.getBoundKeyTranslationKey()).getCode(),0,0);
                    pointer.mouseReleased(point[0]+20,point[1],0);next();
                }
                case 33 -> {
                    if(stageTicks<3)return;
                    require(client.currentScreen==null,"Second toggle press must close pointer");
                    require(status.getLong("actionSequence")==draftSequence,"Toggle closure must cancel draft before same-frame mouse release");
                    toggleClosed=true;DriveClient.COMMAND.setPressed(false);next();
                }
                case 34 -> {
                    if(stageTicks<3)return;
                    DriveClient.COMMAND.setPressed(true);next();
                }
                case 35 -> {
                    if(stageTicks<3)return;
                    require(client.currentScreen instanceof DriveTaskScreen,"Toggle must reopen after release");
                    DriveClient.COMMAND.setPressed(false);
                    var pointer=(DriveTaskScreen)client.currentScreen;
                    double[] point=groundPoint(client);pointer.mouseClicked(point[0],point[1],0);
                    pointer.keyPressed(InputUtil.fromTranslationKey(DriveClient.STOP.getBoundKeyTranslationKey()).getCode(),0,0);
                    pointer.mouseReleased(point[0]+20,point[1],0);next();
                }
                case 36 -> {
                    if(stageTicks<5)return;
                    require(client.currentScreen==null&&"WATCH".equals(status.getString("mode")),
                        "Stop must unlatch toggle and reject residual pose release");
                    require("cancelled".equals(status.getString("terminalResult")),"Stopping pose reports cancellation, not completion");
                    toggleStopCancelled=true;
                    DriveClient.hudOptions().toggleCommand=false;DriveClient.saveHudOptions();
                    DriveClient.takeover(robot);next();
                }
                case 37 -> {
                    if(!"MANUAL".equals(status.getString("mode"))||stageTicks<10||pendingCaptures!=0)return;
                    DriveClient.mouseTurn(DriveClient.headYaw()/.0025,(.4-DriveClient.headPitch())/.0025);
                    DriveClient.pose(new Vec3d(-4,-60,-3),0,1);next();
                }
                case 38 -> {
                    if(!"reached".equals(status.getString("taskState"))||!"pose".equals(status.getString("taskKind"))){
                        if(stageTicks>550)throw new IllegalStateException("Flow staging pose did not arrive: "+status);
                        return;
                    }
                    DriveClient.chase(new Vec3d(-2,-60,-3),1.5);
                    require(DriveClient.pendingTarget()!=null,"First flowing goal needs a pending intent");
                    flowFirstSequence=DriveClient.pendingTarget().sequence();
                    DriveClient.COMMAND.setPressed(true);next();
                }
                case 39 -> {
                    DriveClient.COMMAND.setPressed(true);
                    if(flowDraftPoint==null&&client.currentScreen instanceof DriveTaskScreen pointer){
                        double[] point=forwardGroundPoint(client,-.5,-3);
                        if(point!=null){
                            pointer.mouseClicked(point[0],point[1],0);
                            flowDraftPoint=point;flowNextTarget=pointer.moveTarget();
                            ((dev.mujobots.client.mixin.MouseAccessor)client.mouse).mujobots$cursor(client.getWindow().getHandle(),
                                point[0]*client.getWindow().getWidth()/client.getWindow().getScaledWidth(),
                                point[1]*client.getWindow().getHeight()/client.getWindow().getScaledHeight());
                        }
                    }
                    if(status.getLong("taskSequence")==flowFirstSequence&&"reached".equals(status.getString("taskState"))){
                        require(flowDraftPoint!=null&&flowNextTarget!=null,"Next goal must be drafted while the robot is still approaching");
                        flowReachSpeed=status.getDouble("resultSpeed");flowReachStableSeconds=status.getDouble("resultStableSeconds");
                        require(flowReachSpeed>.18&&flowReachStableSeconds<.6,"Flow handoff must happen before physical settling");
                        observe(status,"flow-ready");handoffStarted=status.getDouble("nativeTime");
                        ((DriveTaskScreen)client.currentScreen).mouseReleased(flowDraftPoint[0],flowDraftPoint[1],0);
                        require(DriveClient.pendingTarget()!=null,"Pointer release must submit the followup immediately");
                        flowNextSequence=DriveClient.pendingTarget().sequence();
                        DriveClient.COMMAND.setPressed(false);next();
                    }else if(stageTicks>350)throw new IllegalStateException("First flowing goal did not arrive: "+status);
                }
                case 40 -> {
                    double elapsed=status.getDouble("nativeTime")-handoffStarted;
                    if(elapsed>0&&elapsed<=.5)
                        minimumHandoffSpeed=Math.min(minimumHandoffSpeed,Math.hypot(status.getDouble("actualVx"),status.getDouble("actualVy")));
                    if(status.getLong("taskSequence")==flowNextSequence&&status.getLong("appliedSequence")>=flowNextSequence){
                        if(handoffConfirmationTicks==0)handoffConfirmationTicks=stageTicks;
                        if(stageTicks>=4){flowHandoff=true;capture(client,"drive-flow-handoff.png");}
                    }
                    if(status.getLong("taskSequence")==flowNextSequence&&"reached".equals(status.getString("taskState"))){
                        require(flowHandoff&&minimumHandoffSpeed>.1,"Handoff must preserve measured motion, not stop and restart");
                        observe(status,"flow-second-reached");next();
                    }else if(stageTicks>350)throw new IllegalStateException("Flow followup did not arrive: "+status);
                }
                case 41 -> {
                    if(stageTicks<30||!status.getBoolean("motionSettled")){
                        if(stageTicks>120)throw new IllegalStateException("No-followup movement failed to stop naturally: "+status);
                        return;
                    }
                    require(allZero(s.command),"No followup means zero WALK after arrival");
                    require(s.position.subtract(flowNextTarget).horizontalLength()<.6,"Natural stop must remain near the destination");
                    flowNaturallyStopped=true;capture(client,"drive-flow-stopped.png");
                    watchBodyYaw=status.getDouble("bodyYaw");watchHeadYaw=status.getDouble("actualHeadYaw");
                    DriveClient.mouseTurn(-100,0);next();
                }
                case 42 -> {
                    if(stageTicks<25)return;
                    watchHeadYawChange=Math.abs(status.getDouble("actualHeadYaw")-watchHeadYaw);
                    watchBodyYawChange=Math.abs(Math.atan2(Math.sin(status.getDouble("bodyYaw")-watchBodyYaw),Math.cos(status.getDouble("bodyYaw")-watchBodyYaw)));
                    require(watchHeadYawChange>.1,"Stopped observation must still control the physical head");
                    require(allZero(s.command)&&Math.abs(status.getDouble("commandYaw"))<1e-9,
                        "Stopped observation cannot request head-follow body steering");
                    watchLookWithoutBodySteering=true;observe(status,"watch-look");capture(client,"drive-watch-look.png");
                    DriveClient.takeover(robot);next();
                }
                case 43 -> {
                    if(!"MANUAL".equals(status.getString("mode"))||stageTicks<10||pendingCaptures!=0)return;
                    finish(client,s);
                }
                default -> throw new IllegalStateException("Unknown stage "+stage);
            }
        }catch(Exception e){fail(client,e);}
    }
    private void setup(MinecraftClient client) {
        UUID player=client.player.getUuid();
        client.getServer().execute(()->{
            try {
                var p=client.getServer().getPlayerManager().getPlayer(player);var w=p.getServerWorld();
                for(var entity:w.iterateEntities())if(entity instanceof ControllableRobot||entity instanceof FootballBallEntity)entity.discard();
                var field=dev.minearena.arena.ArenaScene.build(w,new BlockPos(0,-60,0));
                serverPitchState=w.getBlockState(new BlockPos(1,-61,1)).toString();
                serverGoalState=w.getBlockState(new BlockPos(11,-60,2)).toString();
                Vec3d from=field.corner(),staging=field.fieldPosition(-1,.1);
                double yaw=Math.atan2(-(staging.z-from.z),staging.x-from.x);
                var robot=dev.mujobots.api.RobotRegistry.spawnLive(w,"t2",from,(float)(-90-Math.toDegrees(yaw)));
                var ball=new FootballBallEntity(dev.mujobots.MujoBots.BALL,w);
                ball.setPosition(field.ballCenter(FootballBallEntity.RADIUS));w.spawnEntity(ball);
                p.changeGameMode(net.minecraft.world.GameMode.CREATIVE);
                p.teleport(w,-10.5,-60,-3.5,180,12);
                snapshot=new Snapshot(robot.getUuid(),robot.getPos(),robot.physicsSteps(),robot.uprightCosine(),
                    robot.walkCommand(),robot.controlSource()!=null,"",0,0);
            }catch(Exception e){failure=e.toString();}
        });
    }
    private void requestSnapshot(MinecraftClient client) {
        if(!mode.equals("reload")&&snapshot==null)return;
        if(queued)return;queued=true;
        UUID wanted=robotId==null&&snapshot!=null?snapshot.robot:robotId;
        if(mode.equals("reload"))wanted=UUID.fromString(previous.get("robotUuid").getAsString());
        final UUID selected=wanted;
        var dimension=client.world.getRegistryKey();
        client.getServer().execute(()->{
            try {
                var w=client.getServer().getWorld(dimension);
                double impulse=0,speed=0;
                for(var entity:w.iterateEntities())if(entity instanceof FootballBallEntity ball){
                    impulse=ball.footImpulse();double[] v=ball.nativeMotion();speed=Math.sqrt(v[7]*v[7]+v[8]*v[8]+v[9]*v[9]);break;
                }
                for(var e:w.iterateEntities())if(e instanceof ControllableRobot r&&e instanceof PhysicalRobot body&&(selected==null||selected.equals(e.getUuid()))) {
                    FootballTask task=FootballTask.get(e);
                    snapshot=new Snapshot(e.getUuid(),e.getPos(),body.physicsSteps(),body.uprightCosine(),body.walkCommand(),r.controlSource()!=null,
                        task==null?"":task.state().name(),impulse,speed);break;
                }
            }catch(Exception e){failure=e.toString();}
            finally{queued=false;}
        });
    }
    private static Entity find(MinecraftClient client,UUID id) {
        for(var e:client.world.getEntities())if(e instanceof ControllableRobot&&id.equals(e.getUuid()))return e;
        return null;
    }
    private static double[] groundPoint(MinecraftClient client) {
        double width=client.getWindow().getScaledWidth(),height=client.getWindow().getScaledHeight();
        for(double y:new double[]{.65,.8,.95})for(double x:new double[]{.5,.35,.65}){
            DriveClient.updateTarget(width*x,height*y);
            if(DriveClient.groundPreview()!=null)return new double[]{width*x,height*y};
        }
        throw new IllegalStateException("Pointer camera must expose real ground for cancellation check");
    }
    private static double[] headingPoint(MinecraftClient client,double[] start){
        DriveClient.updateTarget(start[0],start[1]);Vec3d point=DriveClient.groundPreview();
        for(double offset:new double[]{40,-40,80,-80}) {
            double x=start[0]+offset;
            if(x<8||x>client.getWindow().getScaledWidth()-8)continue;
            DriveClient.updateTarget(x,start[1]);
            if(DriveClient.groundPreview()!=null&&DriveClient.groundPreview().subtract(point).horizontalLength()>.3)
                return new double[]{x,start[1]};
        }
        throw new IllegalStateException("Pose drag needs two visible ground points");
    }
    private static double[] forwardGroundPoint(MinecraftClient client,double minimumX,double targetZ){
        double width=client.getWindow().getScaledWidth(),height=client.getWindow().getScaledHeight();
        for(double y:new double[]{.6,.55,.5,.45,.65,.7})for(double x:new double[]{.5,.45,.55,.4,.6}){
            DriveClient.updateTarget(width*x,height*y);
            Vec3d point=DriveClient.groundPreview();
            if(point!=null&&point.x>minimumX&&point.x<6&&Math.abs(point.z-targetZ)<1.2)
                return new double[]{width*x,height*y};
        }
        return null;
    }
    private void capture(MinecraftClient client,String name) {
        if(screenshots.contains(name))return;screenshots.add(name);pendingCaptures++;
        ScreenshotRecorder.saveScreenshot(client.runDirectory,name,client.getFramebuffer(),ignored->client.execute(()->pendingCaptures--));
    }
    private void observe(NbtCompound status,String phase) {
        JsonObject out=new JsonObject();out.addProperty("phase",phase);
        for(String key:List.of("commandVx","commandVy","commandYaw","actualVx","actualVy","upright","headYaw","headPitch","targetDistance","headingError","stableSeconds",
            "resultSpeed","resultStableSeconds","resultDistance","resultHeadingError","resultNativeTime","motionStableSeconds","bodyYaw","actualYawRate"))out.addProperty(key,status.getDouble(key));
        out.addProperty("preciseArrival",status.getBoolean("preciseArrival"));
        out.addProperty("taskSequence",status.getLong("taskSequence"));out.addProperty("taskState",status.getString("taskState"));
        out.addProperty("mode",status.getString("mode"));out.addProperty("appliedSequence",status.getLong("appliedSequence"));observations.add(out);
    }
    private void finish(MinecraftClient client,Snapshot s)throws Exception {
        JsonObject out=new JsonObject();out.addProperty("status","passed");out.addProperty("mode",mode);
        out.addProperty("robotUuid",s.robot.toString());out.addProperty("physicsSteps",s.steps);out.addProperty("manualDistanceMetres",manualDistance);
        out.addProperty("chaseAcknowledged",chaseAcknowledged);out.addProperty("chaseArrived",chaseArrived);
        out.addProperty("remappedTakeoverInterrupted",interrupted);out.addProperty("releasedStops",released);out.addProperty("leftStops",left);
        out.addProperty("reloadPassed",reloadPassed);out.add("observations",observations);
        out.addProperty("headFollowYawChangeRadians",headFollowYawChange);
        out.addProperty("saveWhileDriverActive",s.externalOwner);
        out.addProperty("playerShootApplied",shotApplied);out.addProperty("playerShootPhysicalContact",shotContact);
        out.addProperty("playerShootImpulseNewtonSeconds",shotImpulse);out.addProperty("playerShootMaximumBallSpeed",maximumShotBallSpeed);
        out.addProperty("playerShootSkippedUnavailable",shotUnavailable);
        out.addProperty("neckDidNotOpenPointer",neckDidNotOpenPointer);
        out.addProperty("neckAtPhysicalLimit",neckAtPhysicalLimit);
        out.addProperty("neckObservedYaw",neckObservedYaw);
        out.addProperty("neckRequestedYaw",neckRequestedYaw);
        out.addProperty("commandPointerExplicit",commandPointerExplicit);
        out.addProperty("cancelledDraftKeptTask",cancelledDraftKeptTask);
        out.addProperty("movementTookOver",movementTookOver);
        out.addProperty("stopCancelledDraft",stopCancelledDraft);
        out.addProperty("focusRequiredTakeover",focusRequiredTakeover);
        out.addProperty("poseArrived",poseArrived);out.addProperty("poseHeadingHeld",poseHeadingHeld);
        out.addProperty("poseGestureSubmitted",poseGestureSubmitted);out.addProperty("poseSequence",poseSequence);
        out.addProperty("posePositionErrorMetres",posePositionError);out.addProperty("poseHeadingErrorRadians",poseHeadingError);
        out.addProperty("poseActualSpeedMetresPerSecond",poseActualSpeed);out.addProperty("poseStableSeconds",poseStableSeconds);
        out.addProperty("toggleStayedOpen",toggleStayedOpen);out.addProperty("toggleClosed",toggleClosed);
        out.addProperty("toggleStopCancelled",toggleStopCancelled);
        out.addProperty("ordinaryReachWithoutDwell",ordinaryReachWithoutDwell);out.addProperty("ordinaryReachSpeed",ordinaryReachSpeed);
        out.addProperty("ordinaryStableSeconds",ordinaryStableSeconds);out.addProperty("precisionChoiceSubmitted",precisionChoiceSubmitted);
        out.addProperty("flowHandoff",flowHandoff);out.addProperty("flowNaturallyStopped",flowNaturallyStopped);
        out.addProperty("flowReachSpeed",flowReachSpeed);out.addProperty("flowReachStableSeconds",flowReachStableSeconds);
        out.addProperty("minimumHandoffSpeed",Double.isFinite(minimumHandoffSpeed)?minimumHandoffSpeed:0);
        out.addProperty("handoffConfirmationClientTicks",handoffConfirmationTicks);
        out.addProperty("watchLookWithoutBodySteering",watchLookWithoutBodySteering);
        out.addProperty("watchBodyYawChangeRadians",watchBodyYawChange);out.addProperty("watchHeadYawChangeRadians",watchHeadYawChange);
        out.addProperty("clientPitchState",client.world.getBlockState(new BlockPos(1,-61,1)).toString());
        out.addProperty("clientGoalState",client.world.getBlockState(new BlockPos(11,-60,2)).toString());
        out.addProperty("serverPitchState",serverPitchState);out.addProperty("serverGoalState",serverGoalState);
        JsonArray images=new JsonArray();screenshots.forEach(images::add);out.add("screenshots",images);
        out.addProperty("inputEvidence","Synthetic configured intents through production client/payload/server/policy path, not OS keyboard automation");
        out.addProperty("cameraEvidence","Actual framebuffer from the running Minecraft client; manual visual inspection required separately");
        Files.writeString(receipt(client,mode),out.toString());
        finished=true;client.scheduleStop();
    }
    private void fail(MinecraftClient client,Exception problem) {
        if(finished)return;finished=true;
        try {
            JsonObject out=new JsonObject();out.addProperty("status","failed");out.addProperty("mode",mode);out.addProperty("stage",stage);out.addProperty("error",problem.toString());
            Files.writeString(receipt(client,mode),out.toString());
        }catch(Exception ignored){}
        problem.printStackTrace();client.scheduleStop();
    }
    private static Path receipt(MinecraftClient client,String mode){return client.runDirectory.toPath().resolve("drive-client-"+mode+".json");}
    private void next(){stage++;stageTicks=0;}
    private static boolean close(double a,double b){return Math.abs(a-b)<1e-6;}
    private static boolean allZero(double[] values){for(double v:values)if(Math.abs(v)>1e-9)return false;return true;}
    private static void require(boolean condition,String message){if(!condition)throw new IllegalStateException(message);}
}
