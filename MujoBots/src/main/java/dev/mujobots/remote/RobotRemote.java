package dev.mujobots.remote;

import dev.mujobots.api.*;
import dev.mujobots.entity.FootballBallEntity;
import dev.mujobots.entity.RobotEntity;
import dev.mujobots.item.RobotItems;
import dev.mujocraft.api.RobotModel;
import dev.mujocraft.physics.MjcfLayout;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtList;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/** A non-passenger, short-lived control lease. All state is confined to the server thread. */
public final class RobotRemote implements RobotControlSource {
    private static final AtomicLong NEXT=new AtomicLong(System.nanoTime());
    private static final Map<UUID,RobotRemote> OPEN=new HashMap<>();
    private static final Map<UUID,UUID> SELECTED=new HashMap<>();
    private static final int TIMEOUT=12,RANGE=32;
    private final ServerPlayerEntity owner;
    private final RobotEntity robot;
    private final long session=NEXT.incrementAndGet();
    private long sequence=-1,actionSequence=-1,lastInput;
    private double forward,lateral,turn,headYaw,headPitch;
    private FootballRequest football;
    private String result="",closedReason="";
    private boolean closed,viewJoints;
    private RobotModel jointModel;
    private MjcfLayout jointLayout;

    private RobotRemote(ServerPlayerEntity owner,RobotEntity robot) {
        this.owner=owner;this.robot=robot;lastInput=robot.getWorld().getTime();
        var observation=robot.observation();headYaw=observation.headYaw();headPitch=observation.headPitch();
    }
    public static void install() {
        PayloadTypeRegistry.playC2S().register(RemoteInputPayload.ID,RemoteInputPayload.CODEC);
        PayloadTypeRegistry.playS2C().register(RemoteStatusPayload.ID,RemoteStatusPayload.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(RemoteInputPayload.ID,(packet,context)->context.server().execute(()->{
            var remote=OPEN.get(context.player().getUuid());
            if(remote!=null)remote.receive(packet);
        }));
        ServerTickEvents.END_SERVER_TICK.register(server->{
            for(var remote:List.copyOf(OPEN.values()))remote.tick();
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler,server)->{close(handler.player,"disconnected");SELECTED.remove(handler.player.getUuid());});
        ServerLifecycleEvents.SERVER_STOPPING.register(server->{
            for(var remote:List.copyOf(OPEN.values()))remote.close("disconnected");
            OPEN.clear();
            SELECTED.clear();
        });
    }
    public static RobotRemote current(ServerPlayerEntity player){return OPEN.get(player.getUuid());}
    public static boolean isControlling(ServerPlayerEntity player) {
        var remote=current(player);
        return remote!=null&&remote.owner==player&&remote.owns();
    }
    public static boolean open(ServerPlayerEntity player,RobotEntity robot) {
        if(!ServerPlayNetworking.canSend(player,RemoteStatusPayload.ID)) {
            player.sendMessage(Text.translatable("remote.mujobots.feedback.incompatible"),true);return false;
        }
        return openSession(player,robot)!=null;
    }
    public static RobotRemote openSession(ServerPlayerEntity player,RobotEntity robot) {
        if(!canReach(player,robot)) {
            player.sendMessage(Text.translatable("remote.mujobots.feedback.unavailable"),true);return null;
        }
        close(player,"closed");
        var remote=new RobotRemote(player,robot);OPEN.put(player.getUuid(),remote);SELECTED.put(player.getUuid(),robot.getUuid());remote.publish(true);return remote;
    }
    public static boolean reopen(ServerPlayerEntity player) {
        var id=SELECTED.get(player.getUuid());
        return id!=null&&player.getServerWorld().getEntity(id) instanceof RobotEntity robot&&open(player,robot);
    }
    public static void close(ServerPlayerEntity player,String reason) {
        var remote=current(player);if(remote!=null)remote.close(reason);
    }
    private static boolean holding(ServerPlayerEntity p) {
        return p.getMainHandStack().isOf(RobotItems.REMOTE)||p.getOffHandStack().isOf(RobotItems.REMOTE);
    }
    private static boolean canReach(ServerPlayerEntity p,RobotEntity r) {
        return holding(p)&&p.isAlive()&&!p.isSpectator()&&!p.isDisconnected()&&r.isAlive()&&r.packAvailable()
            &&p.getWorld()==r.getWorld()&&p.squaredDistanceTo(r)<=RANGE*RANGE;
    }
    private boolean owns(){return robot.controlSource()==this;}
    private void stop(){forward=lateral=turn=0;football=null;if(owns())robot.stopMotion();}
    private void disconnect(String reason){stop();if(owns())robot.releaseControl(reason);}
    private void close(String reason) {
        if(closed)return;
        disconnect(reason);closed=true;closedReason=reason;
        OPEN.remove(owner.getUuid(),this);publish(false);
    }
    public void receive(RemoteInputPayload p) {
        if(closed||p.session()!=session||p.sequence()<=sequence)return;
        if(!canReach(owner,robot)){close("unavailable");return;}
        if(p.action()<0||p.action()>RemoteInputPayload.HIDE_JOINTS||!RemoteControls.validInput(p.forward(),p.lateral(),p.turn(),p.headYaw(),p.headPitch())
            ||!Double.isFinite(p.heading())||!Double.isFinite(p.speed())||p.speed()<0)return;
        sequence=p.sequence();lastInput=robot.getWorld().getTime();
        if(p.action()==RemoteInputPayload.CLOSE){close("closed");return;}
        if(p.action()==RemoteInputPayload.SHOW_JOINTS||p.action()==RemoteInputPayload.HIDE_JOINTS){
            viewJoints=p.action()==RemoteInputPayload.SHOW_JOINTS;return;
        }
        if(p.action()!=RemoteInputPayload.KEEP){actionSequence=p.sequence();result="accepted";}
        switch(p.action()) {
            case RemoteInputPayload.CONNECT -> {
                if(dev.mujobots.drone.DroneControl.isPiloting(owner)||owner.getVehicle() instanceof ControllableRobot)
                    result="operator_busy";
                else {
                    if(!owns()&&!robot.claimControl(this))result="busy";
                    stop();
                }
            }
            case RemoteInputPayload.DISCONNECT -> disconnect("released");
            case RemoteInputPayload.STOP -> {if(owns())stop();else result="not_connected";}
            case RemoteInputPayload.RECOVER -> {
                if(!owns())result="not_connected";
                else if(!robot.capabilities().recovery())result="unsupported";
                else {stop();if(!robot.requestRecovery())result="recovery_unavailable";}
            }
            case RemoteInputPayload.FOOTBALL -> requestFootball(p);
            case RemoteInputPayload.KEEP -> {
                if(owns()) {
                    if(football!=null&&(p.forward()!=0||p.lateral()!=0||p.turn()!=0))stop();
                    forward=p.forward();lateral=p.lateral();turn=p.turn();
                    var c=robot.capabilities();
                    headYaw=Math.clamp(p.headYaw(),c.minimumHeadYaw(),c.maximumHeadYaw());
                    headPitch=Math.clamp(p.headPitch(),c.minimumHeadPitch(),c.maximumHeadPitch());
                }
            }
            default -> {}
        }
        if(p.action()!=RemoteInputPayload.KEEP||!viewJoints)publish(false);
    }
    private void requestFootball(RemoteInputPayload p) {
        if(!owns()){result="not_connected";return;}
        FootballAction action;
        try{action=FootballAction.valueOf(p.skill().toUpperCase(Locale.ROOT));}
        catch(IllegalArgumentException failure){result="unsupported";return;}
        var speed=robot.footballCapabilities().actions().get(action);
        if(speed==null){result="unsupported";return;}
        if(!(owner.getServerWorld().getEntityById(p.ball()) instanceof FootballBallEntity ball)||ball.isRemoved()||ball.squaredDistanceTo(robot)>16*16){
            result="ball_unavailable";return;
        }
        if(!RobotCommandRules.motionAllowed(robot.getUuid())||!RobotCommandRules.ballTaskAllowed(robot.getUuid())){
            result="rules";return;
        }
        if(robot.recoveryStatus().ownsBody()){result="recovery_busy";return;}
        stop();
        football=new FootballRequest(action,ball.getUuid(),robot.observation().yaw()+Math.toRadians(Math.clamp(p.heading(),-180,180)),speed.clamp(p.speed()),0);
        // The native control context acknowledges provider admission on its next step.
        result="pending_skill";
    }
    public void tick() {
        if(closed)return;
        if(!canReach(owner,robot)){close("unavailable");return;}
        if(robot.getWorld().getTime()-lastInput>TIMEOUT) {
            if(owns()){disconnect("timeout");result="timeout";}
            if(robot.getWorld().getTime()-lastInput>100){close("timeout");return;}
        }
        if(robot.getWorld().getTime()%(viewJoints?2:5)==0)publish(false);
    }
    @Override public void beforeStep(RobotControlContext context) {
        if(closed||!canReach(owner,robot)||robot.getWorld().getTime()-lastInput>TIMEOUT){
            disconnect("timeout");return;
        }
        var c=robot.capabilities();
        if(!robot.recoveryStatus().ownsBody()&&(c.maximumHeadYaw()>c.minimumHeadYaw()||c.maximumHeadPitch()>c.minimumHeadPitch()))
            context.head(headYaw,headPitch);
        if(football!=null){
            if(context.ball(football.ball())==null||!RobotCommandRules.motionAllowed(robot.getUuid())
                ||!RobotCommandRules.ballTaskAllowed(robot.getUuid())||robot.recoveryStatus().ownsBody()){
                stop();result="rules";
            }else {
                boolean accepted=context.football(football);
                if(result.equals("pending_skill"))result=accepted?"accepted":"rejected";
                if(accepted)return;
                stop();
            }
        }
        context.walk(RemoteControls.axis(forward,c.minimumForward(),c.maximumForward()),
            RemoteControls.axis(lateral,-c.maximumLateral(),c.maximumLateral()),RemoteControls.axis(turn,-c.maximumYawRate(),c.maximumYawRate()));
    }
    @Override public void released(String reason){forward=lateral=turn=0;football=null;}
    public NbtCompound snapshot() {
        NbtCompound n=new NbtCompound();n.putLong("session",session);n.putInt("entity",robot.getId());n.putUuid("robotUuid",robot.getUuid());
        n.putString("robot",robot.robotId());n.putString("motion",robot.motionProfile());n.putBoolean("closed",closed);n.putString("reason",closedReason);
        n.putBoolean("connected",owns());n.putBoolean("busy",robot.controlSource()!=null&&!owns());n.putDouble("distance",Math.sqrt(owner.squaredDistanceTo(robot)));
        n.putLong("actionSequence",actionSequence);n.putString("result",result);
        n.putBoolean("motionAllowed",RobotCommandRules.motionAllowed(robot.getUuid()));
        n.putBoolean("ballAllowed",RobotCommandRules.ballTaskAllowed(robot.getUuid()));
        n.putBoolean("skillActive",robot.ballSkillActive());
        n.putBoolean("jointView",true);
        if(robot.packAvailable()){
            var o=robot.observation();
            n.putDouble("vx",o.localVx());n.putDouble("vy",o.localVy());n.putDouble("headYaw",o.headYaw());n.putDouble("headPitch",o.headPitch());
            if(viewJoints&&!closed&&o.proprioception()!=null){
                var model=robot.model();
                if(model!=jointModel){
                    jointLayout=MjcfLayout.read("<mujoco/>",new RobotModel[]{model});
                    jointModel=model;
                }
                n.put("joints",RemoteJointState.encode(o,robot.recordingLayout().joints(),model,jointLayout));
            }
            var recovery=robot.recoveryStatus();n.putString("recovery",recovery.state().name());
            n.putBoolean("canRecover",recovery.available());n.putBoolean("recovering",recovery.ownsBody());
        }
        NbtList controls=new NbtList();
        for(var c:RemoteControls.of(robot.capabilities(),robot.footballCapabilities())){
            NbtCompound row=new NbtCompound();row.putString("id",c.id());row.putDouble("min",c.minimum());row.putDouble("max",c.maximum());controls.add(row);
        }
        n.put("controls",controls);
        NbtList balls=new NbtList();
        if(!robot.footballCapabilities().actions().isEmpty()) {
            var nearby=owner.getServerWorld().getEntitiesByClass(FootballBallEntity.class,robot.getBoundingBox().expand(16),
                ball->!ball.isRemoved()&&ball.squaredDistanceTo(robot)<=16*16);
            nearby.sort(Comparator.comparingInt(FootballBallEntity::getId));
            for(var ball:nearby.stream().limit(16).toList()){
                NbtCompound row=new NbtCompound();row.putInt("id",ball.getId());row.putUuid("uuid",ball.getUuid());row.putDouble("distance",Math.sqrt(ball.squaredDistanceTo(robot)));balls.add(row);
            }
        }
        n.put("balls",balls);return n;
    }
    private void publish(boolean open) {
        if(!ServerPlayNetworking.canSend(owner,RemoteStatusPayload.ID))return;
        var n=snapshot();n.putBoolean("open",open);ServerPlayNetworking.send(owner,new RemoteStatusPayload(n));
    }
}
