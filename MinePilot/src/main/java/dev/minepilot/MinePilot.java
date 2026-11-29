package dev.minepilot;
import dev.minepilot.control.DroneTakeoverPayload;
import dev.minepilot.control.RobotDrive;
import dev.mujobots.api.ControllableRobot;
import dev.mujobots.drone.DroneControl;
import dev.mujobots.drone.DroneEntity;
import net.minecraft.entity.Entity;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.server.command.CommandManager;
import net.minecraft.command.argument.EntityArgumentType;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.entity.projectile.ProjectileUtil;

/** Player interaction layer; machine assets, controllers and physics remain in MujoBots. */
public final class MinePilot implements ModInitializer {
    @Override public void onInitialize() {
        RobotDrive.register();
        DroneTakeoverPayload.register();
        dev.minepilot.bridge.LocalBridge.register();
        dev.minepilot.testing.BridgeE2eFixture.install();
        UseEntityCallback.EVENT.register((player,world,hand,entity,hit)-> {
            if(hand!=Hand.MAIN_HAND||player.isSpectator()) return ActionResult.PASS;
            if(entity instanceof DroneEntity) {
                if(player.isSneaking()) return ActionResult.PASS;
            } else if(!(entity instanceof ControllableRobot)||!player.getMainHandStack().isEmpty()) return ActionResult.PASS;
            if(player instanceof ServerPlayerEntity serverPlayer) acquire(entity,serverPlayer);
            return ActionResult.SUCCESS;
        });
        CommandRegistrationCallback.EVENT.register((dispatcher,access,environment)->dispatcher.register(CommandManager.literal("minepilot")
            .then(CommandManager.literal("drive").executes(context->{
                ServerPlayerEntity player=context.getSource().getPlayerOrThrow();
                Entity target=player.getVehicle() instanceof ControllableRobot?player.getVehicle():null;
                if(target==null){
                    var eye=player.getEyePos();var ray=player.getRotationVec(1).multiply(6);
                    double distance=eye.squaredDistanceTo(player.raycast(6,1,false).getPos());
                    EntityHitResult hit=ProjectileUtil.raycast(player,eye,eye.add(ray),
                        player.getBoundingBox().stretch(ray).expand(1),e->(e instanceof ControllableRobot||e instanceof DroneEntity)&&!e.isRemoved(),distance);
                    if(hit!=null)target=hit.getEntity();
                }
                if(target==null) {player.sendMessage(Text.translatable("message.minepilot.drive_aim"),true);return 0;}
                return acquire(target,player)?1:0;
            }).then(CommandManager.argument("target",EntityArgumentType.entity()).requires(source->source.hasPermissionLevel(2))
                .executes(context->acquire(EntityArgumentType.getEntity(context,"target"),context.getSource().getPlayerOrThrow())?1:0)))
            .then(CommandManager.literal("leave").executes(context->{
                ServerPlayerEntity player=context.getSource().getPlayerOrThrow();
                if(DroneControl.leave(player)) return 1;
                if(player.getVehicle() instanceof ControllableRobot robot) {robot.releaseControl("Driver left");player.stopRiding();return 1;}
                return 0;
            }))));
    }

    private static boolean acquire(Entity target, ServerPlayerEntity player) {
        if (target instanceof DroneEntity drone) return DroneControl.connect(player, drone);
        if (target instanceof ControllableRobot) return RobotDrive.acquire(target, player);
        player.sendMessage(Text.translatable("message.minepilot.drive_aim"), true);
        return false;
    }
}
