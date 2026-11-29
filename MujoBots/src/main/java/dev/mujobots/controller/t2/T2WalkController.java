package dev.mujobots.controller.t2;

import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtDouble;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.NbtElement;

import java.util.Arrays;

/** Pinned Arena WALK semantics: 50 Hz history/inference and per-substep torque PD. */
public final class T2WalkController {
    private final T2Pack pack;
    private final double[] reference = new double[23];
    private final double[] history = new double[800];
    private final double[] requested = new double[3], smoothed = new double[3], previousSmoothed = new double[3];
    private final double[] takeoverStart = new double[31];
    private double[] targets;
    private final double[] lastAction = new double[31];
    private double yawTarget;
    private boolean started, yawInitialized;
    private int takeoverStep, countdown;
    private long policySteps;

    public T2WalkController(T2Pack pack) {
        this.pack = pack;
        targets = pack.defaults.clone();
        for (int i = 0; i < 23; i++) reference[i] = pack.defaults[pack.policyIndices[i]];
        for (int i = 0; i < 23; i++) if (pack.joints[pack.policyIndices[i]].contains("knee_pitch")) reference[i] = .05;
    }

    public void command(double vx, double vy, double yaw) {
        var values=dev.mujobots.api.RobotSpeedLimits.Envelope.of(pack.walkEnvelope()).clamp(vx,vy,yaw);
        System.arraycopy(values,0,requested,0,3);
    }
    public double[] command() { return requested.clone(); }
    public long policySteps() { return policySteps; }
    public int countdown() { return countdown; }
    public double[] targets() { return targets.clone(); }
    /** Clamped network output, zero in joints not driven by the 23-output WALK policy. */
    public double[] lastAction() { return lastAction.clone(); }

    public double[] substep(double[] positions, double[] velocities, double[] quaternionWxyz, double[] localGyro) {
        if (countdown == 0) {
            infer(positions, velocities, quaternionWxyz, localGyro);
            countdown = 10;
        }
        countdown--;
        double[] torque = new double[31];
        for (int i = 0; i < torque.length; i++) torque[i] = pack.kp[i] * (targets[i] - positions[i]) - pack.kd[i] * velocities[i];
        return torque;
    }

    private void infer(double[] positions, double[] velocities, double[] q, double[] gyro) {
        long phaseStart=dev.mujocraft.physics.PhysicsTimings.start();
        double yaw = Math.atan2(2 * (q[0] * q[3] + q[1] * q[2]), 1 - 2 * (q[2] * q[2] + q[3] * q[3]));
        if (!started) {
            System.arraycopy(positions, 0, takeoverStart, 0, 31);
            started = true;
        }
        if (!yawInitialized) { yawTarget = yaw; yawInitialized = true; }
        command(requested[0],requested[1],requested[2]);
        double[] envelope=pack.walkEnvelope();
        double[] max = {envelope[1], envelope[2], envelope[3]},
            min = {envelope[0], -envelope[2], -envelope[3]}, rate = {5, 4, 4}, processed = new double[3];
        for (int i = 0; i < 3; i++) {
            smoothed[i] += clamp(requested[i] - smoothed[i], -.02 * rate[i], .02 * rate[i]);
            processed[i] = Math.abs(smoothed[i]) < .1 ? 0 : clamp(smoothed[i], min[i], max[i]);
        }
        yawTarget += .02 * processed[2];
        double norm = Math.sqrt(processed[0] * processed[0] + processed[1] * processed[1] + processed[2] * processed[2]);
        if (norm < 1e-8 || Math.abs(previousSmoothed[2] - smoothed[2]) > 1e-8) yawTarget = yaw;
        System.arraycopy(smoothed, 0, previousSmoothed, 0, 3);
        System.arraycopy(history, 80, history, 0, 720);
        int index = 720;
        for (double value : gyro) history[index++] = value;
        // Inverse root orientation projects the world-down vector into the IMU frame.
        history[index++] = -2 * (q[1] * q[3] - q[0] * q[2]);
        history[index++] = -2 * (q[2] * q[3] + q[0] * q[1]);
        history[index++] = -(1 - 2 * (q[1] * q[1] + q[2] * q[2]));
        for (double value : processed) history[index++] = value;
        for (int i = 0; i < 23; i++) history[index++] = positions[pack.policyIndices[i]] - reference[i];
        for (int i = 0; i < 23; i++) history[index++] = velocities[pack.policyIndices[i]];
        for (int i = 0; i < 23; i++) history[index++] = clamp((targets[pack.policyIndices[i]] - reference[i]) / .25, -10, 10);
        history[index++] = clamp(Math.atan2(Math.sin(yawTarget - yaw), Math.cos(yawTarget - yaw)), -.5, .5);
        history[index] = norm >= .1 ? 10 : 0;
        double[] observation = history.clone();
        for (int i = 0; i < observation.length; i++) observation[i] = clamp(observation[i], -100, 100);
        dev.mujocraft.physics.PhysicsTimings.finish(dev.mujocraft.physics.PhysicsTimings.OBSERVATION,phaseStart);
        float[] action = pack.walk.predict(observation);
        for (int i = 0; i < 23; i++) lastAction[pack.policyIndices[i]] = clamp(action[i], -10, 10);
        double[] target = pack.defaults.clone();
        for (int i = 0; i < 23; i++) target[pack.policyIndices[i]] = (float) (reference[i] + .25 * clamp(action[i], -10, 10));
        if (takeoverStep < 20) {
            double t = ++takeoverStep / 20.;
            double alpha = t * t * t * (10 + t * (-15 + 6 * t));
            for (int i = 0; i < 31; i++) target[i] = takeoverStart[i] + alpha * (target[i] - takeoverStart[i]);
        }
        for (int i = 0; i < 31; i++) target[i] = (float) target[i];
        targets = target;
        policySteps++;
    }

