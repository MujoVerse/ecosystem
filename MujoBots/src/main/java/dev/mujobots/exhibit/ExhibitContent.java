package dev.mujobots.exhibit;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricEntityTypeBuilder;
import net.minecraft.command.argument.EntityArgumentType;
import net.minecraft.entity.EntityDimensions;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.SpawnGroup;
import net.minecraft.item.Item;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;

import java.util.Comparator;
import java.util.Optional;

/** Display entity, pedestal and playback commands. Catalogue and capsules use RobotRegistry. */
public final class ExhibitContent {
    public static final EntityType<ExhibitEntity> EXHIBIT = Registry.register(Registries.ENTITY_TYPE,
        Identifier.of("mujobots", "exhibit"),
        exhibitType());
    public static final PedestalBlock PEDESTAL = Registry.register(Registries.BLOCK, Identifier.of("mujobots", "robot_pedestal"),
        new PedestalBlock(net.minecraft.block.AbstractBlock.Settings.copy(net.minecraft.block.Blocks.SMOOTH_STONE).luminance(state -> 4)));
    public static final Item PEDESTAL_ITEM = Registry.register(Registries.ITEM, Identifier.of("mujobots", "robot_pedestal"),
        new net.minecraft.item.BlockItem(PEDESTAL, new Item.Settings()));
    private static EntityType<ExhibitEntity> exhibitType() {
        var builder=FabricEntityTypeBuilder.<ExhibitEntity>create(SpawnGroup.MISC,ExhibitEntity::new)
            .dimensions(EntityDimensions.changing(.6f,1.6f)).trackRangeChunks(8).trackedUpdateRate(20);
        // Vanilla summon cannot validate the per-exhibit id in arbitrary incoming NBT.
        // The catalogue commands/capsules perform that admission check before spawning.
        builder.disableSummon();
        return builder.build();
    }
    private ExhibitContent() {}

    public static void init() {
        ExhibitLibrary.robots(); // Validate optional visual attachments at pack load, not during rendering.
        CommandRegistrationCallback.EVENT.register((dispatcher, access, environment) -> commands(dispatcher));
    }

    public static ExhibitEntity spawn(ServerWorld world, String robot, String clip, Vec3d feet, float yaw, float scale) {
        if (ExhibitLibrary.robot(robot) == null) throw new IllegalArgumentException("Unknown robot " + robot);
        ExhibitEntity exhibit = new ExhibitEntity(EXHIBIT, world);
        exhibit.refreshPositionAndAngles(feet.x, feet.y, feet.z, yaw, 0);
        exhibit.setHeadYaw(yaw);
        exhibit.configure(robot, clip, scale);
        world.spawnEntity(exhibit);
        return exhibit;
    }

    // ------------------------------------------------------------------ commands
    private static void commands(CommandDispatcher<ServerCommandSource> dispatcher) {
        dispatcher.register(CommandManager.literal("mujobots").requires(source -> source.hasPermissionLevel(2))
            .then(CommandManager.literal("exhibit")
                .then(CommandManager.literal("gallery").executes(context -> gallery(context.getSource(), ""))
                    .then(CommandManager.argument("category", StringArgumentType.word())
                        .executes(context -> gallery(context.getSource(), StringArgumentType.getString(context, "category")))))
                .then(action("pause", e -> e.setPaused(true)))
                .then(action("play", e -> e.setPaused(false)))
                .then(action("restart", ExhibitEntity::restart))
                .then(action("next", ExhibitEntity::cycleClip))
                .then(action("remove", ExhibitEntity::discard))
                .then(CommandManager.literal("speed").then(CommandManager.argument("speed", FloatArgumentType.floatArg(.05f, 4f))
                    .executes(context -> nearest(context.getSource(), e -> e.setSpeed(FloatArgumentType.getFloat(context, "speed"))))
                    .then(CommandManager.argument("targets", EntityArgumentType.entities())
                        .executes(context -> targets(context, e -> e.setSpeed(FloatArgumentType.getFloat(context, "speed")))))))
                .then(CommandManager.literal("clip").then(CommandManager.argument("clip", StringArgumentType.word())
                    .then(CommandManager.argument("targets", EntityArgumentType.entities())
                        .executes(context -> targets(context, e -> e.selectClip(StringArgumentType.getString(context, "clip")))))))));
    }

    /** {@code exhibit <name>} acts on the nearest exhibit; {@code exhibit <name> <targets>} on a selector (command blocks). */
    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<ServerCommandSource> action(
            String name, java.util.function.Consumer<ExhibitEntity> action) {
        return CommandManager.literal(name).executes(context -> nearest(context.getSource(), action))
            .then(CommandManager.argument("targets", EntityArgumentType.entities()).executes(context -> targets(context, action)));
    }

    private static int targets(CommandContext<ServerCommandSource> context, java.util.function.Consumer<ExhibitEntity> action)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        int count = 0;
        for (var entity : EntityArgumentType.getEntities(context, "targets")) {
            if (entity instanceof ExhibitEntity exhibit) { action.accept(exhibit); count++; }
        }
        return count;
    }

    /** Rows of six robots (all, or one category) starting 3 m in front of the caller along +X/-Z. */
    private static int gallery(ServerCommandSource source, String category) {
        Vec3d origin = source.getPosition().add(0, 0, -3);
        int count = 0;
        double x = 0, z = 0, rowDepth = 0;
        for (var robot : ExhibitLibrary.robots().values()) {
            if (!category.isEmpty() && !robot.category().equals(category)) continue;
            double size = Math.max(2.0, robot.height() * 1.2);
            if (count > 0 && count % 6 == 0) { x = 0; z -= rowDepth + 1; rowDepth = 0; }
            dev.mujobots.api.RobotRegistry.spawn(source.getWorld(), robot.id(), origin.add(x + size / 2, 0, z - size / 2), 0);
            x += size + .5;
            rowDepth = Math.max(rowDepth, size);
            count++;
        }
        int spawned = count;
        source.sendFeedback(() -> Text.translatable("message.mujobots.exhibit.gallery", spawned), false);
        return count;
    }

    private static int nearest(ServerCommandSource source, java.util.function.Consumer<ExhibitEntity> action) {
        Optional<ExhibitEntity> exhibit = source.getWorld().getEntitiesByType(EXHIBIT,
                e -> e.squaredDistanceTo(source.getPosition()) < 16 * 16).stream()
            .map(ExhibitEntity.class::cast)
            .min(Comparator.comparingDouble(e -> e.squaredDistanceTo(source.getPosition())));
        if (exhibit.isEmpty()) {
            source.sendError(Text.translatable("message.mujobots.exhibit.none"));
            return 0;
        }
        action.accept(exhibit.get());
        return 1;
    }
}
