package dev.mujocraft.collision;

import dev.mujocraft.api.Impulsable;
import dev.mujocraft.api.PhysicsParticipant;
import dev.mujocraft.physics.ColliderGeometry;
import dev.mujocraft.physics.Frames;
import dev.mujocraft.physics.PhysicsBackend;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.MovementType;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Vanilla owns intent/AI/gravity; convex queries constrain motion and MuJoCo receives the reaction. */
public final class EntityCollisions implements AutoCloseable {
    private static final boolean ENABLED = Boolean.parseBoolean(System.getProperty("mujocraft.entityCollision", "true"));
    private static final Map<World, EntityCollisions> WORLDS = new ConcurrentHashMap<>();
    private static final ThreadLocal<Integer> BYPASS = ThreadLocal.withInitial(() -> 0);
    private static java.util.function.BiConsumer<Entity,CollisionIntentPayload> intentSender = (entity,payload) -> {};
    private final World world;
    private final PhysicsBackend physics;
    private final CollisionSpace space = new CollisionSpace();
    private Vec3d anchor = Vec3d.ZERO;
    private List<Entity> nearby = List.of();
    private int transportBody = -1;
    private boolean transporting;
    private long generation;
    private List<ColliderGeometry> geometry = List.of();
    private double[] poses = new double[0];

