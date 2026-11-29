package dev.mujocraft.world;

import dev.mujocraft.api.PhysicsParticipant;
import dev.mujocraft.api.RobotModel;
import dev.mujocraft.api.PhysicsStepListener;
import dev.mujocraft.entity.StructureEntity;
import dev.mujocraft.physics.CollisionBox;
import dev.mujocraft.physics.Frames;
import dev.mujocraft.physics.PhysicsBackend;
import dev.mujocraft.physics.PhysicsBackends;
import dev.mujocraft.physics.SceneXml;
import dev.mujocraft.physics.NativePhysicsException;
import dev.mujocraft.physics.NativePhysicsWorld;
import dev.mujocraft.MujoCraft;
import dev.mujocraft.collision.EntityCollisions;
import dev.mujocraft.collision.CollisionSync;
import net.minecraft.text.Text;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Server-thread owner of one shared scene. Rebuilds occur only at game/physics boundaries. */
public final class PhysicsWorld implements AutoCloseable {
    private static final Map<ServerWorld, PhysicsWorld> WORLDS = new IdentityHashMap<>();
    private static final List<PhysicsStepListener> STEP_LISTENERS = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final ServerWorld world;
    private final PhysicsBackend nativeWorld;
    private final EntityCollisions entityCollisions;
    private final TerrainCollector terrainCollector = new TerrainCollector();
    private final Map<UUID, StructureEntity> bodies = new LinkedHashMap<>();
    private final Map<UUID, PhysicsParticipant> participants = new LinkedHashMap<>();
    private final Map<UUID, Box> captureWindows = new LinkedHashMap<>();
    private final Set<UUID> pending = new HashSet<>();
    private final Set<UUID> pendingParticipants = new HashSet<>();
    private final PhysicsWorldState clock;
    private Vec3d anchor;
    private List<CollisionBox> terrain = List.of();
    private boolean dirty = true;
    private long rebuilds;
    private double lastTickMillis;
    private double lastPrepareMillis;
    private double lastStepMillis, lastControlMillis, lastSyncMillis;
    private long[] lastPhases = new long[3];
    private boolean compiled;
    private long nativeErrors, recoveries, recoveryRebuilds;
    private boolean reportedNativeError;

    private PhysicsWorld(ServerWorld world) {
        this.world = world;
        clock = world.getPersistentStateManager().getOrCreate(PhysicsWorldState.TYPE, "mujocraft_physics");
        nativeWorld = PhysicsBackends.create(clock.backendId);
        entityCollisions = new EntityCollisions(world, nativeWorld);
        anchor = clock.anchor;
    }
    public static PhysicsWorld get(ServerWorld world) { return WORLDS.computeIfAbsent(world, PhysicsWorld::new); }
    /** Register a server-thread observer; close the returned registration to remove it. */
    public static AutoCloseable addStepListener(PhysicsStepListener listener) {
        java.util.Objects.requireNonNull(listener, "listener");
        STEP_LISTENERS.add(listener);
        return () -> STEP_LISTENERS.remove(listener);
    }
    public String backendId() { return nativeWorld.id(); }
    public static void tickIfPresent(ServerWorld world) {
        PhysicsWorld physics = WORLDS.get(world);
        if (physics != null) physics.tick();
    }
    public static void terrainChanged(ServerWorld world, net.minecraft.util.math.BlockPos position) {
        PhysicsWorld physics = WORLDS.get(world);
        if (physics != null) physics.terrainCollector.invalidate(position);
    }
    public static void terrainChanged(ServerWorld world) {
        PhysicsWorld physics = WORLDS.get(world);
        if (physics != null) physics.terrainCollector.invalidate();
    }
    public static void unload(ServerWorld world) {
        PhysicsWorld physics = WORLDS.remove(world);
        if (physics != null) physics.close();
    }
    public static void unregisterIfPresent(ServerWorld world, StructureEntity entity) {
        PhysicsWorld physics = WORLDS.get(world);
        if (physics != null) physics.unregister(entity);
    }
    public static void unregisterIfPresent(ServerWorld world, PhysicsParticipant participant) {
        PhysicsWorld physics = WORLDS.get(world);
        if (physics != null) physics.unregister(participant);
    }

