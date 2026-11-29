package dev.mujobots.render;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** One delayed, monotonic display clock shared by all tracked physical objects in a world. */
public final class RenderTimelineClock {
    public static final int STEPS_PER_TICK=25,DISPLAY_DELAY_STEPS=50;
    private final Map<UUID,PoseTimeline> sources=new LinkedHashMap<>();
    private final Map<UUID,PoseTimeline.Sample> displayed=new HashMap<>();
    private long endStep=Long.MIN_VALUE,offset;
    private double selectedStep=Double.NaN,lastClientTime=Double.NaN;

    public void register(UUID id,PoseTimeline timeline) { sources.put(id,timeline); }
    public void remove(UUID id) { sources.remove(id); displayed.remove(id); }

    public void acceptClock(long endNativeStep,long endServerWorldTick) {
        if (endNativeStep<endStep) return;
        endStep=endNativeStep;
        offset=endNativeStep-STEPS_PER_TICK*endServerWorldTick;
    }

    /**
     * Select one time for this render frame. All sources hold together if any
     * source stops delivering data; cached display poses survive history eviction.
     */
    public double query(double clientWorldTimePlusDelta) {
        if (Double.compare(clientWorldTimePlusDelta,lastClientTime)==0) return selectedStep;
        lastClientTime=clientWorldTimePlusDelta;
        if (endStep==Long.MIN_VALUE || sources.isEmpty()) return selectedStep;
        long oldest=Long.MIN_VALUE,latest=Long.MAX_VALUE;
        for (PoseTimeline timeline:sources.values()) {
            if (timeline.isEmpty()) return selectedStep;
            oldest=Math.max(oldest,timeline.oldestStep());
            latest=Math.min(latest,timeline.latestStep());
        }
        if (oldest>latest || (!Double.isNaN(selectedStep) && selectedStep>latest)) return selectedStep;
        double requested=clientWorldTimePlusDelta*STEPS_PER_TICK+offset-DISPLAY_DELAY_STEPS;
        double next=Math.max(oldest,Math.min(latest,requested));
        if (!Double.isNaN(selectedStep)) next=Math.max(selectedStep,next);
        selectedStep=next;
        for (var source:sources.entrySet()) displayed.put(source.getKey(),source.getValue().sample(selectedStep));
        return selectedStep;
    }

    /** Returns the cached common-time pose, or null before the first shared bracket exists. */
    public PoseTimeline.Sample sample(UUID id,double clientWorldTimePlusDelta) {
        query(clientWorldTimePlusDelta);
        return displayed.get(id);
    }
}
