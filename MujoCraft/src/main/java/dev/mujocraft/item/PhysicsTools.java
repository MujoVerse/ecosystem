package dev.mujocraft.item;

import dev.mujocraft.api.Impulsable;
import dev.mujocraft.world.AssemblyService;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemGroups;
import net.minecraft.particle.DustParticleEffect;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Normal-play physics tools.
 * <ul>
 *   <li><b>Physics hammer</b>: attack any {@link Impulsable} (MuJoCo structures, robots). The impulse
 *       is applied at the hit point along the view, scaled by target mass and swing charge.</li>
 *   <li><b>Assembly wand</b>: attack a block = corner A, use on a block = corner B,
 *       sneak + use = turn the selected blocks into one MuJoCo rigid body.</li>
 * </ul>
 */
public final class PhysicsTools {
    public static final Item HAMMER = Registry.register(Registries.ITEM, Identifier.of("mujocraft", "physics_hammer"),
        new HammerItem(new Item.Settings().maxCount(1)));
    /** Per-hammer strength levels (use: up, sneak + use: down), stored in the stack's custom data. */
    static final double[] STRENGTH = {.25, .5, 1, 2, 4};
    static final int DEFAULT_LEVEL = 2;
    public static final Item WAND = Registry.register(Registries.ITEM, Identifier.of("mujocraft", "assembly_wand"),
        new Item(new Item.Settings().maxCount(1)) {
            @Override public void appendTooltip(net.minecraft.item.ItemStack stack, TooltipContext context,
                                                java.util.List<Text> tooltip, net.minecraft.item.tooltip.TooltipType type) {
                tooltip.add(Text.translatable("tooltip.mujocraft.assembly_wand.use").formatted(net.minecraft.util.Formatting.GRAY));
                tooltip.add(Text.translatable("tooltip.mujocraft.assembly_wand.assemble").formatted(net.minecraft.util.Formatting.GRAY));
            }
        });

    /**
     * Velocity change (m/s) given to a 40 kg target (a humanoid robot) by a sneak tap and by a fully
     * charged swing. Heavier targets get less, falling with mass^(1/4): a full swing moves a 700 kg
     * block ~0.5 m/s and only rocks a multi-tonne building — knocking those over needs a real cause.
     */
    private static final double TAP_DV = .3, FULL_DV = 1.0, REFERENCE_MASS = 40;
    /** Survival selections are capped; creative players may assemble up to the engine limit. */
    private static final int SURVIVAL_MAX_BLOCKS = 512;
    private static final double REACH = 6;
    private static final Map<UUID, BlockPos[]> SELECTIONS = new HashMap<>();
    private static final DustParticleEffect CORNER = new DustParticleEffect(new Vector3f(.12f, .8f, .75f), 1.2f);

    private PhysicsTools() {}

