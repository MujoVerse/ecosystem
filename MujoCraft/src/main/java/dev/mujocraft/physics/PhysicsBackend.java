package dev.mujocraft.physics;

import dev.mujocraft.api.RobotModel;
import java.util.List;
import java.util.Set;

/**
 * Owner-thread physics contract. SI units; right-handed XYZ, Z up, +X Minecraft east,
 * +Y Minecraft north (-MC Z). Quaternions are body-to-world WXYZ. Scene positions
 * are relative to PhysicsWorld's Minecraft anchor; MC = anchor + (x, z, -y).
 * MJCF remains the scene interchange format. No backend may silently select another engine.
 */
public interface PhysicsBackend extends AutoCloseable {
    enum Capability { CONTACT_WRENCH, CONTACT_WRENCH_BETWEEN, EXTERNAL_WRENCH, IMPULSE, IMPULSE_AT, ENTITY_COLLISION }
    enum JointType { FREE, BALL, SLIDE, HINGE }
    enum SensorType { JOINT_POSITION, JOINT_VELOCITY, GYROSCOPE, ACCELEROMETER, OTHER }

    /** Offsets into the packed arrays returned for the requested joint names, in request order. */
    record JointLayout(String name, JointType type, int qposDimension, int qvelDimension,
                       int qposOffset, int qvelOffset) {}

    String id();
    String engineVersion();
    Set<Capability> capabilities();
    Set<SensorType> sensorTypes();
    SensorType sensorType(String name);
    List<JointLayout> jointLayout(String[] names);

    default void require(Capability capability) {
        if (!capabilities().contains(capability)) throw unsupported(capability.toString());
    }
    default UnsupportedOperationException unsupported(String operation) {
        return new UnsupportedOperationException("Physics backend '" + id() + "' does not support " + operation);
    }

    default void rebuild(String xml) { rebuild(xml, new RobotModel[0]); }
    void rebuild(String xml, RobotModel[] attachments);
    void step(int substeps);
    double time();
    void time(double value);
    double timestep();
    void timestep(double value);
    double[] jointPositions(String[] names);
    void jointPositions(String[] names, double[] values);
    double[] jointVelocities(String[] names);
    void jointVelocities(String[] names, double[] values);
    double[] controls(String[] names);
    void controls(String[] names, double[] values);
    double[] sensor(String name);
    /** Seven values per named body: scene XYZ and quaternion WXYZ, current forward kinematics. */
    double[] bodyPoses(String[] names);
    /** World linear XYZ followed by world angular XYZ, at the body's inertial COM. */
    double[] bodyVelocity(String name);
    /** Free-root state: scene XYZ, WXYZ, world linear XYZ, body-local angular XYZ. */
    double[] state(String bodyName);
    void setState(String bodyName, double[] state);

    /** Opaque, backend/model-tagged named integration state; excludes shared scene time. */
    default byte[] snapshot() { return snapshot(""); }
    byte[] snapshot(String prefix);
    /** Rejects another backend or a changed captured model before modifying any state. */
    void restore(byte[] snapshot);

    /** Persistent world force XYZ, torque XYZ about the body's inertial COM. */
    default void externalWrench(String body, double[] forceTorque) { throw unsupported("EXTERNAL_WRENCH"); }
    /** Contact force/torque on a body's subtree, in world axes about its inertial COM. */
    default double[] contactWrench(String body) { throw unsupported("CONTACT_WRENCH"); }
    /** Contact wrench ON first's subtree FROM second's subtree, about first's inertial COM. */
    default double[] contactWrenchBetween(String first, String second) { throw unsupported("CONTACT_WRENCH_BETWEEN"); }
    /** World impulse at a free body's COM, N s. */
    default void impulse(String bodyName, double x, double y, double z) { throw unsupported("IMPULSE"); }
    /** World impulse at a scene-world point on any named body. */
    default void impulseAt(String bodyName, double[] impulse, double[] point) { throw unsupported("IMPULSE_AT"); }
    /** Non-world collision geoms, including attached articulated models; stable until rebuild. */
    default List<ColliderGeometry> collisionGeometry() { throw unsupported("ENTITY_COLLISION"); }
    /** Thirteen values per geometry: XYZ, WXYZ, linear and angular world velocity at its center. */
    default double[] collisionPoses() { throw unsupported("ENTITY_COLLISION"); }
    /** Equal/opposite, inelastic normal contact. Returns the impulse ON the vanilla entity. */
    default double collideEntity(int geometry, double[] point, double[] normal, double[] velocity, double mass) {
        throw unsupported("ENTITY_COLLISION");
    }
    /** Native world impulse at a point on a compiled collider, including unnamed bodies. */
    default void colliderImpulse(int geometry, double[] point, double[] impulse) { throw unsupported("ENTITY_COLLISION"); }
    @Override void close();
}