    /** Maintain actual physical/action history while another ball skill owns control. */
    public void observeInactive(double[] positions, double[] velocities, double[] q, double[] gyro, double[] actualTargets) {
        if (countdown == 0) {
            System.arraycopy(history, 80, history, 0, 720);
            int index = 720;
            for (double value : gyro) history[index++] = value;
            history[index++] = -2 * (q[1] * q[3] - q[0] * q[2]);
            history[index++] = -2 * (q[2] * q[3] + q[0] * q[1]);
            history[index++] = -(1 - 2 * (q[1] * q[1] + q[2] * q[2]));
            index += 3; // Inactive walk command, heading error and stand flag remain zero.
            Arrays.fill(history, 726, 729, 0);
            for (int i = 0; i < 23; i++) history[index++] = positions[pack.policyIndices[i]] - reference[i];
            for (int i = 0; i < 23; i++) history[index++] = velocities[pack.policyIndices[i]];
            for (int i = 0; i < 23; i++) history[index++] = clamp((actualTargets[pack.policyIndices[i]] - reference[i]) / .25, -10, 10);
            history[index++] = 0; history[index] = 0;
            Arrays.fill(smoothed, 0); Arrays.fill(previousSmoothed, 0);
            yawInitialized = false;
            countdown = 10;
        }
        countdown--;
        targets = actualTargets.clone();
    }

    /** Retain locomotion history and skip the startup ramp after an active skill. */
    public void resumeAfterSkill(double[] actualTargets, int inheritedCountdown) {
        targets = actualTargets.clone();
        countdown = inheritedCountdown;
        started = true; yawInitialized = false; takeoverStep = 20;
    }

    /** Arena resets locomotion history after get-up before smoothly adopting the live posture. */
    public void resetAfterRecovery() {
        Arrays.fill(history,0);Arrays.fill(requested,0);Arrays.fill(smoothed,0);Arrays.fill(previousSmoothed,0);
        targets=pack.defaults.clone();started=yawInitialized=false;takeoverStep=countdown=0;
    }

    public NbtCompound save() {
        NbtCompound out = new NbtCompound();
        put(out, "history", history); put(out, "requested", requested); put(out, "smoothed", smoothed);
        put(out, "previousSmoothed", previousSmoothed); put(out, "takeoverStart", takeoverStart); put(out, "targets", targets);
        out.putDouble("yawTarget", yawTarget); out.putBoolean("started", started); out.putBoolean("yawInitialized", yawInitialized);
        out.putInt("takeoverStep", takeoverStep); out.putInt("countdown", countdown); out.putLong("policySteps", policySteps);
        return out;
    }
    public void restore(NbtCompound in) {
        get(in, "history", history); get(in, "requested", requested); get(in, "smoothed", smoothed);
        get(in, "previousSmoothed", previousSmoothed); get(in, "takeoverStart", takeoverStart); get(in, "targets", targets);
        yawTarget = in.getDouble("yawTarget"); started = in.getBoolean("started");
        yawInitialized = in.contains("yawInitialized") ? in.getBoolean("yawInitialized") : started;
        takeoverStep = in.getInt("takeoverStep"); countdown = in.getInt("countdown"); policySteps = in.getLong("policySteps");
    }
    private static void put(NbtCompound out, String name, double[] values) {
        NbtList list = new NbtList();
        for (double value : values) list.add(NbtDouble.of(value));
        out.put(name, list);
    }
    private static void get(NbtCompound in, String name, double[] values) {
        NbtList list = in.getList(name, NbtElement.DOUBLE_TYPE);
        if (list.size() != values.length) throw new IllegalArgumentException("Controller state size changed: " + name);
        for (int i = 0; i < values.length; i++) values[i] = list.getDouble(i);
    }
    private static double clamp(double value, double min, double max) { return Math.max(min, Math.min(max, value)); }
}
