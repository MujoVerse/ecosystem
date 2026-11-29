package dev.minearena.arena;

import dev.mujocraft.physics.CollisionBox;
import dev.mujocraft.physics.PhysicsBackends;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Blocks;
import net.minecraft.block.LightBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.test.GameTest;
import net.minecraft.test.TestContext;
import net.minecraft.util.math.BlockPos;

/** Ordinary saved-map blocks only; no imported stadium entity, mesh, or native field model. */
public final class ArenaMapGameTests implements FabricGameTest {
    @GameTest(templateName=FabricGameTest.EMPTY_STRUCTURE,tickLimit=40)
    public void missingPackAdmissionPrecedesMapEdits(TestContext test) {
        var world=test.getWorld();BlockPos center=test.getAbsolutePos(net.minecraft.util.math.BlockPos.ORIGIN).add(128,0,0);
        var before=world.getBlockState(center);
        var commands=world.getServer().getCommandManager().getDispatcher().getRoot().getChild("minearena");
        var source=world.getServer().getCommandSource().withLevel(2);
        test.assertTrue(commands.getChild("demo").canUse(source),"Generic demo accepts installed robot ids at execution");
        test.assertTrue(commands.getChild("g1")==null,"No per-model command branch");
        for(String id:java.util.List.of("t2","g1","not_installed_robot")) {
            if(dev.mujobots.api.RobotRegistry.get(id)!=null)continue;
            boolean refused=false;try{dev.minearena.football.FootballTask.start(world,center,id);}catch(IllegalArgumentException expected){refused=true;}
            test.assertTrue(refused&&world.getBlockState(center).equals(before),"Missing "+id+" must refuse before building a field");
        }
        if(dev.mujobots.api.RobotRegistry.all().stream().noneMatch(r->r.live()&&r.capabilities().walking())) {
            boolean refused=false;try{dev.minearena.football.FootballTask.start(world,center);}catch(IllegalArgumentException expected){refused=true;}
            test.assertTrue(refused&&world.getBlockState(center).equals(before),"No walking robot must refuse before building a field");
            refused=false;try{dev.minearena.football.FootballMatch.create(world,center,1);}catch(IllegalArgumentException expected){refused=true;}
            test.assertTrue(refused&&world.getBlockState(center).equals(before),"No walking robot must refuse before creating a match");
        }
        test.complete();
    }
    @GameTest(templateName = FabricGameTest.EMPTY_STRUCTURE, tickLimit = 120)
    public void vanillaGoalShapesHaveTheSpecifiedOpeningAndPhysicalBackNet(TestContext test) {
        var world = test.getWorld();
        BlockPos center = test.getAbsolutePos(BlockPos.ORIGIN).add(256,0,0);
        ArenaLayout layout = ArenaScene.build(world,center);
        test.assertTrue(layout.corner().x == layout.centerTop().x-11 && layout.corner().z == layout.centerTop().z-7,
            "Robot start must be the exact field corner");
        test.assertTrue(world.getBlockState(center.add(11,-1,0)).isOf(Blocks.WHITE_CONCRETE),
            "The actual goal line must be flush with the ordinary block floor");
        var crossbar = world.getBlockState(center.add(11,1,0)).getCollisionShape(world,center.add(11,1,0)).getBoundingBox();
        test.assertTrue(crossbar.minY == .5, "Top quartz slabs must leave an actual 1.5 m clear mouth");
        test.assertTrue(world.isAir(center.add(11,0,0)), "No block may close the front of the goal");
        for (int x=-10; x<=10; x+=5) for (int z=-5; z<=5; z+=5) {
            BlockPos lightPos=center.add(x,2,z);
            var light=world.getBlockState(lightPos);
            test.assertTrue(light.isOf(Blocks.LIGHT) && light.get(LightBlock.LEVEL_15)==15,
                "Indoor field fill lights must be ordinary level-15 Minecraft light blocks");
            test.assertTrue(light.getCollisionShape(world,lightPos).isEmpty(),
                "Indoor lighting must not add native terrain collision shapes");
        }
        StringBuilder xml = new StringBuilder("<mujoco><option timestep='.002' gravity='0 0 0'/><worldbody>");
        for (BlockPos pos : BlockPos.iterate(center.add(10,0,-3),center.add(13,2,3))) {
            for (var box : world.getBlockState(pos).getCollisionShape(world,pos).getBoundingBoxes()) {
                xml.append(new CollisionBox(box.minX+pos.getX()-layout.centerTop().x,
                    box.minY+pos.getY()-layout.centerTop().y,box.minZ+pos.getZ()-layout.centerTop().z,
                    box.maxX+pos.getX()-layout.centerTop().x,box.maxY+pos.getY()-layout.centerTop().y,
                    box.maxZ+pos.getZ()-layout.centerTop().z).geomXml(false));
            }
        }
        xml.append("<body name='ball' pos='10 0 .4'><freejoint name='ball_root'/><geom type='sphere' size='.1' mass='.43'/></body></worldbody></mujoco>");
        try (var physics = PhysicsBackends.create(PhysicsBackends.MUJOCO)) {
            physics.rebuild(xml.toString());
            double[] state = physics.state("ball"); state[7] = 2;
            physics.setState("ball",state);
            physics.step(300);
            test.assertTrue(physics.state("ball")[0] > 11.1,"The whole ball must pass the actual block goal mouth");
            physics.step(250);
            test.assertTrue(physics.state("ball")[0] < 11.95 && physics.state("ball")[7] < .1,
                "The actual iron-bar back net must exert a physical stopping reaction");
            state = new double[]{10,1.8,.4,1,0,0,0,2,0,0,0,0,0};
            physics.setState("ball",state);
            physics.step(300);
            test.assertTrue(physics.state("ball")[0] < 10.6 && physics.state("ball")[7] < .1,
                "A post-bound ball must hit the actual Minecraft post shapes before the line");
        }
        test.complete();
    }

    @GameTest(templateName = FabricGameTest.EMPTY_STRUCTURE, tickLimit = 120)
    public void occupiedInventoryRejectsTheEntireBuildBeforeAnyMapEdit(TestContext test) {
        var world = test.getWorld();
        BlockPos center = test.getAbsolutePos(BlockPos.ORIGIN).add(1024,0,0);
        BlockPos untouched = center.add(ArenaScene.MIN_X,-1,ArenaScene.MIN_Z);
        BlockPos chestPos = center.add(2,0,2);
        world.setBlockState(untouched,Blocks.GOLD_BLOCK.getDefaultState());
        world.setBlockState(chestPos,Blocks.CHEST.getDefaultState());
        var chest = (net.minecraft.block.entity.ChestBlockEntity)world.getBlockEntity(chestPos);
        chest.setStack(0,new ItemStack(Items.DIAMOND,3));
        boolean rejected = false;
        try { ArenaScene.build(world,center); }
        catch (IllegalArgumentException expected) { rejected = true; }
        test.assertTrue(rejected,"A map build covering a chest must be rejected");
        test.assertTrue(world.getBlockState(untouched).isOf(Blocks.GOLD_BLOCK),"No earlier floor cell may change before preflight completes");
        test.assertTrue(world.getBlockEntity(chestPos)==chest && chest.getStack(0).getCount()==3,"Existing inventory must remain intact");
        test.complete();
    }
}