    public EntityCollisions(World world, PhysicsBackend physics) {
        this.world = world; this.physics = physics; WORLDS.put(world, this);
    }
    public static EntityCollisions get(World world) { return WORLDS.get(world); }
    public static void intentSender(java.util.function.BiConsumer<Entity,CollisionIntentPayload> sender) { intentSender = sender; }
    public CollisionSpace space() { return space; }
    public long generation() { return generation; }
    public List<ColliderGeometry> geometry() { return geometry; }
    public double[] poses() { return poses.clone(); }
    public Vec3d anchor() { return anchor; }
    public void clearScene() {
        if (!space.isEmpty()) replace(++generation, List.of(), anchor, new double[0]);
    }
    public static EntityContact contact(Entity entity) { return ((CollisionEntity) entity).mujocraft$contact(); }
    public static boolean eligible(Entity entity) {
        return entity.isAlive() && !entity.isRemoved() && !entity.noClip && !entity.isSpectator()
            && !entity.hasVehicle() && !(entity instanceof Impulsable) && !(entity instanceof PhysicsParticipant)
            && !(entity instanceof PlayerEntity player && player.getAbilities().flying)
            && entity.getBoundingBox().getLengthX() > .001 && entity.getBoundingBox().getLengthY() > .001;
    }
    public static double mass(Entity entity) {
        if (entity instanceof ItemEntity) return .25;
        Box box = entity.getBoundingBox();
        return Math.max(1, Math.min(5000, 80*box.getLengthX()*box.getLengthY()*box.getLengthZ()/.648));
    }
    public void rebuild(Vec3d anchor) {
        if (!ENABLED || !physics.capabilities().contains(PhysicsBackend.Capability.ENTITY_COLLISION)) return;
        replace(++generation, physics.collisionGeometry(), anchor, physics.collisionPoses());
    }
    public void replace(long generation, List<ColliderGeometry> geometry, Vec3d anchor, double[] poses) {
        this.generation = generation; this.geometry = List.copyOf(geometry); this.anchor = anchor;
        this.poses = poses.clone();
        Map<Integer,Integer> remapping = space.rebuild(geometry,anchor,poses);
        for (Entity entity : nearby) {
            EntityContact state = contact(entity);
            if (state.support == null) continue;
            Integer next = remapping.get(state.support.geometry());
            if (next == null) { state.clear(); continue; }
            var previous = state.support;
            state.support = new CollisionSpace.Contact(next,space.body(next),previous.point(),previous.normal(),previous.fraction());
        }
    }
    public void beginTick(Collection<Box> bounds) {
        if (!(world instanceof ServerWorld server) || space.isEmpty()) { nearby = List.of(); return; }
        Set<Entity> found = new LinkedHashSet<>();
        for (Box box : bounds) found.addAll(server.getOtherEntities(null, box.expand(4), EntityCollisions::eligible));
        nearby = List.copyOf(found);
        for (Entity entity : nearby) refreshSupport(entity);
    }
    public void afterStep(double timestep) {
        if (space.isEmpty()) return;
        poses = physics.collisionPoses();
        space.poses(poses, false);
        for (Entity entity : nearby) {
            if (!eligible(entity)) { contact(entity).clear(); continue; }
            transport(entity);
            refreshSupport(entity);
            EntityContact state = contact(entity);
            if (state.support != null) {
                Vec3d point = feet(entity);
                // Character gravity stays vanilla; its load still acts on the physical platform.
                physics.colliderImpulse(state.support.geometry(), nativePoint(point), new double[]{0, 0, -mass(entity)*9.81*timestep});
            }
        }
    }
    /** A client snapshot transports only the local player, never interpolated remote entities. */
    public void clientPoses(double[] poses, Entity localPlayer) {
        this.poses = poses.clone(); space.poses(poses, false);
        if (localPlayer != null && eligible(localPlayer)) { transport(localPlayer); refreshSupport(localPlayer); }
    }
    public void clientDefinition(long generation, List<ColliderGeometry> geometry, Vec3d anchor, double[] poses, Entity localPlayer) {
        nearby = localPlayer == null ? List.of() : List.of(localPlayer);
        replace(generation,geometry,anchor,poses);
        if (localPlayer != null && eligible(localPlayer)) { transport(localPlayer); refreshSupport(localPlayer); }
    }
    private void transport(Entity entity) {
        EntityContact state = contact(entity);
        if (state.support != null && space.contains(state.support.geometry())) {
            int geometry = state.support.geometry();
            Vec3d carry = space.carry(geometry, feet(entity));
            if (carry.lengthSquared() < 64) {
                moveTransport(entity, carry, state.support.body());
                double yaw = space.yawChange(geometry);
                entity.setYaw(entity.getYaw() + (float) yaw);
                if (entity instanceof LivingEntity living) {
                    living.setHeadYaw(living.getHeadYaw() + (float) yaw);
                    living.setBodyYaw(living.bodyYaw + (float) yaw);
                }
                state.platformVelocity = space.pointVelocity(geometry, feet(entity));
            } else state.clear();
        }
        int supportBody = state.support == null ? -1 : state.support.body();
        CollisionSpace.Motion correction = space.push(entity.getBoundingBox(), supportBody);
        if (correction.movement().lengthSquared() > 1e-12) {
            moveTransport(entity, correction.movement(), -1);
            respond(entity, correction.contacts(), entity.getVelocity().multiply(20));
        }
    }
    private void moveTransport(Entity entity, Vec3d movement, int ignoreBody) {
        if (movement.lengthSquared() < 1e-16) return;
        Vec3d velocity = entity.getVelocity();
        boolean grounded = entity.isOnGround();
        transporting = true; transportBody = ignoreBody;
        try { entity.move(MovementType.SELF, movement); }
        finally { transporting = false; transportBody = -1; }
        entity.setVelocity(velocity);
        if (grounded) entity.setOnGround(true);
    }

