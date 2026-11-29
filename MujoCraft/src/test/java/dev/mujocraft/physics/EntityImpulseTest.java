package dev.mujocraft.physics;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class EntityImpulseTest {
    private static final String SCENE = """
        <mujoco><option gravity="0 0 0"/><worldbody>
        <geom type="plane" size="10 10 .1"/>
        <body name="box" pos="0 0 1"><freejoint/>
        <geom type="box" size=".5 .5 .5" mass="80"/>
        <geom type="sphere" size="2" contype="0" conaffinity="0" mass="0"/>
        </body></worldbody></mujoco>
        """;
    @Test void exportsOnlyPhysicalGeometryWithNativePoses() {
        try (var physics = new NativePhysicsWorld()) {
            physics.rebuild(SCENE);
            var geometry = physics.collisionGeometry();
            assertEquals(1, geometry.size());
            assertEquals(6, geometry.getFirst().type());
            double[] poses = physics.collisionPoses();
            assertEquals(13, poses.length); assertEquals(1, poses[2], 1e-10);
        }
    }
    @Test void equalMassContactConservesLinearMomentum() {
        try (var physics = new NativePhysicsWorld()) {
            physics.rebuild(SCENE);
            int geometry = physics.collisionGeometry().getFirst().id();
            double impulse = physics.collideEntity(geometry, new double[]{-.5,0,1}, new double[]{-1,0,0}, new double[]{2,0,0}, 80);
            assertEquals(80, impulse, 1e-8);
            assertEquals(1, physics.state("box")[7], 1e-8);
            assertEquals(160, 80*(2-impulse/80)+80*physics.state("box")[7], 1e-8);
            assertEquals(0, physics.time(), 0);
        }
    }
    @Test void separatingEntityReceivesNoAdhesionImpulse() {
        try (var physics = new NativePhysicsWorld()) {
            physics.rebuild(SCENE);
            int geometry = physics.collisionGeometry().getFirst().id();
            assertEquals(0, physics.collideEntity(geometry, new double[]{-.5,0,1}, new double[]{-1,0,0}, new double[]{-2,0,0}, 80), 0);
        }
    }
    @Test void offCenterImpactTransfersAngularMomentum() {
        try (var physics = new NativePhysicsWorld()) {
            physics.rebuild(SCENE);
            int geometry = physics.collisionGeometry().getFirst().id();
            physics.colliderImpulse(geometry, new double[]{.5,0,1}, new double[]{0,0,-40});
            double[] state = physics.state("box");
            assertEquals(-.5, state[9], 1e-8);
            assertTrue(Math.abs(state[11]) > .1);
            assertThrows(IllegalArgumentException.class, () -> physics.collideEntity(geometry,
                new double[]{0,0,0}, new double[]{2,0,0}, new double[]{0,0,0}, 80));
        }
    }
    @Test void indexedContactsAlsoWorkOnUnnamedBodies() {
        try (var physics = new NativePhysicsWorld()) {
            physics.rebuild(SCENE.replace("name=\"box\"",""));
            int geometry = physics.collisionGeometry().getFirst().id();
            physics.colliderImpulse(geometry,new double[]{.5,0,1},new double[]{0,0,-40});
            double[] poses = physics.collisionPoses();
            assertEquals(-.5,poses[9],1e-8);
            assertTrue(Math.abs(poses[11])>.1);
        }
    }
    @Test void exportedCompiledMeshUsesItsRealConvexHullAndTransform() {
        try (var physics = new NativePhysicsWorld()) {
            physics.rebuild("""
                <mujoco><asset><mesh name="cube" vertex="-1 -1 -1  1 -1 -1  -1 1 -1  1 1 -1
                    -1 -1 1  1 -1 1  -1 1 1  1 1 1"/></asset>
                <worldbody><body name="mesh" pos="3 0 1"><freejoint/><geom type="mesh" mesh="cube"/></body></worldbody></mujoco>
                """);
            var geometry = physics.collisionGeometry();
            assertEquals(7,geometry.getFirst().type()); assertEquals(24,geometry.getFirst().vertices().length);
            var space = new dev.mujocraft.collision.CollisionSpace();
            space.geometry(geometry,net.minecraft.util.math.Vec3d.ZERO); space.poses(physics.collisionPoses(),true);
            var character = new net.minecraft.util.math.Box(-.3,0,-.3,.3,1.8,.3);
            assertEquals(1.701,space.move(character,new net.minecraft.util.math.Vec3d(10,0,0),-1).movement().x,.01);
        }
    }
    @Test void colliderIdentitySurvivesTerrainGeometryRenumbering() {
        try (var physics = new NativePhysicsWorld()) {
            physics.rebuild(SCENE);
            var before = physics.collisionGeometry().getFirst();
            physics.rebuild(SCENE.replace("<worldbody>","<worldbody><geom type=\"box\" pos=\"20 0 0\" size=\"1 1 1\"/>"));
            var after = physics.collisionGeometry().getFirst();
            assertNotEquals(before.id(),after.id());
            assertEquals(before.key(),after.key());
        }
    }
}
