package dev.mujocraft.testing;

import dev.mujocraft.collision.EntityCollisions;
import dev.mujocraft.collision.CollisionIntentPayload;
import dev.mujocraft.entity.StructureEntity;
import dev.mujocraft.physics.Frames;
import dev.mujocraft.world.AssemblyService;
import dev.mujocraft.world.PhysicsWorld;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Blocks;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.MovementType;
import net.minecraft.entity.passive.PigEntity;
import net.minecraft.test.GameTest;
import net.minecraft.test.TestContext;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.GameMode;

public final class EntityCollisionGameTests implements FabricGameTest {
    private static StructureEntity cube(TestContext context, BlockPos relative) {
        BlockPos pos = context.getAbsolutePos(relative);
        context.getWorld().setBlockState(pos, Blocks.OAK_PLANKS.getDefaultState());
        return AssemblyService.assemble(context.getWorld(), pos, pos);
    }
    private static PigEntity pig(TestContext context, Vec3d feet) {
        PigEntity pig = EntityType.PIG.create(context.getWorld());
        if (pig == null) throw new IllegalStateException("Cannot create test pig");
        pig.setAiDisabled(true); pig.setNoGravity(true); pig.setPosition(feet);
        context.getWorld().spawnEntity(pig);
        return pig;
    }
    @GameTest(templateName = "mujocraft:test_room", tickLimit = 30)
    public void playerMovementBlocksAndPushesARealNativeBody(TestContext context) {
        StructureEntity body = cube(context, new BlockPos(4, 4, 4));
        PhysicsWorld physics = PhysicsWorld.get(context.getWorld()); physics.prepareScene();
        var player = context.createMockPlayer(GameMode.SURVIVAL);
        player.setNoGravity(true);
        player.setPosition(body.getPos().add(-3, -.5, 0));
        double start = player.getX();
        player.setVelocity(1, 0, 0);
        player.move(MovementType.SELF, new Vec3d(20, 0, 0));
        context.assertTrue(player.getX()-start < 2.22 && player.getX()-start > 2.19,
            "Player swept volume must stop at the cube, not tunnel: x="+(player.getX()-start));
        physics.impulse(body, Vec3d.ZERO);
        context.assertTrue(body.physicalVelocity().x > 0, "Blocked player motion must impart native linear momentum");
        player.noClip = true; player.move(MovementType.SELF, new Vec3d(3,0,0));
        context.assertTrue(player.getX()-start > 5, "No-clip entities must not be blocked");
        body.discard(); context.complete();
    }
    @GameTest(templateName = "mujocraft:test_room", tickLimit = 60)
    public void movingBodyPushesAMobAndLosesMomentum(TestContext context) {
        BlockPos origin = context.getAbsolutePos(BlockPos.ORIGIN);
        for (int x = 0; x < 12; x++) for (int z = 0; z < 9; z++)
            context.getWorld().setBlockState(origin.add(x, 3, z), Blocks.STONE.getDefaultState());
        StructureEntity body = cube(context, new BlockPos(2, 4, 4));
        PigEntity pig = pig(context, body.getPos().add(2.5, -.5, 0));
        double start = pig.getX();
        PhysicsWorld physics = PhysicsWorld.get(context.getWorld());
        physics.impulse(body, new Vec3d(5600,0,0));
        context.waitAndRun(15, () -> {
            context.assertTrue(pig.getX() > start+.2, "A native moving cube must push the vanilla mob; x="+pig.getX()+" start="+start);
            context.assertTrue(body.physicalVelocity().x < 7.9, "The native body must receive the reaction impulse");
            pig.discard(); body.discard(); context.complete();
        });
    }
    @GameTest(templateName = "mujocraft:test_room", tickLimit = 100)
    public void standingMobFollowsTranslationRotationAndElevationThenJumpsOff(TestContext context) {
        BlockPos first = context.getAbsolutePos(new BlockPos(2, 5, 2));
        for (int x=0;x<3;x++) for (int z=0;z<3;z++)
            context.getWorld().setBlockState(first.add(x,0,z), Blocks.OAK_PLANKS.getDefaultState());
        StructureEntity platform = AssemblyService.assemble(context.getWorld(), first, first.add(2,0,2));
        Vec3d initial = platform.getPos();
        PigEntity pig = pig(context, initial.add(.7,.5,0));
        PhysicsWorld physics = PhysicsWorld.get(context.getWorld()); physics.prepareScene();
        double[] startTime = {Double.NaN};
        AutoCloseable drive = PhysicsWorld.addStepListener((world, backend, substep, time) -> {
            if (world != context.getWorld() || platform.isRemoved()) return;
            if (Double.isNaN(startTime[0])) startTime[0] = time;
            double elapsed = time-startTime[0], angle = .4*elapsed;
            Vec3d target = initial.add(elapsed, .3*elapsed, 0);
            double[] p = Frames.toMujoco(target.x-physics.anchor().x, target.y-physics.anchor().y, target.z-physics.anchor().z);
            double[] q = Frames.quaternionToMujoco(Math.cos(angle/2),0,Math.sin(angle/2),0);
            backend.setState(platform.bodyName(), new double[]{p[0],p[1],p[2],q[0],q[1],q[2],q[3],1,0,.3,0,0,.4});
        });
        context.waitAndRun(30, () -> {
            context.assertTrue(EntityCollisions.supported(pig), "Mob must keep a physical support contact");
            Vec3d local = pig.getPos().subtract(platform.getPos());
            var q = platform.rotation().conjugate();
            var point = new org.joml.Vector3f((float) local.x, (float) local.y, (float) local.z);
            q.transform(point);
            context.assertTrue(Math.abs(point.x-.7)<.08 && Math.abs(point.y-.5)<.08 && Math.abs(point.z)<.08,
                "Off-center standing point must follow the platform transform, not only its translation: "+point);
            pig.setVelocity(0,.42,0);
            pig.move(MovementType.SELF, pig.getVelocity());
            context.assertTrue(!EntityCollisions.supported(pig), "Upward self movement must detach support immediately");
            context.assertTrue(pig.getVelocity().x > .01, "Jump must inherit platform contact-point velocity");
            context.waitAndRun(5, () -> {
                context.assertTrue(pig.getY() > platform.getY()+.7, "Jumping mob must not be glued to the platform");
                try { drive.close(); } catch (Exception error) { throw new IllegalStateException(error); }
                pig.discard(); platform.discard(); context.complete();
            });
        });
    }
    @GameTest(templateName = "mujocraft:test_room", tickLimit = 30)
    public void crouchingPlayerBacksOffFromThePlatformEdge(TestContext context) {
        StructureEntity platform = cube(context, new BlockPos(4,4,4));
        PhysicsWorld.get(context.getWorld()).prepareScene();
        var player = context.createMockPlayer(GameMode.SURVIVAL);
        player.setNoGravity(true); player.setPosition(platform.getPos().add(0,.5,0));
        player.move(MovementType.SELF, new Vec3d(0,-.01,0));
        context.assertTrue(EntityCollisions.supported(player), "Player must stand on the cube");
        player.setSneaking(true);
        player.move(MovementType.SELF, new Vec3d(2,-.08,0));
        context.assertTrue(player.getBoundingBox().minX < platform.getBoundingBox().maxX-.001,
            "Crouch walking must retain support at the edge");
        context.assertTrue(EntityCollisions.supported(player), "Crouching must not lose support");
        platform.discard(); context.complete();
    }
    @SuppressWarnings("removal")
    @GameTest(templateName = "mujocraft:test_room", tickLimit = 30)
    public void playerContactIntentIsGenerationCheckedAndRateLimited(TestContext context) {
        StructureEntity body = cube(context,new BlockPos(4,4,4));
        PhysicsWorld physics = PhysicsWorld.get(context.getWorld()); physics.prepareScene();
        var player = context.createMockCreativeServerPlayerInWorld();
        player.changeGameMode(GameMode.SURVIVAL); player.getAbilities().flying = false;
        player.setNoGravity(true); player.setPosition(body.getPos().add(-.8,-.5,0));
        var collisions = EntityCollisions.get(context.getWorld());
        collisions.playerIntent(player,new CollisionIntentPayload(collisions.generation()+1,new Vec3d(.2,0,0)));
        physics.impulse(body,Vec3d.ZERO);
        context.assertTrue(Math.abs(body.physicalVelocity().x)<1e-9,"Stale scene intent must not apply force");
        collisions.playerIntent(player,new CollisionIntentPayload(collisions.generation(),new Vec3d(.2,0,0)));
        physics.impulse(body,Vec3d.ZERO);
        double velocity = body.physicalVelocity().x;
        context.assertTrue(velocity>0,"A valid clipped client movement intent must push the actual server-selected contact");
        collisions.playerIntent(player,new CollisionIntentPayload(collisions.generation(),new Vec3d(.2,0,0)));
        physics.impulse(body,Vec3d.ZERO);
        context.assertTrue(Math.abs(body.physicalVelocity().x-velocity)<1e-9,"Repeated same-tick intents must not multiply force");
        player.discard(); body.discard(); context.complete();
    }
    @GameTest(templateName = "mujocraft:test_room", tickLimit = 30)
    public void removingAPhysicalBodyRemovesItsVanillaCollision(TestContext context) {
        StructureEntity body = cube(context,new BlockPos(4,4,4));
        PhysicsWorld.get(context.getWorld()).prepareScene();
        var player = context.createMockPlayer(GameMode.SURVIVAL);
        player.setNoGravity(true); player.setPosition(body.getPos().add(-2,-.5,0));
        double start = player.getX();
        body.discard();
        context.waitAndRun(2,() -> {
            player.move(MovementType.SELF,new Vec3d(4,0,0));
            context.assertTrue(Math.abs(player.getX()-start-4)<1e-6,"Removed structures must not leave an invisible collider");
            context.complete();
        });
    }
    @SuppressWarnings("removal")
    @GameTest(templateName = "mujocraft:test_room", tickLimit = 30)
    public void networkPositionCorrectionDoesNotBecomePlayerMomentum(TestContext context) {
        StructureEntity platform = cube(context,new BlockPos(4,4,4));
        PhysicsWorld.get(context.getWorld()).prepareScene();
        var player = context.createMockCreativeServerPlayerInWorld();
        player.changeGameMode(GameMode.SURVIVAL); player.getAbilities().flying = false;
        player.setNoGravity(true); player.setPosition(platform.getPos().add(0,.5,0));
        player.move(MovementType.SELF,new Vec3d(0,-.01,0));
        player.setVelocity(Vec3d.ZERO);
        player.move(MovementType.SELF,new Vec3d(-.04,-.01,0));
        context.assertTrue(Math.abs(player.getVelocity().x)<1e-9,
            "A client packet catching up with platform transport must not inject backward velocity");
        player.discard(); platform.discard(); context.complete();
    }
}
