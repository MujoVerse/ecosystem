package dev.mujobots.script;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class StepSchedulerTest {
    private record Step(int tick, String action) {}

    @Test void lateCommandBeforeCameraPairsDoesNotBatchAllViewsAtItsTick() {
        var scheduler = new StepScheduler<>(List.of(
            new Step(295, "list"), new Step(120, "front"), new Step(135, "front.png"),
            new Step(160, "side"), new Step(175, "side.png"), new Step(360, "exit")), Step::tick);
        String pose = "initial";
        List<String> screenshots = new ArrayList<>();
        for (int tick = 1; tick <= 360; tick++) {
            Step step;
            while ((step = scheduler.poll(tick)) != null) {
                if (step.action().endsWith(".png")) screenshots.add(tick + ":" + pose);
                else if (step.action().equals("front") || step.action().equals("side")) pose = step.action();
            }
        }
        assertEquals(List.of("135:front", "175:side"), screenshots);
        assertTrue(scheduler.finished());
    }

    @Test void equalTicksKeepAuthorOrderAndPollingCanWaitForARender() {
        var scheduler = new StepScheduler<>(List.of(new Step(20, "path"), new Step(20, "shot"),
            new Step(20, "other-path"), new Step(40, "exit")), Step::tick);
        assertNull(scheduler.poll(19));
        assertEquals("path", scheduler.poll(20).action());
        assertEquals("shot", scheduler.poll(20).action());
        // ClientScript stops polling after a screenshot until a frame has rendered.
        assertEquals("other-path", scheduler.poll(21).action());
        assertNull(scheduler.poll(39));
        assertFalse(scheduler.finished());
        assertEquals("exit", scheduler.poll(40).action());
        assertTrue(scheduler.finished());
        assertNull(scheduler.poll(100));
    }

    @Test void stopDiscardsRemainingActions() {
        var scheduler = new StepScheduler<>(List.of(new Step(1, "exit"), new Step(2, "path")), Step::tick);
        assertEquals("exit", scheduler.poll(1).action());
        scheduler.stop();
        assertTrue(scheduler.finished());
        assertNull(scheduler.poll(2));
    }
}
