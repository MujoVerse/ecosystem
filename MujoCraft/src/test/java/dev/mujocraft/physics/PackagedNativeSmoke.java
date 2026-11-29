package dev.mujocraft.physics;

import java.util.List;

/** Runs with only the remapped mod jar and this test class: no build resource directory or Python. */
public final class PackagedNativeSmoke {
    public static void main(String[] args) {
        try (var physics = PhysicsBackends.create(PhysicsBackends.MUJOCO)) {
            physics.rebuild(SceneXml.build(
                List.of(new CollisionBox(-3, -1, -3, 3, 0, 3)),
                List.of(new SceneXml.Body("packaged_body", new double[] {0, 0, 3, 1, 0, 0, 0},
                    List.of(new CollisionBox(-.5, -.5, -.5, .5, .5, .5))))));
            physics.step(1000);
            double height = physics.state("packaged_body")[2];
            if (!Double.isFinite(height) || Math.abs(height - .5) > .02) {
                throw new AssertionError("Unexpected packaged contact height: " + height);
            }
            System.out.println("Packaged native smoke passed: MuJoCo " + PhysicsBackends.version(PhysicsBackends.MUJOCO) + ", resting height=" + height);
        }
    }
}
