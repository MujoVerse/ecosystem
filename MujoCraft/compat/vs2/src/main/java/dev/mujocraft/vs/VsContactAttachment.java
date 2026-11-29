package dev.mujocraft.vs;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonIgnore;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.valkyrienskies.core.api.ships.PhysShip;
import org.valkyrienskies.core.api.ships.ShipPhysicsListener;
import org.valkyrienskies.core.api.world.PhysLevel;

import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/** VS serializes this attachment together with its real ship. No Minecraft world is accessed here. */
@JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.ANY,
    getterVisibility = JsonAutoDetect.Visibility.NONE, isGetterVisibility = JsonAutoDetect.Visibility.NONE,
    setterVisibility = JsonAutoDetect.Visibility.NONE)
public final class VsContactAttachment implements ShipPhysicsListener {
    public static final int MAX_BODIES = 32;

    /** One free MuJoCo box in this ship's contact scene and the vanilla entities that show/target it. */
    @JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.ANY,
        getterVisibility = JsonAutoDetect.Visibility.NONE, isGetterVisibility = JsonAutoDetect.Visibility.NONE,
        setterVisibility = JsonAutoDetect.Visibility.NONE)
    public static final class Body {
        public String block = "minecraft:gold_block";
        public double halfExtent = ContactScene.DEFAULT_PROBE.halfExtent();
        public double mass = ContactScene.DEFAULT_PROBE.mass();
        /** MuJoCo free-joint state relative to the attachment anchor: pos, quat(wxyz), lin vel, ang vel (body). */
        public volatile double[] state;
        public String displayUuid;
        public String hitboxUuid;

        public Body() {}
        public Body(String block, double halfExtent, double mass, double[] state) {
            this.block = block; this.halfExtent = halfExtent; this.mass = mass; this.state = state;
        }
        ContactScene.BodySpec spec() { return new ContactScene.BodySpec(halfExtent, mass); }
    }

    public double[] anchor = new double[3];
    public List<double[]> boxes = new ArrayList<>();
    public double[] capturedCenterOfMass = new double[3];
    /** Optional static terrain plane (Minecraft world Y) captured when bodies were added. */
    public boolean hasGround;
    public double groundY;
    /** Copy-on-write: replaced as a whole under this object's lock, read freely by the game thread. */
    public volatile List<Body> bodies = new ArrayList<>();
    public volatile byte[] integrationState;
    public volatile long physicsSteps;
    public volatile double simulationSeconds;
    public volatile double[] lastForce = new double[3];
    public volatile double[] accumulatedImpulse = new double[3];
    public volatile String failure;
    public volatile boolean paused;

    @JsonIgnore private transient ContactScene scene;
    @JsonIgnore private transient boolean closed;
    /** {body, Jx, Jy, Jz, px, py, pz}: Minecraft world axes, point relative to anchor. Not persisted. */
    @JsonIgnore private final transient Queue<double[]> pendingImpulses = new ConcurrentLinkedQueue<>();

    public VsContactAttachment() {}

    @JsonIgnore public Body body(int index) { return bodies.get(index); }

    @Override public void physTick(PhysShip ship, PhysLevel level) {
        throw new IllegalStateException("MuJoCraft requires the VS2 delta-bearing physics callback");
    }

    @Override public synchronized void physTick(PhysShip ship, PhysLevel level, double delta) {
        List<Body> current = bodies;
        if (closed || paused || failure != null || current.isEmpty() || !(ship.getMass() > 0)) return;
        try {
            // positionInWorld is a pivot in model space. Resolve actual COM explicitly.
            Vector3d comWorld = ship.getTransform().getShipToWorld().transformPosition(
                new Vector3d(capturedCenterOfMass[0], capturedCenterOfMass[1], capturedCenterOfMass[2]));
            ContactScene.ShipFrame frame = new ContactScene.ShipFrame(
                new Vector3d(comWorld).sub(anchor[0], anchor[1], anchor[2]),
                new Quaterniond(ship.getTransform().getShipToWorldRotation()),
                new Vector3d(ship.getVelocity()), new Vector3d(ship.getAngularVelocity()),
                new Vector3d(), ship.getMass(), new Matrix3d(ship.getMomentOfInertia()));
            if (scene == null) {
                scene = new ContactScene(boxes, frame, current.stream().map(Body::spec).toList(),
                    current.stream().map(body -> body.state).toList(), integrationState, simulationSeconds,
                    hasGround ? groundY - anchor[1] : Double.NaN);
            }
            for (double[] hit; (hit = pendingImpulses.poll()) != null; ) {
                scene.impulseAt((int) hit[0], new double[] {hit[1], hit[2], hit[3]}, new double[] {hit[4], hit[5], hit[6]});
            }
            ContactScene.Result result = scene.step(frame, delta);
            // These are average forces, not impulses. VS integrates them once over delta.
            ship.applyWorldForce(new Vector3d(result.force()), comWorld);
            ship.applyWorldTorque(new Vector3d(result.torque()));
            for (int index = 0; index < current.size(); index++) current.get(index).state = result.bodyStates().get(index);
            integrationState = result.integrationState();
            lastForce = result.force();
            double[] previous = accumulatedImpulse;
            accumulatedImpulse = new double[] {previous[0] + lastForce[0] * delta,
                previous[1] + lastForce[1] * delta, previous[2] + lastForce[2] * delta};
            physicsSteps += result.substeps();
            simulationSeconds += delta;
        } catch (RuntimeException error) {
            // An exception escaping a listener would break the entire VS physics pipeline.
            failure = error.getClass().getSimpleName() + ": " + error.getMessage();
            if (scene != null) { scene.close(); scene = null; }
            MujoCraftVs.LOGGER.error("MuJoCraft contact attachment failed for ship {}", ship.getId(), error);
        }
    }

    /** Game thread: add a body; the next physics frame rebuilds the native scene with all current states. */
    public synchronized void addBody(Body body, ShipShape shape) {
        if (bodies.size() >= MAX_BODIES) throw new IllegalArgumentException("This ship already holds " + MAX_BODIES + " MuJoCo bodies");
        List<Body> next = new ArrayList<>(bodies);
        next.add(body);
        boxes = shape.boxes();
        capturedCenterOfMass = shape.centerOfMass();
        hasGround = shape.hasGround();
        groundY = shape.groundY();
        bodies = next;
        // The integration snapshot is matched per named joint, so existing bodies keep warm-start data.
        if (scene != null) { scene.close(); scene = null; }
    }

    /** Game thread: remove every body and return them so their display entities can be discarded. */
    public synchronized List<Body> clearBodies() {
        List<Body> removed = bodies;
        bodies = new ArrayList<>();
        integrationState = null;
        pendingImpulses.clear();
        if (scene != null) { scene.close(); scene = null; }
        return removed;
    }

    /** Any thread: queue an instantaneous impulse; applied at the start of the next VS physics frame. */
    public void queueImpulse(int body, double[] impulse, double[] worldPoint) {
        if (paused || failure != null) return;
        pendingImpulses.add(new double[] {body, impulse[0], impulse[1], impulse[2],
            worldPoint[0] - anchor[0], worldPoint[1] - anchor[1], worldPoint[2] - anchor[2]});
    }

    /** Serialized with the physics callback so unload cannot close a native world in use. */
    public synchronized void close() {
        closed = true;
        if (scene != null) { scene.close(); scene = null; }
    }

    /** Reloaded VS attachments may reuse their Java instance after a ship is loaded again. */
    public synchronized void activate() { closed = false; }

    public synchronized void pause() { paused = true; }
    public synchronized void resume() { paused = false; }

    /** Explicit initial-condition change for an impact fixture or an in-game reset. */
    public synchronized void resetBody(int index, double[] state) {
        if (scene != null) { scene.close(); scene = null; }
        bodies.get(index).state = state.clone();
        integrationState = null;
    }

    /** Ship collision boxes (relative to COM, MC axes), COM in ship coordinates, optional ground height. */
    public record ShipShape(List<double[]> boxes, double[] centerOfMass, boolean hasGround, double groundY) {}
}
