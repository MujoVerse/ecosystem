package dev.mujobots.script;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.ToIntFunction;

/** Tick order is independent of JSON array order; equal ticks retain author order. */
public final class StepScheduler<T> {
    private final List<T> steps;
    private final ToIntFunction<T> tick;
    private int next;

    public StepScheduler(List<T> steps, ToIntFunction<T> tick) {
        this.steps = new ArrayList<>(steps);
        this.tick = tick;
        this.steps.sort(Comparator.comparingInt(tick));
    }

    public T poll(int currentTick) {
        if (finished() || tick.applyAsInt(steps.get(next)) > currentTick) return null;
        return steps.get(next++);
    }

    public boolean finished() { return next == steps.size(); }

    public void stop() { next = steps.size(); }
}
