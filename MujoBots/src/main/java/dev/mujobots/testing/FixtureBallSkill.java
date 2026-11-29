package dev.mujobots.testing;

import dev.mujobots.api.BallSkill;
import dev.mujobots.api.BallSkillProvider;
import net.minecraft.nbt.*;

/** Dimension-independent, zero-torque fixture. Never registered as an installed capability. */
public class FixtureBallSkill implements BallSkill {
    public record Provider(String robotId) implements BallSkillProvider {
        @Override public BallSkill create(dev.mujobots.api.RobotDefinition definition) { return new FixtureBallSkill(); }
    }

    private double[] targets = new double[0];
    private int countdown;
    private long steps;
    private boolean stopped;
    private double[] command = new double[0];

    @Override public void begin(Handoff state) {
        targets = state.targets(); countdown = state.countdown(); steps = 0; stopped = false;
    }
    @Override public void command(double forward, double left, boolean visible, double heading, double speed, int foot) {
        command = new double[]{forward, left, visible ? 1 : 0, heading, speed, foot};
    }
    public double[] command() { return command.clone(); }
    public boolean stopped() { return stopped; }
    @Override public double[] substep(double[] q, double[] dq, double[] orientation, double[] gyro) {
        steps++; return new double[q.length];
    }
    @Override public double[] targets() { return targets.clone(); }
    @Override public double[] lastAction() { return new double[targets.length]; }
    @Override public int countdown() { return countdown; }
    @Override public long policySteps() { return steps; }
    @Override public String modeLabel() { return "FIXTURE_BALL"; }
    @Override public void stop() { stopped = true; }
    @Override public NbtCompound save() {
        NbtCompound out = new NbtCompound();
        NbtList values = new NbtList();
        for (double target : targets) values.add(NbtDouble.of(target));
        out.put("targets", values); out.putInt("countdown", countdown);
        out.putLong("steps", steps); out.putBoolean("stopped", stopped);
        return out;
    }
    @Override public void restore(NbtCompound state) {
        NbtList values = state.getList("targets", NbtElement.DOUBLE_TYPE);
        targets = new double[values.size()];
        for (int i = 0; i < targets.length; i++) targets[i] = values.getDouble(i);
        countdown = state.getInt("countdown"); steps = state.getLong("steps"); stopped = state.getBoolean("stopped");
    }
}
