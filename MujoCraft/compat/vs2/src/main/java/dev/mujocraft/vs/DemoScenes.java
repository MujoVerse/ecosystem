package dev.mujocraft.vs;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.registry.Registries;
import net.minecraft.registry.RegistryKey;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.state.property.Properties;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import org.joml.Vector3d;
import org.joml.primitives.AABBdc;
import org.valkyrienskies.core.api.ships.LoadedServerShip;
import org.valkyrienskies.mod.common.VSGameUtilsKt;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Repeatable demo scenes, built with the same normal handlers a player uses: Clockwork bearing right-click,
 * Create Creative Motor speed value, VS2 Area Assembler, and the MuJoCo contact probe item.
 * <ul>
 *   <li>turntable: 7x7 deck on a vertical bearing; gold MuJoCo blocks ride along, then fly off at 32 RPM.</li>
 *   <li>seesaw: 7x5 deck with end rims on a horizontal bearing, rocked +-25 deg by reversing the motor;
 *       blocks slide from rim to rim and tumble.</li>
 *   <li>sled: two blue-ice blocks (VS friction 0) assembled into a ship; MuJoCo crates are thrown at it.</li>
 * </ul>
 */
public final class DemoScenes {
    public enum Kind { TURNTABLE, SEESAW, SLED }
    private static final String CRATE = "minecraft:barrel";
    private static final double CRATE_HALF = 0.5, CRATE_MASS = 400, SEESAW_LIMIT = Math.toRadians(25);
    /** Create speed changes take a few ticks to reach the bearing; never re-flip while the deck still coasts. */
    private static final int SEESAW_LOCKOUT_TICKS = 30;

    /** Live demo bookkeeping. Read by the client capture script in the same JVM. */
    public static final class Site {
        public final Kind kind;
        public final BlockPos origin;
        public final RegistryKey<World> world;
        public volatile long shipId = -1;
        public volatile int age, bodiesPlacedAt = -1, cratesThrown;
        private double previousTilt;
        private int lastFlip = -1000;
        Site(Kind kind, BlockPos origin, RegistryKey<World> world) { this.kind = kind; this.origin = origin; this.world = world; }
        public BlockPos bearing() { return kind == Kind.TURNTABLE ? origin.up() : origin.add(0, 4, 3); }
        public BlockPos motor() { return kind == Kind.TURNTABLE ? origin : origin.add(0, 4, 4); }
    }

    private static final List<Site> SITES = new CopyOnWriteArrayList<>();
    public static List<Site> sites() { return SITES; }
    static void reset() { SITES.clear(); }

    private DemoScenes() {}