    private void establishAnchor(Vec3d position) {
        if (anchor == null) {
            anchor = position;
            clock.anchor = anchor;
            clock.markDirty();
        }
    }

    public Vec3d anchor() { return anchor == null ? Vec3d.ZERO : anchor; }
    public long substeps() { return clock.substeps; }
    public long rebuilds() { return rebuilds; }
    public double lastTickMillis() { return lastTickMillis; }
    public double lastPrepareMillis() { return lastPrepareMillis; }
    public double lastStepMillis() { return lastStepMillis; }
    public double lastControlMillis() { return lastControlMillis; }
    public double lastSyncMillis() { return lastSyncMillis; }
    public long[] lastPhaseNanos() { return lastPhases.clone(); }
    public long nativeErrors() { return nativeErrors; }
    public long recoveries() { return recoveries; }
    public long recoveryRebuilds() { return recoveryRebuilds; }
    public long collisionFallbacks() { return nativeWorld instanceof NativePhysicsWorld mujoco ? mujoco.collisionFallbacks() : 0; }

    public void register(PhysicsParticipant participant) {
        establishAnchor(participant.physicsBounds().getCenter());
        if (participants.putIfAbsent(participant.physicsId(), participant) == null) {
            pendingParticipants.add(participant.physicsId());
            dirty = true;
        }
    }

    public void unregister(PhysicsParticipant participant) {
        if (participants.remove(participant.physicsId(), participant)) dirty = true;
        pendingParticipants.remove(participant.physicsId());
        captureWindows.remove(participant.physicsId());
    }

    /** Request scene recomposition after changing an attachment or external collision geometry. */
    public void markDirty() { dirty = true; }

    public void register(StructureEntity entity) {
        if (entity.getWorld() != world) throw new IllegalArgumentException("A physical body must belong to its owning Minecraft world");
        if (entity.definition() == null || entity.definition().boxes().isEmpty()) return;
        establishAnchor(entity.getPos());
        if (bodies.putIfAbsent(entity.getUuid(), entity) == null) {
            pending.add(entity.getUuid());
            dirty = true;
        }
    }
    public void unregister(StructureEntity entity) {
        if (bodies.remove(entity.getUuid()) != null) dirty = true;
        pending.remove(entity.getUuid());
        captureWindows.remove(entity.getUuid());
    }

    public void prepareScene() {
        if (bodies.isEmpty() && participants.isEmpty()) return;
        Map<UUID,Box> currentBounds = new LinkedHashMap<>();
        bodies.values().forEach(body -> currentBounds.put(body.getUuid(),body.physicsBounds()));
        participants.values().forEach(participant -> currentBounds.put(participant.physicsId(),participant.physicsBounds()));
        // A robot can cross its own window while remaining inside another
        // actor's already captured terrain. Keep that exact terrain unchanged.
        boolean covered = captureWindows.keySet().containsAll(currentBounds.keySet())
            && TerrainCaptureWindow.coversAll(captureWindows.values(),currentBounds.values());
        List<Box> bounds = new ArrayList<>();
        currentBounds.forEach((id,box) -> bounds.add(covered ? captureWindows.get(id) : captureBounds(id,box)));
        List<CollisionBox> next = terrainCollector.collect(world, bounds, anchor);
        if (!dirty && terrain.equals(next)) return;
        List<SceneXml.Body> descriptions = new ArrayList<>();
        for (StructureEntity body : bodies.values()) {
            descriptions.add(new SceneXml.Body(body.bodyName(), body.nativeState(anchor), body.definition().boxes()));
        }
        RobotModel[] models = participants.values().stream().map(PhysicsParticipant::model).toArray(RobotModel[]::new);
        nativeWorld.rebuild(SceneXml.build(next, descriptions), models);
        if (!compiled) nativeWorld.time(clock.simulationTime);
        for (UUID id : pending) {
            StructureEntity body = bodies.get(id);
            if (body != null) nativeWorld.setState(body.bodyName(), body.nativeState(anchor));
        }
        for (UUID id : pendingParticipants) {
            PhysicsParticipant participant = participants.get(id);
            if (participant != null) participant.initialize(nativeWorld, anchor);
        }
        for (PhysicsParticipant participant : List.copyOf(participants.values())) {
            participant.afterRebuild(nativeWorld, anchor);
        }
        entityCollisions.rebuild(anchor());
        pending.clear(); pendingParticipants.clear();
        terrain = next; dirty = false; compiled = true; rebuilds++;
    }