    public static Vec3d adjust(Entity entity, Vec3d requested, Vec3d vanilla) {
        EntityCollisions collisions = get(entity.getWorld());
        if (BYPASS.get() > 0 || collisions == null || collisions.space.isEmpty() || !eligible(entity)) return vanilla;
        return collisions.constrain(entity, requested, vanilla);
    }
    private Vec3d constrain(Entity entity, Vec3d requested, Vec3d vanilla) {
        Box box = entity.getBoundingBox();
        CollisionSpace.Motion result = space.move(box, vanilla, transportBody);
        double step = entity.getStepHeight();
        if (!transporting && step > 0 && (entity.isOnGround() || requested.y < 0)
            && horizontal(result.movement()) + 1e-9 < horizontal(vanilla)) {
            CollisionSpace.Motion up = space.move(box, new Vec3d(0, step, 0), -1);
            Vec3d actualUp = vanilla(entity, up.movement());
            CollisionSpace.Motion across = space.move(box.offset(actualUp), new Vec3d(vanilla.x, 0, vanilla.z), -1);
            CollisionSpace.Motion down = space.move(box.offset(actualUp).offset(across.movement()),
                new Vec3d(0, vanilla.y-actualUp.y, 0), -1);
            Vec3d candidate = actualUp.add(across.movement()).add(down.movement());
            candidate = vanilla(entity, candidate);
            if (horizontal(candidate) > horizontal(result.movement()) + 1e-9) {
                var contacts = new ArrayList<>(across.contacts()); contacts.addAll(down.contacts());
                result = new CollisionSpace.Motion(candidate, contacts);
            }
        }
        Vec3d allowed = vanilla(entity, result.movement());
        // Player movement packets also contain platform transport, not just input.
        // Their momentum is supplied separately by the validated contact intent.
        if (!transporting && !(entity instanceof ServerPlayerEntity)) respond(entity, result.contacts(), requested.multiply(20));
        if (!transporting && world.isClient && !result.contacts().isEmpty() && requested.lengthSquared() <= 256)
            intentSender.accept(entity,new CollisionIntentPayload(generation,requested));
        return allowed;
    }
    public void playerIntent(ServerPlayerEntity player, CollisionIntentPayload intent) {
        EntityContact state = contact(player);
        long tick = world.getTime();
        if (physics == null || intent.generation() != generation || !eligible(player) || state.lastIntentTick == tick) return;
        state.lastIntentTick = tick;
        Vec3d movement = intent.movement();
        double maximumHorizontal = Math.max(.12,player.getMovementSpeed()*5);
        double horizontal = Math.sqrt(movement.x*movement.x+movement.z*movement.z);
        if (horizontal > maximumHorizontal) movement = new Vec3d(movement.x*maximumHorizontal/horizontal,movement.y,movement.z*maximumHorizontal/horizontal);
        double maximumFall = Math.max(.6,Math.sqrt(64*(Math.max(0,player.fallDistance)+2))*.05);
        movement = new Vec3d(movement.x,Math.max(-maximumFall,Math.min(.6,movement.y)),movement.z);
        var result = space.move(player.getBoundingBox(),movement,-1);
        List<CollisionSpace.Contact> contacts = result.contacts().stream()
            .filter(hit -> !(hit.normal().y > .65 && player.isOnGround() && intent.movement().y >= -.1))
            .toList();
        respond(player,contacts,movement.multiply(20));
    }
    private void respond(Entity entity, List<CollisionSpace.Contact> contacts, Vec3d intendedVelocity) {
        if (contacts.isEmpty()) return;
        Vec3d velocity = intendedVelocity;
        double mass = mass(entity);
        Set<Integer> resolved = new HashSet<>();
        for (CollisionSpace.Contact hit : contacts) {
            if (!resolved.add(hit.geometry())) continue;
            if (physics != null) {
                double impulse = physics.collideEntity(hit.geometry(), nativePoint(hit.point()),
                    nativeVector(hit.normal()), nativeVector(velocity), mass);
                velocity = velocity.add(hit.normal().multiply(impulse/mass));
            } else {
                double inward = velocity.subtract(space.pointVelocity(hit.geometry(), hit.point())).dotProduct(hit.normal());
                if (inward < 0) velocity = velocity.subtract(hit.normal().multiply(inward));
            }
        }
        entity.setVelocity(velocity.multiply(.05));
        entity.velocityModified = true;
    }
    public static Vec3d prepareMove(Entity entity, Vec3d movement) {
        EntityCollisions collisions = get(entity.getWorld());
        if (collisions == null || collisions.transporting || !eligible(entity)) return movement;
        EntityContact state = contact(entity);
        if (movement.y > .05 && state.support != null) {
            Vec3d inherited = state.platformVelocity.multiply(.05);
            state.support = null; state.jumping = true; state.platformVelocity = Vec3d.ZERO;
            if (!(entity instanceof ServerPlayerEntity)) {
                entity.setVelocity(entity.getVelocity().add(inherited));
                return movement.add(inherited);
            }
        }
        return movement;
    }
    public static void finishMove(Entity entity) {
        EntityCollisions collisions = get(entity.getWorld());
        if (collisions != null && !collisions.transporting && BYPASS.get() == 0) collisions.refreshSupport(entity);
    }
    private void refreshSupport(Entity entity) {
        EntityContact state = contact(entity);
        if (!eligible(entity)) { state.clear(); return; }
        if (state.jumping && entity.getVelocity().y > 0) return;
        state.jumping = false;
        state.support = space.support(entity.getBoundingBox());
        if (state.support != null) {
            state.platformVelocity = space.pointVelocity(state.support.geometry(), feet(entity));
            entity.setOnGround(true); entity.fallDistance = 0;
            if (entity.getVelocity().y < 0) entity.setVelocity(entity.getVelocity().multiply(1, 0, 1));
        } else state.platformVelocity = Vec3d.ZERO;
    }
    public static boolean supported(Entity entity) {
        EntityCollisions collisions = get(entity.getWorld());
        if (collisions == null || !eligible(entity) || contact(entity).support == null) return false;
        var support = collisions.space.support(entity.getBoundingBox());
        return support != null && support.body() == contact(entity).support.body();
    }
    public static Vec3d sneak(PlayerEntity player, Vec3d requested) {
        EntityCollisions collisions = get(player.getWorld());
        if (collisions == null || !supported(player) || !player.isSneaking() || requested.y > 0) return null;
        double x = requested.x, z = requested.z;
        int limit = Math.min(4096, 4 + (int) ((Math.abs(x)+Math.abs(z))/.05)*3);
        while (x != 0 && !collisions.supportAt(player, x, 0) && limit-- > 0) x = backOff(x);
        while (z != 0 && !collisions.supportAt(player, 0, z) && limit-- > 0) z = backOff(z);
        while (x != 0 && z != 0 && !collisions.supportAt(player, x, z) && limit-- > 0) { x = backOff(x); z = backOff(z); }
        return new Vec3d(x, requested.y, z);
    }
    private boolean supportAt(Entity entity, double x, double z) {
        Box box = entity.getBoundingBox().offset(x, 0, z);
        return space.support(box) != null || !world.isSpaceEmpty(entity, box.offset(0, -.1, 0));
    }
    public static Vec3d vanilla(Entity entity, Vec3d movement) {
        BYPASS.set(BYPASS.get()+1);
        try { return ((CollisionEntity) entity).mujocraft$vanillaMovement(movement); }
        finally { BYPASS.set(BYPASS.get()-1); }
    }
    private static double backOff(double value) { return Math.abs(value) <= .05 ? 0 : value-Math.copySign(.05, value); }
    private static double horizontal(Vec3d value) { return value.x*value.x+value.z*value.z; }
    private static Vec3d feet(Entity entity) { return new Vec3d(entity.getX(), entity.getBoundingBox().minY, entity.getZ()); }
    private double[] nativePoint(Vec3d point) { return nativeVector(point.subtract(anchor)); }
    private static double[] nativeVector(Vec3d vector) { return Frames.toMujoco(vector.x, vector.y, vector.z); }
    @Override public void close() {
        WORLDS.remove(world, this);
        for (Entity entity : nearby) contact(entity).clear();
        nearby = List.of(); space.clear();
    }
}
