package dev.mujocraft.collision;

import dev.mujocraft.physics.ColliderGeometry;
import dev.mujocraft.physics.Frames;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

final class CollisionSpaceTest {
    private static final Box CHARACTER = new Box(-.3, 0, -.3, .3, 1.8, .3);
    private static ColliderGeometry box(int id, double x, double y, double z) {
        return new ColliderGeometry(id, id+1, 6, x, z, y, new float[0]);
    }
    private static double[] pose(double x, double y, double z, double yaw) {
        double[] p = Frames.toMujoco(x, y, z), q = Frames.quaternionToMujoco(Math.cos(yaw/2), 0, Math.sin(yaw/2), 0);
        return new double[]{p[0],p[1],p[2],q[0],q[1],q[2],q[3],0,0,0,0,0,0};
    }
    private static CollisionSpace space(ColliderGeometry geometry, double[] pose) {
        CollisionSpace space = new CollisionSpace();
        space.geometry(List.of(geometry), Vec3d.ZERO); space.poses(pose, true);
        return space;
    }
    @Test void sweptCharacterCannotTunnelThroughAThinWall() {
        CollisionSpace space = space(box(0, .025, 2, 2), pose(3, 1, 0, 0));
        var result = space.move(CHARACTER, new Vec3d(20, 0, 0), -1);
        assertEquals(2.676, result.movement().x, .01);
        assertFalse(result.contacts().isEmpty());
        assertEquals(-1, result.contacts().getFirst().normal().x, .01);
    }
    @Test void wallContactSlidesWithoutDeletingTangentialMotion() {
        CollisionSpace space = space(box(0, .1, 2, 20), pose(1, 1, 0, 0));
        Vec3d movement = space.move(CHARACTER, new Vec3d(2, 0, 3), -1).movement();
        assertEquals(.601, movement.x, .01); assertEquals(3, movement.z, .01);
    }
    @Test void floorSupportsFeetWithoutMakingTheWholeSceneSolid() {
        CollisionSpace space = space(box(0, 2, .25, 2), pose(0, -.25, 0, 0));
        var result = space.move(CHARACTER.offset(0, 2, 0), new Vec3d(0, -5, 0), -1);
        assertEquals(-2.001, result.movement().y, .01);
        assertNotNull(space.support(CHARACTER));
        assertNull(space.support(CHARACTER.offset(5, 0, 0)));
        assertEquals(new Vec3d(0, 2, 0), space.move(CHARACTER, new Vec3d(0, 2, 0), -1).movement());
    }
    @Test void overlapUsesAnActualSurfaceNormal() {
        CollisionSpace space = space(box(0, .5, .5, .5), pose(0, -.4, 0, 0));
        var result = space.move(CHARACTER, Vec3d.ZERO, -1);
        assertTrue(result.movement().y > .095 && result.movement().y < .11, result.toString());
    }
    @Test void platformCarriesAnOffCenterPointThroughTranslationRotationAndElevation() {
        CollisionSpace space = space(box(0, 3, .25, 3), pose(0, -.25, 0, 0));
        Vec3d feet = new Vec3d(2, 0, 0);
        space.poses(pose(1, .75, 0, Math.PI/2), false);
        Vec3d moved = feet.add(space.carry(0, feet));
        assertEquals(1, moved.x, 1e-5); assertEquals(1, moved.y, 1e-5); assertEquals(-2, moved.z, 1e-5);
        assertEquals(-90, space.yawChange(0), 1e-4);
    }
    @Test void sceneAnchorPreservesPrecisionFarFromWorldOrigin() {
        CollisionSpace space = new CollisionSpace();
        Vec3d anchor = new Vec3d(29_000_000, 100, -29_000_000);
        space.geometry(List.of(box(0, .1, 2, 2)), anchor);
        space.poses(pose(1, 1, 0, 0), true);
        var movement = space.move(CHARACTER.offset(anchor), new Vec3d(2, 0, 0), -1).movement();
        assertEquals(.601, movement.x, .01);
    }
    @Test void replacingOrClearingSceneRemovesOldCollision() {
        CollisionSpace space = space(box(0, .1, 2, 2), pose(1, 1, 0, 0));
        space.clear();
        assertEquals(new Vec3d(2, 0, 0), space.move(CHARACTER, new Vec3d(2, 0, 0), -1).movement());
        assertNull(space.support(CHARACTER));
    }
    @Test void currentPoseDimensionsAllowCrouchingThroughALowOpening() {
        CollisionSpace space = space(box(0, 1, .25, 2), pose(0, 1.85, 0, 0));
        Vec3d requested = new Vec3d(6,0,0);
        assertTrue(space.move(CHARACTER.offset(-3,0,0),requested,-1).movement().x < 2);
        Box crouching = new Box(-.3,0,-.3,.3,1.5,.3).offset(-3,0,0);
        assertEquals(6,space.move(crouching,requested,-1).movement().x,1e-6);
    }
    @Test void compoundGeometryDoesNotFillTheEmptyGapBetweenBlocks() {
        CollisionSpace space = new CollisionSpace();
        space.geometry(List.of(box(0,.5,2,2),box(1,.5,2,2)),Vec3d.ZERO);
        double[] poses = new double[26];
        System.arraycopy(pose(-1.5,1,0,0),0,poses,0,13);
        System.arraycopy(pose(1.5,1,0,0),0,poses,13,13);
        space.poses(poses,true);
        assertEquals(new Vec3d(0,0,6),space.move(CHARACTER.offset(0,0,-3),new Vec3d(0,0,6),-1).movement());
    }
    @Test void movingThinBodyCannotSkipPastAStationaryCharacterBetweenSamples() {
        CollisionSpace space = space(box(0,.025,2,2),pose(-2,1,0,0));
        space.poses(pose(2,1,0,0),false);
        var push = space.push(CHARACTER,-1);
        assertTrue(push.movement().x > 2.31 && push.movement().x < 2.34,push.toString());
        assertFalse(push.contacts().isEmpty());
    }
    @Test void stableShapeIdentityKeepsPlatformTransformAcrossARebuild() {
        CollisionSpace space = space(box(0,2,.25,2),pose(0,-.25,0,0));
        var replacement = new ColliderGeometry(15,8,6,2,2,.25,new float[0],"geometry_0");
        var remapping = space.rebuild(List.of(replacement),Vec3d.ZERO,pose(1,-.25,0,Math.PI/2));
        assertEquals(15,remapping.get(0));
        Vec3d point = new Vec3d(1,0,0);
        assertTrue(point.add(space.carry(15,point)).distanceTo(new Vec3d(1,0,-1))<1e-5);
        var changed = new ColliderGeometry(16,8,6,3,2,.25,new float[0],"geometry_0");
        assertTrue(space.rebuild(List.of(changed),Vec3d.ZERO,pose(1,-.25,0,0)).isEmpty());
    }
    @Test void queriesKeepPrecisionEvenFarFromThePersistentNativeSceneAnchor() {
        CollisionSpace space = space(box(0,.025,2,2),pose(20_000_003,1,-20_000_000,0));
        var box = CHARACTER.offset(20_000_000,0,-20_000_000);
        assertEquals(2.676,space.move(box,new Vec3d(20,0,0),-1).movement().x,.01);
        space.poses(pose(20_000_004,1,-20_000_000,0),false);
        assertEquals(1,space.carry(0,new Vec3d(20_000_003,0,-20_000_000)).x,1e-6);
    }
}
