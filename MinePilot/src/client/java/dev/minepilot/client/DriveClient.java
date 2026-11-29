package dev.minepilot.client;

import dev.minepilot.client.drone.DroneClient;
import dev.minepilot.control.DrivePayload;
import dev.minepilot.control.DriveGoalPayload;
import dev.minepilot.control.DriveStatusPayload;
import dev.mujobots.entity.FootballBallEntity;
import dev.mujobots.api.ControllableRobot;
import dev.mujobots.api.PhysicalRobot;
import dev.mujobots.api.client.ScriptedInput;
import dev.mujobots.drone.DroneEntity;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientEntityEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.entity.Entity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.text.Text;
import net.minecraft.util.Util;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import org.joml.Vector4f;
import org.lwjgl.glfw.GLFW;

/** Client intent and display only. The server acknowledges every control transition. */
public final class DriveClient {
    public static final KeyBinding TAKEOVER = key("takeover", GLFW.GLFW_KEY_R);
    public static final KeyBinding LEAVE = key("leave", GLFW.GLFW_KEY_G);
    public static final KeyBinding FASTER = key("faster", GLFW.GLFW_KEY_EQUAL);
    public static final KeyBinding SLOWER = key("slower", GLFW.GLFW_KEY_MINUS);
    public static final KeyBinding RECOVER = key("recover", GLFW.GLFW_KEY_H);
    public static final KeyBinding STOP = key("stop", GLFW.GLFW_KEY_X);
    public static final KeyBinding SETTINGS = key("settings", GLFW.GLFW_KEY_F8);
    public static final KeyBinding COMMAND = key("command", GLFW.GLFW_KEY_LEFT_ALT);
    private static int selectedId = -1;
    private static long sequence, knownSession;
    private static double headYaw, headPitch = .45, chaseSpeed = 1.5, shotSpeed = 3;
    private static double previousBodyYaw = Double.NaN;
    private static boolean releasedForFocus, discardMouseDelta;
    private static String localFeedback = "";
    private static long feedbackUntil;
    private static final DriveRequestTracker REQUEST = new DriveRequestTracker();
    private static final DriveInteractionState INTERACTION = new DriveInteractionState();
    private static final DriveHudOptions HUD = new DriveHudOptions();
    private static final java.nio.file.Path HUD_PATH = FabricLoader.getInstance().getConfigDir().resolve("minepilot-hud.properties");
    private static Vec3d preview;
    /** Ground endpoint used by CHASE and by the right-drag shot arrow. */
    private static Vec3d groundPreview;
    /** Ball currently under the reticle, independent from the ground endpoint. */
    private static Vec3d shotTarget;
    private static FootballBallEntity previewBall;
    private static org.joml.Matrix4f viewProjection;
    private static Vec3d renderCamera = Vec3d.ZERO;
    private static final java.util.Map<Integer,NbtCompound> STATUS=new java.util.HashMap<>();
    private static final java.util.Map<KeyBinding,Boolean> ACTION_DOWN=new java.util.IdentityHashMap<>();
    private static Integer verificationInput;
    private static net.minecraft.client.world.ClientWorld statusWorld;
    private static String acknowledgedMode="";
    public record PendingTarget(long sequence,Vec3d point,Double heading,java.util.UUID ball,double speed,boolean precise) {}
    private static PendingTarget pendingTarget;
    private static PendingTarget rejectedTarget;
    private static long rejectedUntil;
    private static boolean resultUnknown;

