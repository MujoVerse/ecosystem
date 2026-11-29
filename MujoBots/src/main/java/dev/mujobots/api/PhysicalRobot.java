package dev.mujobots.api;

import dev.mujocraft.api.PhysicsParticipant;
import dev.mujobots.render.PhysicsPoseFrame;
import dev.mujobots.render.PoseTimeline;
import java.util.List;

/**
 * Native-body view of a robot for trusted integrations running in the same JVM (MinePilot,
 * MineArena). Not a stable public API: it may change between releases. Motion commands still go
 * through {@link ControllableRobot}'s control source; this interface only reads state, renders,
 * and stops. Methods marked server-only must not be called on a client entity.
 */
public interface PhysicalRobot extends PhysicsParticipant {
    /** Native 2 ms steps this robot has been integrated for. */
    long physicsSteps();
    /** Learned-policy inferences across all of this robot's controllers. */
    long policySteps();
    /** Inferences of a separate ball-skill policy (T2 SHOOT, G1 AMP dribble); 0 if there is none. */
    long ballSkillPolicySteps();
    /** World-up component of the root's up axis; 1 is upright. */
    double uprightCosine();
    /** Latest requested WALK {forward m/s, lateral m/s, yaw rad/s}. Server only. */
    double[] walkCommand();
    /** Zero WALK and end any active ball skill. Server only. */
    void stopMotion();
    /** True while a ball skill (SHOOT, kick, dribble) drives the body instead of WALK. */
    boolean ballSkillActive();
    /** Nominal standing height of the root body above the feet, metres. */
    double standingHeight();
    /** Display pose on the shared render timeline; may be null before the first sample arrives. */
    PoseTimeline.Sample renderSample(float delta);
    /** Recently received native pose frames behind {@link #renderSample}, for render diagnostics. */
    List<PhysicsPoseFrame> renderFrames();
    /** Index of an unqualified body name in {@link #renderSample} links, or -1 if unknown. */
    int bodyIndex(String body);
    /** Unqualified root body name. */
    String rootBody();
    /** Unqualified body that carries the first-person view. */
    String viewBody();
    /** Eye position in {@link #viewBody()}'s frame, Minecraft axes (x forward, y up), metres. */
    double[] viewOffset();
    /** Qualified native body names used for foot-ball contact. Server only. */
    List<String> footBodies();
    /** Model provenance and ordered names for trajectory export. Server only. */
    dev.mujobots.recording.RecordingLayout recordingLayout();
    /** Last policy output in recordingLayout().joints() order; exporter sorts it by name. Empty if unavailable. */
    default double[] lastPolicyAction() { return new double[0]; }
    /** Current action producer; used as a per-frame dictionary code in recordings. */
    default String recordingPolicy() { return "unavailable"; }
    /** Reference actually used for the latest policy inference, or null if there is none. */
    default com.google.gson.JsonObject recordingReference() { return null; }
}
