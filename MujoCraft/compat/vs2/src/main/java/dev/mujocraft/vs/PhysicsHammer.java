package dev.mujocraft.vs;

import dev.mujocraft.api.Impulsable;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemGroups;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3d;
import org.valkyrienskies.core.api.ships.LoadedServerShip;
import org.valkyrienskies.mod.common.VSGameUtilsKt;

/**
 * 1.20.1 port of MuJoCraft's Physics Hammer (main module: dev.mujocraft.item.PhysicsTools).
 * Attack a MuJoCo body (its invisible hitbox) or a VS ship block: an impulse is applied at the hit
 * point along the view direction, scaled by target mass and swing charge. The hammer never breaks blocks.
 */
public final class PhysicsHammer {
    public static final Item HAMMER = new Item(new Item.Settings().maxCount(1));
    /** Velocity change (m/s) for a gentle sneak tap and for a fully charged swing (same as the main module). */
    private static final double TAP_DV = .6, FULL_DV = 3.5;
    private static final double REACH = 6;

    private PhysicsHammer() {}

    static void register() {
        Registry.register(Registries.ITEM, new Identifier("mujocraft_vs", "physics_hammer"), HAMMER);
        ItemGroupEvents.modifyEntriesEvent(ItemGroups.TOOLS).register(entries -> entries.add(HAMMER));
        AttackEntityCallback.EVENT.register((player, world, hand, entity, hit) -> {
            if (!player.getStackInHand(hand).isOf(HAMMER) || !(world instanceof ServerWorld server)) return ActionResult.PASS;
            Impulsable target = entity instanceof Impulsable direct ? direct : MujoCraftVs.bodyTarget(server, entity);
            if (target == null) return ActionResult.PASS;
            Box box = entity.getBoundingBox();
            Vec3d eye = player.getEyePos();
            Vec3d point = box.raycast(eye, eye.add(player.getRotationVec(1f).multiply(REACH))).orElse(box.getCenter());
            strike(player, server, target, point);
            return ActionResult.SUCCESS;
        });
        AttackBlockCallback.EVENT.register((player, world, hand, pos, direction) -> {
            if (!player.getStackInHand(hand).isOf(HAMMER)) return ActionResult.PASS;
            // Accept on both sides: the client skips block breaking, the server receives the hit.
            if (world instanceof ServerWorld server) {
                LoadedServerShip ship = VSGameUtilsKt.getLoadedShipManagingPos(server, pos);
                if (ship != null) strike(player, server, new ShipTarget(ship), shipHitPoint(ship, pos, direction));
            }
            return ActionResult.SUCCESS;
        });
    }

    /** World position of the centre of the struck face of a ship block. */
    private static Vec3d shipHitPoint(LoadedServerShip ship, BlockPos pos, Direction face) {
        Vector3d local = new Vector3d(pos.getX() + .5 + .5 * face.getOffsetX(), pos.getY() + .5 + .5 * face.getOffsetY(),
            pos.getZ() + .5 + .5 * face.getOffsetZ());
        Vector3d world = ship.getTransform().getShipToWorld().transformPosition(local);
        return new Vec3d(world.x, world.y, world.z);
    }

    /** Server thread. Returns the applied impulse (N·s) for diagnostics. */
    public static Vec3d strike(PlayerEntity player, ServerWorld world, Impulsable target, Vec3d point) {
        float charge = player.getAttackCooldownProgress(.5f);
        player.resetLastAttackedTicks();
        double dv = player.isSneaking() ? TAP_DV : TAP_DV + (FULL_DV - TAP_DV) * charge * charge;
        Vec3d impulse = player.getRotationVec(1f).multiply(target.impulseMass() * dv);
        target.applyImpulse(impulse, point);
        boolean heavy = charge > .9f && !player.isSneaking();
        world.playSound(null, point.x, point.y, point.z, heavy ? SoundEvents.BLOCK_ANVIL_LAND : SoundEvents.ENTITY_PLAYER_ATTACK_WEAK,
            SoundCategory.PLAYERS, heavy ? .6f : 1f, .9f + .2f * charge);
        world.spawnParticles(ParticleTypes.CRIT, point.x, point.y, point.z, 6 + (int) (14 * charge), .15, .15, .15, .3);
        MujoCraftVs.LOGGER.info("Physics hammer: {} N·s on {} at {}", impulse, target, point);
        return impulse;
    }
}