    private DriveClient() {}
    private static KeyBinding key(String id, int code) {
        return new KeyBinding("key.minepilot."+id, InputUtil.Type.KEYSYM, code, "category.minepilot");
    }
    public static void install() {
        try { HUD.load(HUD_PATH); }
        catch (java.io.IOException | IllegalArgumentException failure) {
            org.slf4j.LoggerFactory.getLogger("MinePilot").warn("Cannot load HUD options; using defaults", failure);
        }
        ClientPlayNetworking.registerGlobalReceiver(DriveStatusPayload.ID,(payload,context)->context.client().execute(()->{
            if(statusWorld!=context.client().world){STATUS.clear();statusWorld=context.client().world;}
            if(payload.status().getLong("session")==0){
                STATUS.remove(payload.robotId());
                if(payload.robotId()==selectedId)resetSession();
            }
            else {
                NbtCompound previous=STATUS.get(payload.robotId());
                if(previous!=null&&previous.getLong("session")==payload.status().getLong("session")
                    &&(previous.getLong("requestedSequence")>payload.status().getLong("requestedSequence")
                    ||previous.getLong("worldSubsteps")>payload.status().getLong("worldSubsteps")))return;
                STATUS.put(payload.robotId(),payload.status().copy());
            }
        }));
        KeyBindingHelper.registerKeyBinding(TAKEOVER); KeyBindingHelper.registerKeyBinding(LEAVE);
        KeyBindingHelper.registerKeyBinding(FASTER); KeyBindingHelper.registerKeyBinding(SLOWER); KeyBindingHelper.registerKeyBinding(RECOVER);
        KeyBindingHelper.registerKeyBinding(STOP); KeyBindingHelper.registerKeyBinding(SETTINGS);
        KeyBindingHelper.registerKeyBinding(COMMAND);
        ClientTickEvents.END_CLIENT_TICK.register(DriveClient::tick);
        ClientEntityEvents.ENTITY_UNLOAD.register((entity,world)->{
            STATUS.remove(entity.getId());
            if(entity.getId()==selectedId)resetSession();
        });
        HudRenderCallback.EVENT.register(DriveHud::render);
        WorldRenderEvents.AFTER_ENTITIES.register(context -> {
            viewProjection = new org.joml.Matrix4f(context.projectionMatrix()).mul(context.positionMatrix());
            renderCamera = context.camera().getPos();
            MinecraftClient client=MinecraftClient.getInstance();
            if (!client.options.hudHidden && HUD.markers
                && (client.currentScreen==null||client.currentScreen instanceof DriveTaskScreen))
                DriveMarkers.render(context);
        });
    }
    public static NbtCompound status(Entity robot){return STATUS.getOrDefault(robot.getId(),new NbtCompound());}
    /** The robot entity this player drives, acknowledged by the server; always a {@link ControllableRobot}. */
    public static Entity activeRobot(MinecraftClient client) {
        if (client.world == null || client.player == null) return null;
        Entity vehicle=client.player.getVehicle();
        if (vehicle instanceof ControllableRobot) {
            NbtCompound acknowledged=status(vehicle);
            if(client.player.getUuidAsString().equals(acknowledged.getString("owner"))&&acknowledged.getLong("session")!=0)return vehicle;
        }
        Entity selected = client.world.getEntityById(selectedId);
        if (selected instanceof ControllableRobot && client.player.getUuidAsString().equals(DriveClient.status(selected).getString("owner"))
            && DriveClient.status(selected).getLong("session")!=0) return selected;
        return null;
    }
    /** Native-body view for rendering, or null for robots without one. */
    public static PhysicalRobot body(Entity robot){return robot instanceof PhysicalRobot physical?physical:null;}
    /** Missing status keys mean an older server: assume the skill exists and let the server decide. */
    public static boolean headAvailable(Entity robot){NbtCompound s=status(robot);return !s.contains("headAvailable")||s.getBoolean("headAvailable");}
    public static boolean shootAvailable(Entity robot){NbtCompound s=status(robot);return !s.contains("shootAvailable")||s.getBoolean("shootAvailable");}
    public static boolean recoveryAvailable(Entity robot){NbtCompound s=status(robot);return !s.contains("recoveryAvailable")||s.getBoolean("recoveryAvailable");}
    public static boolean driving() { return activeRobot(MinecraftClient.getInstance()) != null; }
    /** Scripted input has no OS focus on locked capture desktops. */
    public static boolean inputFocused(MinecraftClient client) {
        return DriveInputFocus.accepts(client.isWindowFocused(),
            FabricLoader.getInstance().isModLoaded("mujobots") && ScriptedInput.active());
    }
    public static boolean manual() {
        Entity robot=activeRobot(MinecraftClient.getInstance());
        return robot!=null && "MANUAL".equals(DriveClient.status(robot).getString("mode"));
    }
    public static boolean headControl() {
        Entity robot=activeRobot(MinecraftClient.getInstance());
        if(robot==null||releasedForFocus)return false;
        String mode=status(robot).getString("mode");
        return !protectedBody(status(robot))&&("MANUAL".equals(mode)||"CHASE".equals(mode)||"SHOOT".equals(mode)||"WATCH".equals(mode));
    }
    public static boolean firstPerson(Entity robot) {
        MinecraftClient client=MinecraftClient.getInstance();
        return activeRobot(client)==robot && client.options.getPerspective().isFirstPerson();
    }
    public static String feedback() {
        return resultUnknown?text("feedback.minepilot.timeout"):
            REQUEST.pending()||Util.getMeasuringTimeMs()<feedbackUntil?localFeedback:"";
    }
    public static void feedback(String text){localFeedback=text;feedbackUntil=Util.getMeasuringTimeMs()+6_000;}
    public static String text(String key,Object... args){return Text.translatable(key,args).getString();}
    static DriveHudOptions hudOptions(){return HUD;}
    static void saveHudOptions(){
        try { HUD.save(HUD_PATH); }
        catch(java.io.IOException failure){
            org.slf4j.LoggerFactory.getLogger("MinePilot").warn("Cannot save HUD options",failure);
            if(MinecraftClient.getInstance().player!=null)
                MinecraftClient.getInstance().player.sendMessage(Text.translatable("hud.minepilot.save_failed"),false);
        }
    }
    public static void openSettings(){
        MinecraftClient client=MinecraftClient.getInstance();
        if(driving()){release();releasedForFocus=true;}
        client.setScreen(new DriveSettingsScreen(client.currentScreen));
    }
    public static double headYaw() { return headYaw; }
    public static double headPitch() { return headPitch; }
    public static double chaseSpeed() { return chaseSpeed; }
    public static double shotSpeed() { return shotSpeed; }
    public static Vec3d preview() { return preview; }
    public static Vec3d groundPreview() { return groundPreview; }
    public static Vec3d shotTarget() { return shotTarget; }
    public static FootballBallEntity previewBall() { return previewBall; }
    public static boolean commandPointer() {
        return INTERACTION.pointerOpen() && MinecraftClient.getInstance().currentScreen instanceof DriveTaskScreen;
    }
    public static boolean shotDragging() {
        return MinecraftClient.getInstance().currentScreen instanceof DriveTaskScreen screen && screen.shotDragging();
    }
    public static FootballBallEntity draftBall() {
        return MinecraftClient.getInstance().currentScreen instanceof DriveTaskScreen screen && screen.dragBall()!=null
            ?screen.dragBall():previewBall;
    }
    public static Vec3d draftTarget() {
        return MinecraftClient.getInstance().currentScreen instanceof DriveTaskScreen screen && screen.moveTarget()!=null
            ?screen.moveTarget():groundPreview;
    }
    public static Double draftHeading(){
        return MinecraftClient.getInstance().currentScreen instanceof DriveTaskScreen screen?screen.moveHeading():null;
    }
    public static boolean preciseRequested(){
        return MinecraftClient.getInstance().currentScreen instanceof DriveTaskScreen screen&&screen.preciseGoal();
    }
    public static PendingTarget pendingTarget(){return REQUEST.pending()?pendingTarget:null;}
    public static PendingTarget rejectedTarget(){return Util.getMeasuringTimeMs()<rejectedUntil?rejectedTarget:null;}
    public static FootballBallEntity activeShotBall(Entity robot) {
        NbtCompound s=status(robot);
        MinecraftClient client=MinecraftClient.getInstance();
        if(!"SHOOT".equals(s.getString("mode"))||!s.containsUuid("ballUuid")||client.world==null)return null;
        var uuid=s.getUuid("ballUuid");
        for(Entity entity:client.world.getEntities())if(entity instanceof FootballBallEntity ball&&uuid.equals(ball.getUuid()))return ball;
        return null;
    }
    static boolean protectedBody(NbtCompound state) {
        String recovery=state.getString("recoveryState");
        return state.getBoolean("recoveryOwnsBody")||!recovery.isEmpty()&&!"READY".equals(recovery);
    }
    private static boolean pressed(KeyBinding binding) {
        if(binding.isUnbound())return false;
        var key=KeyBindingHelper.getBoundKeyOf(binding);
        long window=MinecraftClient.getInstance().getWindow().getHandle();
        boolean physical=key.getCategory()==InputUtil.Type.MOUSE
            ?GLFW.glfwGetMouseButton(window,key.getCode())==GLFW.GLFW_PRESS
            :key.getCategory()==InputUtil.Type.KEYSYM&&InputUtil.isKeyPressed(window,key.getCode());
        return binding.isPressed()||physical;
    }
    private static int movementKeys(MinecraftClient client) {
        if(verificationInput!=null)return verificationInput;
        int keys=0;
        if(pressed(client.options.forwardKey))keys|=DrivePayload.FORWARD;
        if(pressed(client.options.backKey))keys|=DrivePayload.BACK;
        if(pressed(client.options.leftKey))keys|=DrivePayload.LEFT;
        if(pressed(client.options.rightKey))keys|=DrivePayload.RIGHT;
        if(pressed(client.options.sprintKey))keys|=DrivePayload.SPRINT;
        if(pressed(client.options.sneakKey))keys|=DrivePayload.SNEAK;
        return keys;
    }
    public static boolean taskInputAllowed() {
        MinecraftClient client=MinecraftClient.getInstance();
        Entity robot=activeRobot(client);
        return commandPointer()&&(HUD.toggleCommand||pressed(COMMAND))&&(inputFocused(client)||verificationInput!=null)&&!releasedForFocus&&!resultUnknown
            &&robot!=null&&!protectedBody(status(robot))&&!pressed(STOP)&&!pressed(LEAVE)
            &&!pressed(TAKEOVER)&&!pressed(RECOVER)&&!pressed(SETTINGS)
            &&!INTERACTION.freshMovement(movementKeys(client));
    }
    public static boolean commandConflicts(MinecraftClient client) {
        return bindingConflicts(client,COMMAND);
    }
    private static boolean bindingConflicts(MinecraftClient client,KeyBinding action) {
        if(action.isUnbound())return false;
        for(KeyBinding binding:client.options.allKeys)
            if(binding!=action&&!binding.isUnbound()
                &&action.getBoundKeyTranslationKey().equals(binding.getBoundKeyTranslationKey()))return true;
        return false;
    }
    private static void clearPreview() {
        preview=null;groundPreview=null;previewBall=null;shotTarget=null;
    }
    private static void closeTaskPointer() {
        MinecraftClient client=MinecraftClient.getInstance();
        if(client.currentScreen instanceof DriveTaskScreen screen){
            screen.cancelDraft();client.setScreen(null);client.mouse.lockCursor();
        }
        discardMouseDelta=true;clearPreview();
    }
    public static void cancelPointer() {
        INTERACTION.block();closeTaskPointer();
    }
    public static boolean consumeMouseReset() {
        boolean reset=discardMouseDelta;discardMouseDelta=false;return reset;
    }
    public static void pointerMovement(int key,int scan) {
        MinecraftClient client=MinecraftClient.getInstance();
        int keys=movementKeys(client);
        if(client.options.forwardKey.matchesKey(key,scan))keys|=DrivePayload.FORWARD;
        if(client.options.backKey.matchesKey(key,scan))keys|=DrivePayload.BACK;
        if(client.options.leftKey.matchesKey(key,scan))keys|=DrivePayload.LEFT;
        if(client.options.rightKey.matchesKey(key,scan))keys|=DrivePayload.RIGHT;
        if((keys&15)==0)return;
        Entity robot=activeRobot(client);
        if(robot==null)return;
        var decision=INTERACTION.update(pressed(COMMAND),keys,manual(),protectedBody(status(robot)),HUD.toggleCommand);
        if(decision.transition()==DriveInteractionState.Transition.TAKEOVER)takeoverWithInput(robot,keys);
        else if(decision.transition()==DriveInteractionState.Transition.CLOSE_POINTER)closeTaskPointer();
    }
    public static void pointerCommandPressed(){
        MinecraftClient client=MinecraftClient.getInstance();
        Entity robot=activeRobot(client);
        if(robot==null||!HUD.toggleCommand)return;
        var decision=INTERACTION.update(true,movementKeys(client),manual(),protectedBody(status(robot)),true);
        if(decision.transition()==DriveInteractionState.Transition.TAKEOVER)takeoverWithInput(robot,decision.keys());
        else if(decision.transition()==DriveInteractionState.Transition.CLOSE_POINTER)closeTaskPointer();
    }
    public static boolean mouseCommand(int button,int action) {
        MinecraftClient client=MinecraftClient.getInstance();
        client.options.attackKey.setPressed(false);consume(client.options.attackKey);
        client.options.useKey.setPressed(false);consume(client.options.useKey);
        for(KeyBinding binding:new KeyBinding[]{COMMAND,LEAVE,STOP,SETTINGS,TAKEOVER,RECOVER,FASTER,SLOWER})
            if(binding.matchesMouse(button))binding.setPressed(action!=0);
        if(action!=1)return false;
        if(COMMAND.matchesMouse(button)&&HUD.toggleCommand&&commandPointer()){
            pointerCommandPressed();return true;
        }
        if(LEAVE.matchesMouse(button))leave();
        else if(STOP.matchesMouse(button))release();
        else if(SETTINGS.matchesMouse(button))openSettings();
        else if(TAKEOVER.matchesMouse(button))takeoverTarget(MinecraftClient.getInstance());
        else if(RECOVER.matchesMouse(button))recover();
        else if(FASTER.matchesMouse(button))adjustSpeed(1);
        else if(SLOWER.matchesMouse(button))adjustSpeed(-1);
        else return false;
        return true;
    }