    static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) -> dispatcher.register(
            CommandManager.literal("mujocraft_vs").requires(source -> source.hasPermissionLevel(2))
                .then(CommandManager.literal("demo").executes(c -> demo(c, "all"))
                    .then(CommandManager.argument("scene", StringArgumentType.word())
                        .suggests((c, b) -> { for (String s : List.of("all", "turntable", "seesaw", "sled")) b.suggest(s); return b.buildFuture(); })
                        .executes(c -> demo(c, StringArgumentType.getString(c, "scene")))))
                .then(CommandManager.literal("launch").executes(DemoScenes::launch))
                .then(CommandManager.literal("clear").executes(DemoScenes::clearAll))
                .then(CommandManager.literal("interpolation").then(CommandManager.argument("ticks", IntegerArgumentType.integer(0, 5))
                    .executes(c -> {
                        int ticks = IntegerArgumentType.getInteger(c, "ticks");
                        ProbeDisplays.interpolate = ticks > 0;
                        if (ticks > 0) ProbeDisplays.interpolationTicks = ticks;
                        c.getSource().sendFeedback(() -> Text.literal("Block Display interpolation ticks: " + ticks + " (0 = per-tick position snap)"), false);
                        return 1;
                    })))));
        ServerTickEvents.END_WORLD_TICK.register(world -> SITES.forEach(site -> {
            if (!site.world.equals(world.getRegistryKey())) return;
            try { advance(world, site); }
            catch (RuntimeException failure) {
                MujoCraftVs.LOGGER.error("Demo scene {} failed", site.kind, failure);
                SITES.remove(site);
            }
        }));
    }

    private static int demo(CommandContext<ServerCommandSource> context, String scene) {
        ServerWorld world = context.getSource().getWorld();
        BlockPos o = BlockPos.ofFloored(context.getSource().getPosition());
        String key = scene.toLowerCase(Locale.ROOT);
        if (key.equals("all") || key.equals("turntable")) SITES.add(build(world, Kind.TURNTABLE, o.add(-14, 0, -12)));
        if (key.equals("all") || key.equals("seesaw")) SITES.add(build(world, Kind.SEESAW, o.add(0, 0, -14)));
        if (key.equals("all") || key.equals("sled")) SITES.add(build(world, Kind.SLED, o.add(14, 0, -12)));
        context.getSource().sendFeedback(() -> Text.literal("Building MuJoCo/VS2 demo '" + key + "' (about 5 s)"), false);
        return 1;
    }

    private static Site build(ServerWorld world, Kind kind, BlockPos o) {
        Block motor = Registries.BLOCK.get(new Identifier("create", "creative_motor"));
        Block bearing = Registries.BLOCK.get(new Identifier("vs_clockwork", "phys_bearing"));
        Site site = new Site(kind, o, world.getRegistryKey());
        fill(world, o.add(-9, 0, -9), o.add(9, 10, 9), Blocks.AIR.getDefaultState());
        switch (kind) {
            case TURNTABLE -> {
                world.setBlockState(site.motor(), facing(motor, Direction.UP));
                world.setBlockState(site.bearing(), facing(bearing, Direction.UP));
                fill(world, o.add(-3, 2, -3), o.add(3, 2, 3), Blocks.OAK_PLANKS.getDefaultState());
                superGlue(world, o.add(-3, 2, -3), o.add(3, 2, 3));
            }
            case SEESAW -> {
                fill(world, o.add(0, 0, 4), o.add(0, 3, 4), Blocks.STONE_BRICKS.getDefaultState());
                world.setBlockState(site.motor(), facing(motor, Direction.NORTH));
                world.setBlockState(site.bearing(), facing(bearing, Direction.NORTH));
                fill(world, o.add(-3, 4, -2), o.add(3, 4, 2), Blocks.SPRUCE_PLANKS.getDefaultState());
                fill(world, o.add(-3, 5, -2), o.add(-3, 5, 2), Blocks.STRIPPED_SPRUCE_LOG.getDefaultState());
                fill(world, o.add(3, 5, -2), o.add(3, 5, 2), Blocks.STRIPPED_SPRUCE_LOG.getDefaultState());
                superGlue(world, o.add(-3, 4, -2), o.add(3, 5, 2));
            }
            case SLED -> {
                fill(world, o.add(-7, -1, -3), o.add(40, -1, 4), Blocks.BLUE_ICE.getDefaultState());
                fill(world, o, o.add(0, 0, 1), Blocks.BLUE_ICE.getDefaultState());
            }
        }
        return site;
    }

    private static void advance(ServerWorld world, Site site) {
        int age = ++site.age;
        if (site.kind == Kind.SLED) { advanceSled(world, site, age); return; }
        if (age == 10) {
            ClockworkAccess.selectSpeedDrivenMode(world, site.bearing());
            ClockworkAccess.setMotorSpeed(world, site.motor(), 0);
            var player = DemoPlayer.emptyHanded(world, site.bearing());
            world.getBlockState(site.bearing()).onUse(world, player, net.minecraft.util.Hand.MAIN_HAND,
                new net.minecraft.util.hit.BlockHitResult(Vec3d.ofCenter(site.bearing()), Direction.UP, site.bearing(), false));
        }
        if (age < 10) return;
        LoadedServerShip ship = site.shipId < 0 ? ClockworkAccess.bearingShip(world, site.bearing())
            : VSGameUtilsKt.getShipObjectWorld(world).getLoadedShips().getById(site.shipId);
        if (ship == null) {
            if (age > 400) throw new IllegalStateException("Clockwork bearing did not assemble a VS ship");
            return;
        }
        if (site.shipId < 0) { site.shipId = ship.getId(); site.bodiesPlacedAt = -age; return; }
        if (site.bodiesPlacedAt < 0 && age >= -site.bodiesPlacedAt + 20) {
            int[][] deck = site.kind == Kind.TURNTABLE
                ? new int[][] {{0, 0}, {1, 1}, {-2, 1}, {2, -1}, {0, -3}, {-3, 0}, {3, 2}, {-1, -2}}
                : new int[][] {{-1, -1}, {1, -1}, {0, 0}, {-1, 1}, {1, 1}, {0, 2}};
            int deckY = site.kind == Kind.TURNTABLE ? 2 : 4;
            for (int[] cell : deck) DemoPlayer.useProbe(world, ship, site.origin.add(cell[0], deckY, cell[1]));
            site.bodiesPlacedAt = age;
            return;
        }
        if (site.bodiesPlacedAt < 0) return;
        int running = age - site.bodiesPlacedAt;
        if (site.kind == Kind.TURNTABLE) {
            if (running == 40) ClockworkAccess.setMotorSpeed(world, site.motor(), 16);
            if (running == 300) ClockworkAccess.setMotorSpeed(world, site.motor(), 32);
            return;
        }
        // Seesaw: an operator flipping the motor direction whenever the deck passes +-35 degrees.
        if (running == 40) ClockworkAccess.setMotorSpeed(world, site.motor(), 6);
        if (running <= 40) return;
        Vector3d axis = ship.getTransform().getShipToWorldRotation().transform(new Vector3d(1, 0, 0));
        double tilt = Math.asin(Math.max(-1, Math.min(1, axis.y)));
        double rate = tilt - site.previousTilt;
        site.previousTilt = tilt;
        if (running - site.lastFlip >= SEESAW_LOCKOUT_TICKS && ((tilt > SEESAW_LIMIT && rate > 0) || (tilt < -SEESAW_LIMIT && rate < 0))) {
            site.lastFlip = running;
            ClockworkAccess.setMotorSpeed(world, site.motor(), -ClockworkAccess.motorSpeed(world, site.motor()));
        }
    }

    private static void advanceSled(ServerWorld world, Site site, int age) {
        if (age == 10) DemoPlayer.areaAssemble(world, site.origin, site.origin.add(0, 0, 1));
        if (age < 12) return;
        LoadedServerShip ship = site.shipId >= 0 ? VSGameUtilsKt.getShipObjectWorld(world).getLoadedShips().getById(site.shipId)
            : shipContaining(world, Vec3d.ofCenter(site.origin).add(0, 0, 0.5));
        if (ship == null) {
            if (age > 200) throw new IllegalStateException("VS2 Area Assembler did not create the sled ship");
            return;
        }
        if (site.shipId < 0) {
            site.shipId = ship.getId();
            site.bodiesPlacedAt = age;
            DemoPlayer.useProbe(world, ship, site.origin.add(0, 0, 1));
        }
        int running = age - site.bodiesPlacedAt;
        if ((running == 380 || running == 500) && site.cratesThrown < 2) {
            throwCrateAt(world, ship);
            site.cratesThrown++;
        }
    }

    /** Ballistic throw: a 1 m, 400 kg crate from 5 m on the -X side, arriving 0.4 m above the ship's centre. */
    public static void throwCrateAt(ServerWorld world, LoadedServerShip ship) {
        AABBdc box = ship.getWorldAABB();
        Vector3d target = new Vector3d((box.minX() + box.maxX()) / 2, (box.minY() + box.maxY()) / 2 + 0.4, (box.minZ() + box.maxZ()) / 2);
        Vector3d start = new Vector3d(box.minX() - 5, target.y + 0.3, target.z);
        double speed = 8, time = (target.x - start.x - CRATE_HALF) / speed;
        double vy = (target.y - start.y + 0.5 * 9.81 * time * time) / time;
        MujoCraftVs.spawnBody(world, ship, start, CRATE, CRATE_HALF, CRATE_MASS, new Vector3d(speed, vy, 0));
    }

    /** Throw a crate along the player's view into the contact scene of the VS ship nearest to that ray. */
    private static int launch(CommandContext<ServerCommandSource> context) {
        ServerPlayerEntity player = context.getSource().getPlayer();
        if (player == null) return 0;
        ServerWorld world = context.getSource().getWorld();
        Vec3d eye = player.getEyePos(), look = player.getRotationVec(1f);
        LoadedServerShip best = null;
        double bestMiss = Double.MAX_VALUE;
        for (LoadedServerShip ship : VSGameUtilsKt.getShipObjectWorld(world).getLoadedShips()) {
            AABBdc b = ship.getWorldAABB();
            Vec3d c = new Vec3d((b.minX() + b.maxX()) / 2, (b.minY() + b.maxY()) / 2, (b.minZ() + b.maxZ()) / 2);
            double along = c.subtract(eye).dotProduct(look);
            double miss = c.subtract(eye.add(look.multiply(along))).length() - 0.5 * Math.max(b.maxX() - b.minX(), b.maxZ() - b.minZ());
            if (along > 1 && along < 64 && miss < 3 && miss < bestMiss) { best = ship; bestMiss = miss; }
        }
        if (best == null) {
            context.getSource().sendError(Text.literal("Look at a VS ship within 64 blocks"));
            return 0;
        }
        Vec3d start = eye.add(look.multiply(2));
        Vec3d v = look.multiply(12);
        MujoCraftVs.spawnBody(world, best, new Vector3d(start.x, start.y, start.z), CRATE, CRATE_HALF, CRATE_MASS, new Vector3d(v.x, v.y, v.z));
        long id = best.getId();
        context.getSource().sendFeedback(() -> Text.literal("Threw a 400 kg MuJoCo crate at VS ship " + id), false);
        return 1;
    }

    private static int clearAll(CommandContext<ServerCommandSource> context) {
        ServerWorld world = context.getSource().getWorld();
        int removed = 0;
        for (LoadedServerShip ship : VSGameUtilsKt.getShipObjectWorld(world).getLoadedShips()) removed += MujoCraftVs.clear(world, ship);
        int total = removed;
        context.getSource().sendFeedback(() -> Text.literal("Removed " + total + " MuJoCo bodies"), false);
        return total;
    }

    public static LoadedServerShip shipContaining(ServerWorld world, Vec3d point) {
        for (LoadedServerShip ship : VSGameUtilsKt.getShipObjectWorld(world).getLoadedShips()) {
            if (ship.getWorldAABB().containsPoint(point.x, point.y, point.z)) return ship;
        }
        return null;
    }

    /**
     * Like Create's Super Glue tool: Clockwork (as Create bearings) only carries the block in front of the
     * bearing plus blocks glued to it. The tool's server action spawns this entity over the selected box.
     */
    private static void superGlue(ServerWorld world, BlockPos min, BlockPos max) {
        try {
            Class<?> glue = Class.forName("com.simibubi.create.content.contraptions.glue.SuperGlueEntity");
            net.minecraft.util.math.Box box = new net.minecraft.util.math.Box(min.getX(), min.getY(), min.getZ(),
                max.getX() + 1, max.getY() + 1, max.getZ() + 1);
            world.spawnEntity((net.minecraft.entity.Entity) glue.getConstructor(World.class, net.minecraft.util.math.Box.class)
                .newInstance(world, box));
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Pinned Create Super Glue API changed", failure);
        }
    }

    private static void fill(ServerWorld world, BlockPos a, BlockPos b, BlockState state) {
        for (BlockPos pos : BlockPos.iterate(a, b)) world.setBlockState(pos, state);
    }

    private static BlockState facing(Block block, Direction direction) {
        return block.getDefaultState().with(Properties.FACING, direction);
    }
}