    public static void init() {
        ItemGroupEvents.modifyEntriesEvent(ItemGroups.TOOLS).register(entries -> { entries.add(HAMMER); entries.add(WAND); });
        AttackEntityCallback.EVENT.register((player, world, hand, entity, hit) -> {
            if (!player.getStackInHand(hand).isOf(HAMMER) || !(entity instanceof Impulsable target)) return ActionResult.PASS;
            if (world instanceof ServerWorld server) strike(player, server, entity, target, player.getStackInHand(hand));
            return ActionResult.SUCCESS;
        });
        AttackBlockCallback.EVENT.register((player, world, hand, pos, direction) -> {
            if (!player.getStackInHand(hand).isOf(WAND)) return ActionResult.PASS;
            if (!world.isClient) select(player, (ServerWorld) world, pos, 0);
            return ActionResult.SUCCESS;
        });
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (!player.getStackInHand(hand).isOf(WAND)) return ActionResult.PASS;
            if (world.isClient) return ActionResult.SUCCESS;
            if (player.isSneaking()) assemble(player, (ServerWorld) world);
            else select(player, (ServerWorld) world, hit.getBlockPos(), 1);
            return ActionResult.SUCCESS;
        });
    }

    // ------------------------------------------------------------------ hammer
    private static void strike(PlayerEntity player, ServerWorld world, Entity entity, Impulsable target, net.minecraft.item.ItemStack hammer) {
        float charge = player.getAttackCooldownProgress(.5f);
        player.resetLastAttackedTicks();
        double mass = target.impulseMass();
        double dv = (player.isSneaking() ? TAP_DV : TAP_DV + (FULL_DV - TAP_DV) * charge * charge)
            * Math.pow(REFERENCE_MASS / Math.max(mass, REFERENCE_MASS), .25);
        Vec3d eye = player.getEyePos(), direction = player.getRotationVec(1f);
        Box box = entity.getBoundingBox();
        Vec3d point = box.raycast(eye, eye.add(direction.multiply(REACH))).orElse(box.getCenter());
        int level = level(hammer);
        dv *= STRENGTH[level];
        Vec3d impulse = direction.multiply(mass * dv);
        dev.mujocraft.MujoCraft.LOGGER.debug("Hammer level={} multiplier={} charge={} massKg={} impulseNs={} point={} direction={}",
            level, STRENGTH[level], charge, mass, impulse, point, direction);
        target.applyImpulse(impulse, point);
        world.playSound(null, point.x, point.y, point.z, charge > .9f && !player.isSneaking()
            ? SoundEvents.ITEM_MACE_SMASH_GROUND_HEAVY : SoundEvents.ITEM_MACE_SMASH_AIR, SoundCategory.PLAYERS, 1f, .9f + .2f * charge);
        world.spawnParticles(ParticleTypes.CRIT, point.x, point.y, point.z, 6 + (int) (14 * charge), .15, .15, .15, .3);
    }

    static int level(net.minecraft.item.ItemStack stack) {
        var data = stack.get(net.minecraft.component.DataComponentTypes.CUSTOM_DATA);
        if (data == null || !data.copyNbt().contains("strength")) return DEFAULT_LEVEL;
        return Math.clamp(data.copyNbt().getInt("strength"), 0, STRENGTH.length - 1);
    }

    /** Hammer with an adjustable strength: use raises it, sneak + use lowers it. */
    private static final class HammerItem extends Item {
        HammerItem(Settings settings) { super(settings); }

        @Override public net.minecraft.util.TypedActionResult<net.minecraft.item.ItemStack> use(
                net.minecraft.world.World world, PlayerEntity player, net.minecraft.util.Hand hand) {
            var stack = player.getStackInHand(hand);
            int next = Math.clamp(level(stack) + (player.isSneaking() ? -1 : 1), 0, STRENGTH.length - 1);
            if (!world.isClient) {
                net.minecraft.component.type.NbtComponent.set(net.minecraft.component.DataComponentTypes.CUSTOM_DATA, stack,
                    nbt -> nbt.putInt("strength", next));
                player.sendMessage(Text.translatable("message.mujocraft.hammer.strength", next + 1, STRENGTH.length,
                    STRENGTH[next]), true);
                world.playSound(null, player.getX(), player.getY(), player.getZ(), SoundEvents.UI_BUTTON_CLICK.value(),
                    SoundCategory.PLAYERS, .4f, .8f + .15f * next);
            }
            return net.minecraft.util.TypedActionResult.success(stack, world.isClient);
        }

        @Override public Text getName(net.minecraft.item.ItemStack stack) {
            return Text.translatable("item.mujocraft.physics_hammer.level", super.getName(stack), STRENGTH[level(stack)]);
        }

        @Override public void appendTooltip(net.minecraft.item.ItemStack stack, TooltipContext context,
                                            java.util.List<Text> tooltip, net.minecraft.item.tooltip.TooltipType type) {
            tooltip.add(Text.translatable("tooltip.mujocraft.physics_hammer.use").formatted(net.minecraft.util.Formatting.GRAY));
            tooltip.add(Text.translatable("tooltip.mujocraft.physics_hammer.adjust").formatted(net.minecraft.util.Formatting.GRAY));
        }
    }

    // ------------------------------------------------------------------ wand
    private static void select(PlayerEntity player, ServerWorld world, BlockPos pos, int corner) {
        BlockPos[] selection = SELECTIONS.computeIfAbsent(player.getUuid(), id -> new BlockPos[2]);
        selection[corner] = pos.toImmutable();
        Text label = Text.translatable(corner == 0 ? "message.mujocraft.wand.first" : "message.mujocraft.wand.second",
            pos.getX(), pos.getY(), pos.getZ());
        if (selection[0] != null && selection[1] != null) {
            label = label.copy().append(Text.translatable("message.mujocraft.wand.size", volume(selection)));
            outline(world, selection[0], selection[1]);
        } else {
            world.spawnParticles(CORNER, pos.getX() + .5, pos.getY() + 1.05, pos.getZ() + .5, 12, .3, .05, .3, 0);
        }
        player.sendMessage(label, true);
    }

    private static void assemble(PlayerEntity player, ServerWorld world) {
        BlockPos[] selection = SELECTIONS.get(player.getUuid());
        if (selection == null || selection[0] == null || selection[1] == null) {
            player.sendMessage(Text.translatable("message.mujocraft.wand.incomplete"), true);
            return;
        }
        boolean creative = player.getAbilities().creativeMode;
        if (!creative && volume(selection) > SURVIVAL_MAX_BLOCKS) {
            player.sendMessage(Text.translatable("message.mujocraft.wand.too_large", SURVIVAL_MAX_BLOCKS), true);
            return;
        }
        if (!creative) {
            for (BlockPos pos : BlockPos.iterate(min(selection), max(selection))) {
                if (!world.canPlayerModifyAt(player, pos) || world.getBlockState(pos).getHardness(world, pos) < 0) {
                    player.sendMessage(Text.translatable("message.mujocraft.wand.protected", pos.getX(), pos.getY(), pos.getZ()), true);
                    return;
                }
            }
        }
        try {
            var body = AssemblyService.assemble(world, selection[0], selection[1]);
            SELECTIONS.remove(player.getUuid());
            world.playSound(null, body.getX(), body.getY(), body.getZ(), SoundEvents.BLOCK_RESPAWN_ANCHOR_CHARGE, SoundCategory.BLOCKS, .8f, 1.4f);
            player.sendMessage(Text.translatable("message.mujocraft.wand.assembled", body.definition().cells().size(),
                Math.round(body.impulseMass())), true);
        } catch (IllegalArgumentException | IllegalStateException failure) {
            player.sendMessage(Text.translatable("message.mujocraft.wand.failed", failure.getMessage()), true);
        }
    }

    private static BlockPos min(BlockPos[] s) {
        return new BlockPos(Math.min(s[0].getX(), s[1].getX()), Math.min(s[0].getY(), s[1].getY()), Math.min(s[0].getZ(), s[1].getZ()));
    }
    private static BlockPos max(BlockPos[] s) {
        return new BlockPos(Math.max(s[0].getX(), s[1].getX()), Math.max(s[0].getY(), s[1].getY()), Math.max(s[0].getZ(), s[1].getZ()));
    }
    private static long volume(BlockPos[] s) {
        BlockPos a = min(s), b = max(s);
        return (long) (b.getX() - a.getX() + 1) * (b.getY() - a.getY() + 1) * (b.getZ() - a.getZ() + 1);
    }

    /** Particle outline of the selection's 12 edges. */
    private static void outline(ServerWorld world, BlockPos first, BlockPos second) {
        BlockPos[] s = {first, second};
        Vec3d a = Vec3d.of(min(s)), b = Vec3d.of(max(s)).add(1, 1, 1);
        double[][] corners = {{a.x, b.x}, {a.y, b.y}, {a.z, b.z}};
        for (int axis = 0; axis < 3; axis++) {
            int u = (axis + 1) % 3, v = (axis + 2) % 3;
            double length = corners[axis][1] - corners[axis][0];
            int steps = (int) Math.min(64, Math.max(2, length * 3));
            for (int cu = 0; cu < 2; cu++) for (int cv = 0; cv < 2; cv++) for (int i = 0; i <= steps; i++) {
                double[] p = new double[3];
                p[axis] = corners[axis][0] + length * i / steps;
                p[u] = corners[u][cu];
                p[v] = corners[v][cv];
                world.spawnParticles(CORNER, p[0], p[1], p[2], 1, 0, 0, 0, 0);
            }
        }
    }
}
