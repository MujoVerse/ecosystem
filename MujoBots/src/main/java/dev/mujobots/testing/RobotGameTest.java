package dev.mujobots.testing;

import java.lang.annotation.*;

/** Robot-dependent tests are registered only when their actual packs are present. */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface RobotGameTest {
    String templateName();
    int tickLimit();
    String batchId() default "defaultBatch";
    String pack() default "t2";
    String optIn() default "";
    boolean shooting() default false;
    boolean manualOnly() default false;
}