    private Box captureBounds(UUID id,Box current) {
        Box window=captureWindows.get(id);
        if(window==null||!TerrainCaptureWindow.covers(window,current)) {
            window=TerrainCaptureWindow.around(current);
            captureWindows.put(id,window);
        }
        return window;
    }

    private void tick() {
        if (bodies.isEmpty() && participants.isEmpty()) {
            entityCollisions.clearScene();
            CollisionSync.publish(world, entityCollisions, clock.substeps);
            return;
        }
        long start = System.nanoTime();
        dev.mujocraft.physics.PhysicsTimings.reset();
        lastStepMillis = lastControlMillis = lastSyncMillis = 0;
        try {
        prepareScene();
        lastPrepareMillis=(System.nanoTime()-start)/1_000_000.0;
        List<PhysicsParticipant> active = List.copyOf(participants.values());
        List<Box> entityBounds = new ArrayList<>();
        bodies.values().forEach(body -> entityBounds.add(body.physicsBounds()));
        active.forEach(participant -> entityBounds.add(participant.physicsBounds()));
        entityCollisions.beginTick(entityBounds);
        for (int i = 0; i < 25; i++) {
            long controlStart = System.nanoTime();
            for (PhysicsParticipant participant : active) {
                participant.beforeStep(nativeWorld, clock.substeps);
            }
            if (!STEP_LISTENERS.isEmpty()) {
                double time = nativeWorld.time();
                for (PhysicsStepListener listener : STEP_LISTENERS) listener.beforeStep(world, nativeWorld, clock.substeps, time);
            }
            lastControlMillis += (System.nanoTime() - controlStart) / 1e6;
            long stepStart = System.nanoTime();
            try {
                nativeWorld.step(1);
            } catch (NativePhysicsException failure) {
                if (!recoverStep(failure)) break;
            }
            lastStepMillis += (System.nanoTime() - stepStart) / 1e6;
            entityCollisions.afterStep(nativeWorld.timestep());
            clock.substeps++;
        }
        long syncStart = System.nanoTime();
        for (StructureEntity entity : List.copyOf(bodies.values())) {
            entity.acceptNativeState(nativeWorld.state(entity.bodyName()), anchor);
        }
        for (PhysicsParticipant participant : active) participant.afterTick(nativeWorld, anchor);
        CollisionSync.publish(world, entityCollisions, clock.substeps);
        lastSyncMillis = (System.nanoTime() - syncStart) / 1e6;
        clock.simulationTime = nativeWorld.time();
        clock.markDirty();
        if (nativeWorld instanceof NativePhysicsWorld mujoco) mujoco.reportWarnings(world.getRegistryKey().getValue().toString());
        } catch (NativePhysicsException failure) {
            // Includes mj_forward during preparation, control updates, and entity sync.
            recordNativeError(failure);
            rebuildAfterFailure();
        } finally {
        lastPhases = dev.mujocraft.physics.PhysicsTimings.snapshot();
        lastTickMillis = (System.nanoTime() - start) / 1_000_000.0;
        }
    }

    private boolean recoverStep(NativePhysicsException failure) {
        recordNativeError(failure);
        if (!(nativeWorld instanceof NativePhysicsWorld mujoco)) return false;
        try {
            mujoco.restoreLastGoodWithRobustOptions();
            nativeWorld.step(1); // controls/listeners ran once; do not run them twice
            recoveries++;
            return true;
        } catch (NativePhysicsException retryFailure) {
            recordNativeError(retryFailure);
            rebuildAfterFailure();
            return false;
        }
    }

    private void rebuildAfterFailure() {
        if (!(nativeWorld instanceof NativePhysicsWorld mujoco) || !mujoco.hasCompiledScene()) { dirty = true; return; }
        try {
            mujoco.restoreCheckpointForRebuild();
            // Recomposition uses current entity geometry and the last valid integration
            // state. Existing participants remain registered; initialize is NOT rerun.
            dirty = true;
            prepareScene();
            recoveryRebuilds++;
            clock.simulationTime = nativeWorld.time();
            clock.markDirty();
        } catch (NativePhysicsException rebuildFailure) {
            recordNativeError(rebuildFailure);
            dirty = true; // keep the server alive; preparation is retried next tick
        }
    }