    public static void takeover(Entity robot) {
        boolean alreadyDriving=driving();
        selectedId=robot.getId();
        if (!alreadyDriving) {headYaw=0;headPitch=.45;previousBodyYaw=Double.NaN;acknowledgedMode="";}
        INTERACTION.block();
        takeoverWithInput(robot,0);
    }
    private static void takeoverWithInput(Entity robot,int keys) {
        if(protectedBody(status(robot))){
            cancelPointer();feedback(text("reason.minepilot.body_protected"));return;
        }
        NbtCompound state=status(robot);
        if(state.contains("actualHeadYaw"))headYaw=state.getDouble("actualHeadYaw");
        if(state.contains("actualHeadPitch"))headPitch=state.getDouble("actualHeadPitch");
        previousBodyYaw=Double.NaN;
        send(robot,DrivePayload.MANUAL,keys,Vec3d.ZERO,-1,0);track(robot,"manual");
        releasedForFocus=false;resultUnknown=false;
        MinecraftClient client=MinecraftClient.getInstance();
        closeTaskPointer();
        client.options.attackKey.setPressed(false);consume(client.options.attackKey);
        client.options.useKey.setPressed(false);consume(client.options.useKey);
        client.mouse.lockCursor();
    }
    public static void leave() {
        if (DroneClient.controlling()) {
            DroneClient.leave();
            return;
        }
        MinecraftClient client=MinecraftClient.getInstance();
        Entity robot=activeRobot(client);
        if (robot!=null) send(robot,DrivePayload.LEAVE,0,Vec3d.ZERO,-1,0);
        resetSession();
        if (client.currentScreen instanceof DriveTaskScreen) client.setScreen(null);
        feedback(text("feedback.minepilot.left"));
    }
    public static void recover() {
        Entity robot=activeRobot(MinecraftClient.getInstance());
        if(robot==null)return;
        cancelPointer();
        send(robot,DrivePayload.RECOVER,0,Vec3d.ZERO,-1,0);
        track(robot,"recover");
    }
    public static void release() {
        Entity robot=activeRobot(MinecraftClient.getInstance());
        if(robot!=null) {send(robot,DrivePayload.WATCH,0,Vec3d.ZERO,-1,0);track(robot,"stop");}
        cancelPointer();
    }
    public static void chase(Vec3d point,double speed) {
        chase(point,speed,false);
    }
    public static void chase(Vec3d point,double speed,boolean precise){
        goal(point,null,speed,precise);
    }
    public static void pose(Vec3d point,double heading,double speed){
        pose(point,heading,speed,false);
    }
    public static void pose(Vec3d point,double heading,double speed,boolean precise){
        goal(point,heading,speed,precise);
    }
    private static void goal(Vec3d point,Double heading,double speed,boolean precise){
        Entity robot=activeRobot(MinecraftClient.getInstance());
        if(robot==null||resultUnknown)return;
        NbtCompound state=status(robot);
        if(state.getInt("interactionVersion")<3||!state.getBoolean("arrivalModesAvailable")
            ||!ClientPlayNetworking.canSend(DriveGoalPayload.ID)){
            feedback(text("reason.minepilot.arrival_modes_unavailable"));return;
        }
        if(heading!=null&&!state.getBoolean("poseAvailable")){
            feedback(text("reason.minepilot.pose_unavailable"));return;
        }
        ClientPlayNetworking.send(new DriveGoalPayload(intent(robot,DrivePayload.CHASE,0,point,-1,speed),
            heading!=null,heading==null?0:heading,precise));
        track(robot,precise?"settle":heading==null?"chase":"pose");
        pendingTarget=new PendingTarget(sequence,point,heading,null,speed,precise);
        INTERACTION.suppressMovement(movementKeys(MinecraftClient.getInstance()));
    }
    public static void shoot(FootballBallEntity ball,double speed) {
        var camera=MinecraftClient.getInstance().gameRenderer.getCamera();
        var forward=camera.getHorizontalPlane();
        Vec3d target=ball.getPos().add(forward.x*12,0,forward.z*12);
        shoot(ball,target,speed);
    }
    public static void shoot(FootballBallEntity ball,Vec3d directionTarget,double speed) {
        Entity robot=activeRobot(MinecraftClient.getInstance());
        if(robot==null||resultUnknown)return;
        if(!shootAvailable(robot)){feedback(text("feedback.minepilot.shoot_unavailable"));return;}
        send(robot,DrivePayload.SHOOT,0,directionTarget,ball.getId(),speed);
        track(robot,"shoot");
        pendingTarget=new PendingTarget(sequence,directionTarget,null,ball.getUuid(),speed,false);
        INTERACTION.suppressMovement(movementKeys(MinecraftClient.getInstance()));
    }
    public static void sendInput(int keys) {
        Entity robot=activeRobot(MinecraftClient.getInstance());
        if(robot!=null) send(robot,DrivePayload.KEEP,keys,Vec3d.ZERO,-1,0);
    }
    /** Explicit synthetic input for the one bounded, opt-in own-world acceptance. */
    public static void setVerificationInput(Integer keys) {
        MinecraftClient client=MinecraftClient.getInstance();
        if(keys!=null){
            if(!"verify".equals(System.getProperty("minepilot.driveSmoke"))||client.getServer()==null)
                throw new IllegalStateException("Synthetic input requires the dedicated driving verification");
            java.nio.file.Path expected=client.runDirectory.toPath().resolve("saves/MinePilot AR Verification").toAbsolutePath().normalize();
            java.nio.file.Path actual=client.getServer().getSavePath(net.minecraft.util.WorldSavePath.ROOT).toAbsolutePath().normalize();
            if(!expected.equals(actual))throw new IllegalStateException("Synthetic input refused outside its verification save");
        }
        verificationInput=keys;
    }
    private static void send(Entity robot,int action,int keys,Vec3d point,int ballId,double speed) {
        ClientPlayNetworking.send(intent(robot,action,keys,point,ballId,speed));
    }
    private static DrivePayload intent(Entity robot,int action,int keys,Vec3d point,int ballId,double speed){
        NbtCompound status=DriveClient.status(robot);
        long session=status.getLong("session");
        if(session!=knownSession){knownSession=session;sequence=Math.max(sequence,status.getLong("requestedSequence"));}
        return new DrivePayload(robot.getId(),session,++sequence,action,keys,
            headYaw,headPitch,point.x,point.y,point.z,ballId,speed);
    }
    public static void mouseTurn(double dx,double dy) {
        Entity robot=activeRobot(MinecraftClient.getInstance());
        if(robot==null)return;
        String mode=status(robot).getString("mode");
        if(protectedBody(status(robot))||!"MANUAL".equals(mode)&&!"CHASE".equals(mode)&&!"SHOOT".equals(mode)&&!"WATCH".equals(mode))return;
        headYaw=clamp(headYaw-dx*.0025,-1.2,1.2);
        headPitch=clamp(headPitch+dy*.0025,-.65,.7);
    }
    public static void adjustSpeed(double direction) {
        boolean ball=shotDragging();
        if(ball)shotSpeed=clamp(shotSpeed+direction*.5,1,9);
        else chaseSpeed=clamp(chaseSpeed+direction*.15,.15,3);
        feedback(text(ball?"feedback.minepilot.shot_speed":"feedback.minepilot.chase_speed",format(ball?shotSpeed:chaseSpeed)));
    }
    private static boolean consume(KeyBinding binding) {
        boolean queued=false;
        while(binding.wasPressed())queued=true;
        boolean down=pressed(binding);
        boolean wasDown=Boolean.TRUE.equals(ACTION_DOWN.put(binding,down));
        return queued||down&&!wasDown;
    }
    private static void tick(MinecraftClient client) {
        if(client.world==null||client.player==null){
            resetSession();STATUS.clear();statusWorld=null;verificationInput=null;viewProjection=null;return;
        }
        if(statusWorld!=null&&statusWorld!=client.world){STATUS.clear();resetSession();statusWorld=client.world;}
        boolean leave=consume(LEAVE),stop=consume(STOP),takeover=consume(TAKEOVER);
        boolean recover=consume(RECOVER),settings=consume(SETTINGS);
        boolean faster=consume(FASTER),slower=consume(SLOWER);
        consume(COMMAND);
        if(DroneClient.controlling()){
            if(client.currentScreen==null) {
                if(leave) leave();
                else if(takeover) client.player.sendMessage(Text.translatable("message.minepilot.operator_busy"),true);
            }
            return;
        }
        Entity robot=activeRobot(client);
        boolean worldInput=(inputFocused(client)||verificationInput!=null)
            &&(client.currentScreen==null||client.currentScreen instanceof DriveTaskScreen);
        if(robot==null){
            if(knownSession!=0)resetSession();
            if(worldInput&&takeover)takeoverTarget(client);
            else if(worldInput&&settings)openSettings();
            return;
        }
        selectedId=robot.getId();
        NbtCompound status=DriveClient.status(robot);
        String mode=status.getString("mode");
        if(REQUEST.update(status.getLong("session"),
            status.contains("actionSequence")?status.getLong("actionSequence"):-1,
            status.getString("actionResult"),status.getLong("appliedSequence"),Util.getMeasuringTimeMs())){
            String action=text("action.minepilot."+REQUEST.action());
            switch(REQUEST.phase()){
                case RECEIVED -> feedback(text("feedback.minepilot.received",action));
                case APPLIED -> {
                    feedback(text("feedback.minepilot.accepted",action));
                    feedbackUntil=Util.getMeasuringTimeMs()+1_200;
                }
                case REJECTED -> {
                    if("manual".equals(REQUEST.action()))INTERACTION.block();
                    rejectedTarget=pendingTarget;rejectedUntil=Util.getMeasuringTimeMs()+3_000;pendingTarget=null;
                    feedback(text("reason.minepilot."+REQUEST.result()));
                }
                case TIMED_OUT -> {
                    resultUnknown=true;cancelPointer();pendingTarget=null;
                    send(robot,DrivePayload.WATCH,0,Vec3d.ZERO,-1,0);
                    feedback(text("feedback.minepilot.timeout"));
                }
                case SUPERSEDED -> feedback("");
                default -> { }
            }
        }
        if(REQUEST.updateTask(status.getLong("session"),status.getLong("taskSequence"),status.getString("taskState"))
            &&!REQUEST.pending()&&REQUEST.phase()!=DriveRequestTracker.Phase.REJECTED&&!resultUnknown){
            switch(REQUEST.taskState()){
                case "completed" -> feedback(text("feedback.minepilot.arrived"));
                case "reached" -> {
                    feedback(text("feedback.minepilot.reached"));
                    feedbackUntil=Util.getMeasuringTimeMs()+1_200;
                }
                case "interrupted" -> feedback(text("feedback.minepilot.task_interrupted"));
                case "unknown" -> feedback(text("feedback.minepilot.task_unknown"));
                default -> { }
            }
        }
        if(!mode.equals(acknowledgedMode)){
            String previousMode=acknowledgedMode;
            acknowledgedMode=mode;
            if("MANUAL".equals(mode)){
                if("CHASE".equals(previousMode)||"SHOOT".equals(previousMode)){
                    previousBodyYaw=Double.NaN;headYaw=status.getDouble("headYaw");headPitch=status.getDouble("headPitch");
                }
                if(!REQUEST.pending())feedback(text("feedback.minepilot.manual"));
            }
        }
        if(status.getLong("session")!=knownSession){
            knownSession=status.getLong("session");sequence=Math.max(sequence,status.getLong("requestedSequence"));
            headYaw=status.getDouble("headYaw");headPitch=status.getDouble("headPitch");
        }
        if(!worldInput){
            if(!releasedForFocus){release();releasedForFocus=true;}
            else INTERACTION.block();
            return;
        }
        if(leave){leave();return;}
        if(settings){openSettings();return;}
        if(stop){release();return;}
        if(takeover){takeoverTarget(client);return;}
        if(recover){recover();return;}
        if(releasedForFocus){INTERACTION.block();sendInput(0);return;}
        if(faster)adjustSpeed(1);
        if(slower)adjustSpeed(-1);

        int keys=movementKeys(client);
        boolean manual="MANUAL".equals(mode)||REQUEST.pending()&&"manual".equals(REQUEST.action());
        var decision=INTERACTION.update(pressed(COMMAND),keys,manual,protectedBody(status),HUD.toggleCommand);
        switch(decision.transition()){
            case TAKEOVER -> {takeoverWithInput(robot,decision.keys());return;}
            case OPEN_POINTER -> {
                if(resultUnknown){
                    INTERACTION.block();feedback(text("feedback.minepilot.timeout"));
                }else if(commandConflicts(client)){
                    INTERACTION.block();feedback(text("feedback.minepilot.command_conflict"));
                }else{
                    if(manual){send(robot,DrivePayload.WATCH,0,Vec3d.ZERO,-1,0);track(robot,"stop");}
                    discardMouseDelta=true;
                    client.setScreen(new DriveTaskScreen());
                }
            }
            case CLOSE_POINTER -> closeTaskPointer();
            default -> { }
        }
        if(!commandPointer())clearPreview();
        if(!manual||commandPointer()){sendInput(0);return;}
        double body=bodyYaw(robot);
        if(Double.isFinite(previousBodyYaw))headYaw=clamp(headYaw-wrap(body-previousBodyYaw),-1.2,1.2);
        previousBodyYaw=body;
        sendInput(decision.keys());
    }
    public static void takeoverTarget(MinecraftClient client) {
        if(client.currentScreen!=null&&!(client.currentScreen instanceof DriveTaskScreen))return;
        if(takeoverConflicts(client)){
            feedback(text("feedback.minepilot.key_conflict"));
            if(client.player!=null)client.player.sendMessage(Text.translatable("feedback.minepilot.key_conflict"),true);
            return;
        }
        Entity target=findTakeoverTarget(client);
        if (target instanceof DroneEntity drone) {
            DroneClient.takeOver(drone);
            return;
        }
        if(target!=null)takeover(target);
        else feedback(text("feedback.minepilot.aim_robot",TAKEOVER.getBoundKeyLocalizedText()));
    }
    public static boolean takeoverConflicts(MinecraftClient client){
        return bindingConflicts(client,TAKEOVER);
    }
    public static Entity findTakeoverTarget(MinecraftClient client) {
        Entity robot=activeRobot(client);
        return robot!=null?robot:aimedDevice(client);
    }
    public static Entity aimedRobot(MinecraftClient client){
        if(client.player==null||client.world==null||client.currentScreen!=null)return null;
        if(client.crosshairTarget instanceof EntityHitResult hit&&hit.getEntity() instanceof ControllableRobot
            &&client.player.squaredDistanceTo(hit.getEntity())<=36)return hit.getEntity();
        return null;
    }
    static Entity aimedDevice(MinecraftClient client) {
        Entity robot=aimedRobot(client);
        if(robot!=null)return robot;
        if(client.player!=null&&client.world!=null&&client.currentScreen==null
            &&client.crosshairTarget instanceof EntityHitResult hit&&hit.getEntity() instanceof DroneEntity
            &&client.player.squaredDistanceTo(hit.getEntity())<=36)return hit.getEntity();
        return null;
    }
    public static void updateTarget(double x,double y) {
        MinecraftClient client=MinecraftClient.getInstance();
        clearPreview();
        if(client.world==null||client.player==null||viewProjection==null)return;
        double width=client.getWindow().getScaledWidth(),height=client.getWindow().getScaledHeight();
        org.joml.Matrix4f inverse=new org.joml.Matrix4f(viewProjection).invert();
        Vector4f a=new Vector4f((float)(2*x/width-1),(float)(1-2*y/height),-1,1).mul(inverse);
        Vector4f b=new Vector4f((float)(2*x/width-1),(float)(1-2*y/height),1,1).mul(inverse);
        a.div(a.w);b.div(b.w);
        Vec3d origin=renderCamera.add(a.x,a.y,a.z);
        Vec3d direction=new Vec3d(b.x-a.x,b.y-a.y,b.z-a.z).normalize();
        Vec3d end=origin.add(direction.multiply(64));
        BlockHitResult ground=client.world.raycast(new RaycastContext(origin,end,RaycastContext.ShapeType.COLLIDER,RaycastContext.FluidHandling.NONE,client.player));
        double nearest=ground.getType()==HitResult.Type.MISS?64:origin.distanceTo(ground.getPos());
        if(ground.getType()!=HitResult.Type.MISS && ground.getSide()==net.minecraft.util.math.Direction.UP){
            groundPreview=ground.getPos();preview=groundPreview;
        }
        for(Entity entity:client.world.getEntities())if(entity instanceof FootballBallEntity ball){
            var sample=ball.renderSample(client.getRenderTickCounter().getTickDelta(true));
            if(sample==null)continue;
            Vec3d center=new Vec3d(sample.rootX(),sample.rootY(),sample.rootZ());
            double along=center.subtract(origin).dotProduct(direction);
            if(along>0&&along<nearest&&origin.add(direction.multiply(along)).distanceTo(center)<.22){
                nearest=along;previewBall=ball;shotTarget=center;
                // Keep the ground endpoint even when the entity is under the
                // crosshair. This is what lets left click remain CHASE.
                if(groundPreview==null)preview=center;
            }
        }
    }
    private static void track(Entity robot,String action){
        long session=status(robot).getLong("session");
        REQUEST.clearRequest();pendingTarget=null;rejectedTarget=null;rejectedUntil=0;
        if(session!=0)REQUEST.begin(session,sequence,action,Util.getMeasuringTimeMs());
        feedback(text("feedback.minepilot.requesting",text("action.minepilot."+action)));
    }
    private static void resetSession(){
        selectedId=-1;knownSession=0;acknowledgedMode="";previousBodyYaw=Double.NaN;
        releasedForFocus=false;cancelPointer();
        REQUEST.clear();pendingTarget=null;rejectedTarget=null;rejectedUntil=0;resultUnknown=false;localFeedback="";feedbackUntil=0;
    }
    static double bodyYaw(Entity robot){
        PhysicalRobot body=body(robot);
        if(body==null)return -Math.toRadians(robot.getYaw()+90);
        var sample=body.renderSample(MinecraftClient.getInstance().getRenderTickCounter().getTickDelta(true));
        int root=body.bodyIndex(body.rootBody());
        if(sample==null||root<0)return 0;
        var forward=sample.rotation(root).transform(new org.joml.Vector3f(1,0,0));
        return Math.atan2(-forward.z,forward.x);
    }
    public static String format(double value){return String.format(java.util.Locale.ROOT,"%.2f",value);}
    private static double wrap(double v){return Math.atan2(Math.sin(v),Math.cos(v));}
    private static double clamp(double value,double min,double max){return Math.max(min,Math.min(max,value));}
}