    private void recordNativeError(NativePhysicsException failure) {
        nativeErrors++;
        if (reportedNativeError) return;
        reportedNativeError = true;
        String dimension = world.getRegistryKey().getValue().toString();
        String dump = System.getProperty("mujocraft.failureDump");
        if (dump != null && nativeWorld instanceof NativePhysicsWorld mujoco && mujoco.hasCompiledScene()) {
            try {
                var prefix = java.nio.file.Path.of(dump);
                java.nio.file.Files.createDirectories(prefix.toAbsolutePath().getParent());
                if (java.nio.file.Files.getFileStore(prefix.toAbsolutePath().getParent()).getUsableSpace() >= 3_000_000_000L)
                    mujoco.exportCheckpoint(prefix);
            } catch (Exception error) { MujoCraft.LOGGER.warn("Could not save MuJoCo failure checkpoint", error); }
        }
        MujoCraft.LOGGER.warn("MuJoCo recovery world={} substep={} robots={} structures={} terrain={} state={} error={}",
            dimension, clock.substeps, participants.keySet(), bodies.keySet(), terrain.size(), stateSummary(), failure.getMessage());
        for (var player : world.getPlayers()) if (world.getServer().getPlayerManager().isOperator(player.getGameProfile()))
            player.sendMessage(Text.translatable("message.mujocraft.physics.recovering", dimension, failure.getMessage()), false);
    }

    private String stateSummary() {
        var summary = new ArrayList<String>();
        for (var participant : participants.values()) {
            try {
                double[] state = nativeWorld.state(participant.model().qualified(participant.model().rootBody()));
                summary.add(String.format(java.util.Locale.ROOT, "%s xyz=[%.3f,%.3f,%.3f] speed=%.3f",
                    participant.physicsId(), state[0], state[1], state[2], Math.sqrt(state[7]*state[7]+state[8]*state[8]+state[9]*state[9])));
            } catch (RuntimeException error) { summary.add(participant.physicsId()+" unreadable"); }
        }
        return summary.toString();
    }

    public void impulse(StructureEntity body, Vec3d impulse) {
        register(body);
        prepareScene();
        double[] vector = Frames.toMujoco(impulse.x, impulse.y, impulse.z);
        nativeWorld.impulse(body.bodyName(), vector[0], vector[1], vector[2]);
        body.acceptNativeState(nativeWorld.state(body.bodyName()), anchor);
    }

    /** Impulse (N·s, Minecraft axes) at a Minecraft world point on any native body in this scene. */
    public void impulseAt(String nativeBody, Vec3d impulse, Vec3d point) {
        prepareScene();
        Vec3d origin = anchor();
        nativeWorld.impulseAt(nativeBody, Frames.toMujoco(impulse.x, impulse.y, impulse.z),
            Frames.toMujoco(point.x - origin.x, point.y - origin.y, point.z - origin.z));
    }

    /** Structure variant: registers the body if needed and publishes its new velocity at once. */
    public void impulseAt(StructureEntity body, Vec3d impulse, Vec3d point) {
        register(body);
        impulseAt(body.bodyName(), impulse, point);
        body.acceptNativeState(nativeWorld.state(body.bodyName()), anchor);
    }

    public String status() {
        return nativeWorld.id() + " " + nativeWorld.engineVersion() + ": " + bodies.size() + " structures, "
            + participants.size() + " robots, " + terrain.size()
            + " terrain boxes, " + rebuilds + " scene builds, last tick " + String.format(java.util.Locale.ROOT, "%.2f ms", lastTickMillis);
    }

    public List<StructureEntity> structures() { return List.copyOf(bodies.values()); }

    @Override public void close() {
        CollisionSync.unload(world);
        entityCollisions.close();
        nativeWorld.close(); bodies.clear(); pending.clear();
        participants.clear(); pendingParticipants.clear();
        captureWindows.clear();
    }
}
