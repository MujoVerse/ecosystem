package dev.minearena.testing;

import dev.minearena.MineArenaState;
import dev.minearena.arena.ArenaLayout;
import dev.minearena.arena.ArenaScene;
import dev.minearena.football.BallBoundary;
import dev.minearena.football.ChampionMatchView;
import dev.minearena.football.FootballMatch;
import dev.minearena.football.GoalDetector;
import dev.mujobots.api.*;
import dev.mujobots.entity.FootballBallEntity;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Blocks;
import net.minecraft.test.GameTest;
import net.minecraft.test.TestContext;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

public final class ChampionShowcaseGameTests implements FabricGameTest {
    private static FootballMatch ownedShowcase;

    @net.minecraft.test.AfterBatch(batchId="minearena_champion_showcase")
    public static void clearOwnedShowcase(net.minecraft.server.world.ServerWorld world) {
        var owned=ownedShowcase;ownedShowcase=null;
        if(owned==null)return;
        var state=MineArenaState.get(world);
        if(state.match==owned){owned.removeOwnedEntities(world);state.match=null;state.markDirty();}
    }

    @net.minecraft.test.CustomTestProvider
    public java.util.Collection<net.minecraft.test.TestFunction> installedRobotTests(){return dev.mujobots.testing.PackGameTests.installed(this);}

    @GameTest(templateName=FabricGameTest.EMPTY_STRUCTURE,tickLimit=80,batchId="minearena_adult_field")
    public void adultDimensionsMarkingsGoalsAndWholeBallBoundaries(TestContext test) {
        var world=test.getWorld();BlockPos origin=test.getAbsolutePos(BlockPos.ORIGIN).add(8192,0,0);
        var f=ArenaScene.build(world,origin,ArenaLayout.ADULT);var c=f.centerTop();
        test.assertTrue(f.length()==14&&f.width()==9&&f.goalWidth()==2.6,"Pinned adult logical dimensions");
        for(int sign:new int[]{-1,1}) {
            for(double z:new double[]{-4.5,4.5})test.assertTrue(world.getBlockState(BlockPos.ofFloored(f.fieldPosition(sign*6,z).add(0,-1,0))).isOf(Blocks.WHITE_CONCRETE),"Touchline at exact 9m extent");
            for(double z:new double[]{-2.5,2.5})test.assertTrue(world.getBlockState(BlockPos.ofFloored(f.fieldPosition(sign*5,z).add(0,-1,0))).isOf(Blocks.WHITE_CONCRETE),"Both penalty side markings exist on the half-grid");
            for(double z:new double[]{-1.5,1.5})test.assertTrue(world.getBlockState(BlockPos.ofFloored(f.fieldPosition(sign*6,z).add(0,-1,0))).isOf(Blocks.WHITE_CONCRETE),"Both goal-area side markings exist");
            test.assertTrue(world.isAir(origin.add(sign*7,0,0)),"Goal mouth is open on the seven-metre line");
            test.assertTrue(world.getBlockState(origin.add(sign*7,0,-2)).isOf(Blocks.IRON_BARS),"Physical goal posts at both ends");
            test.assertTrue(world.getBlockState(origin.add(sign*8,0,0)).isOf(Blocks.IRON_BARS),"Vanilla back net at both ends");
        }
        test.assertTrue(world.getBlockState(BlockPos.ofFloored(f.fieldPosition(1,1.5).add(0,-1,0))).isOf(Blocks.WHITE_CONCRETE),"Rasterized 1.5m centre circle");
        double r=FootballBallEntity.RADIUS;
        test.assertTrue(GoalDetector.crossing(c.add(7.55,r,0),c.add(7.65,r,0),c.x+7,ArenaLayout.LINE_WIDTH,c.z,c.y,2.6,1.5,r)!=null,"Whole-ball crossing through nominal goal scores");
        test.assertTrue(GoalDetector.crossing(c.add(7.55,r,1.4),c.add(7.65,r,1.4),c.x+7,ArenaLayout.LINE_WIDTH,c.z,c.y,2.6,1.5,r)==null,"Wider vanilla opening does not widen nominal scoring bounds");
        test.assertTrue(BallBoundary.first(c.add(0,r,4.9),c.add(0,r,5.2),c,14,9,1,r).touchLine(),"Whole ball outside nine-metre sideline");
        test.assertTrue(BallBoundary.first(c.add(0,r,4.9),c.add(0,r,5.05),c,14,9,1,r)==null,"Ball remains inside until its full radius crosses the painted edge");
        test.assertTrue(FootballMatch.showcaseRobot("t2",id->false).equals("booster_k1")&&FootballMatch.showcaseRobot("g1",id->false).equals("booster_k1"),"Absent preferred packs fall back to K1");
        test.assertTrue(FootballMatch.showcaseRobot("g1",id->true).equals("g1"),"Installed walking packs retain their seat");
        // Test the generated block collision shapes through the selected real physics backend.
        StringBuilder xml=new StringBuilder("<mujoco><option timestep='.002' gravity='0 0 0'/><worldbody>");
        for(BlockPos pos:BlockPos.iterate(origin.add(6,0,-3),origin.add(9,2,3)))for(var box:world.getBlockState(pos).getCollisionShape(world,pos).getBoundingBoxes())
            xml.append(new dev.mujocraft.physics.CollisionBox(box.minX+pos.getX()-c.x,box.minY+pos.getY()-c.y,box.minZ+pos.getZ()-c.z,box.maxX+pos.getX()-c.x,box.maxY+pos.getY()-c.y,box.maxZ+pos.getZ()-c.z).geomXml(false));
        xml.append("<body name='ball' pos='6 0 .4'><freejoint/><geom type='sphere' size='.1' mass='.43'/></body></worldbody></mujoco>");
        try(var physics=dev.mujocraft.physics.PhysicsBackends.create(dev.mujocraft.physics.PhysicsBackends.MUJOCO)) {
            physics.rebuild(xml.toString());double[] motion=physics.state("ball");motion[7]=2;physics.setState("ball",motion);physics.step(300);
            test.assertTrue(physics.state("ball")[0]>7.1,"Ball physically traverses the adult goal mouth");physics.step(350);
            test.assertTrue(physics.state("ball")[0]<7.95&&physics.state("ball")[7]<.1,"Connected vanilla back net exerts a stopping reaction");
            physics.setState("ball",new double[]{6,1.5,.4,1,0,0,0,2,0,0,0,0,0});physics.step(300);
            test.assertTrue(physics.state("ball")[0]<6.95,"Actual adult iron-bar post blocks an off-mouth ball");
        }
        test.complete();
    }

    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",pack="booster_k1",tickLimit=200,batchId="minearena_champion_showcase")
    public void commandStagesMixedSlotsAndWaitsForControllers(TestContext test) throws Exception {
        var world=test.getWorld();var state=MineArenaState.get(world);
        test.assertTrue(state.match==null,"Showcase owns a fresh match container");
        BlockPos origin=test.getAbsolutePos(BlockPos.ORIGIN).add(10240,0,0);
        var source=world.getServer().getCommandSource().withWorld(world).withPosition(Vec3d.of(origin)).withLevel(2);
        int result=world.getServer().getCommandManager().getDispatcher().execute("minearena showcase champion",source);
        var match=state.match;ownedShowcase=match;
        test.assertTrue(result==1&&match!=null&&match.waiting(),"One command stages the adult showcase and waits");
        test.assertTrue(match.players().size()==6&&match.field().length()==14,"Six physical robots and an adult field");
        boolean[] inspected={false};
        // Far chunks become entity-ticking asynchronously. Inspect only real, initialized bodies.
        test.runAtEveryTick(()->{
            if(inspected[0]||match.players().stream().anyMatch(p->!(world.getEntity(p.robot) instanceof PhysicalRobot robot)||robot.physicsSteps()==0))return;
            inspected[0]=true;
            for(var p:match.players()) {
                var entity=world.getEntity(p.robot);String type=RobotRegistry.id(entity);
                String preferred=p.team==1||p.number==3?"booster_k1":p.number==1?"t2":"g1";
                test.assertTrue(type.equals(FootballMatch.showcaseRobot(preferred,id->FootballMatch.admissionFailure(id)==null)),"Mixed roster reflects installed packs");
                test.assertTrue(entity.hasCustomName()&&entity.isCustomNameVisible(),"Every seat has a visible team/number fallback");
                test.assertTrue(p.slot==(p.team==1?FootballMatch.Slot.CHAMPION:p.number==3?FootballMatch.Slot.PLAYER:FootballMatch.Slot.BUILTIN),"Controller intent is explicit per seat");
            }
            test.assertTrue(match.waiting()&&match.state().state()==0,"No kickoff before agents and player connect");
            for(var p:match.players())if(p.slot==FootballMatch.Slot.CHAMPION)
                test.assertTrue(((ControllableRobot)world.getEntity(p.robot)).controlSource()==null,"Champion seats never silently become builtin AI");
            var snapshot=ChampionMatchView.snapshot(match,world);
            test.assertTrue(snapshot.getAsJsonObject("game").get("version").getAsInt()==19,"Bridge receives protocol v19 JSON");
            try(var restored=FootballMatch.restore(match.save())) {
                test.assertTrue(restored.waiting()&&restored.field().width()==9&&restored.players().getFirst().slot==FootballMatch.Slot.CHAMPION,"Layout and mixed slot intent persist");
            }
            var mock=test.createMockCreativeServerPlayerInWorld();
            for(var p:match.players())if(p.slot==FootballMatch.Slot.CHAMPION) {
                var robot=(ControllableRobot)world.getEntity(p.robot);
                test.assertTrue(robot.claimControl(new InterruptibleRobotControlSource(){public void beforeStep(RobotControlContext c){c.walk(0,0,0);}}),"Agent source can claim its reserved seat");
            }
            var reserved=match.players().stream().filter(p->p.slot==FootballMatch.Slot.PLAYER).findFirst().orElseThrow();
            var body=world.getEntity(reserved.robot);var robot=(ControllableRobot)body;
            test.assertTrue(robot.claimControl(new RobotControlSource(){public void beforeStep(RobotControlContext c){c.walk(0,0,0);}public boolean permitsPassenger(net.minecraft.entity.Entity e){return e==mock;}}),"Player seat admits the normal passenger contract");
            test.assertTrue(mock.startRiding(body,false),"Real mock player occupies B3");
            test.waitAndRun(100,()->{
                test.assertTrue(!match.waiting()&&match.state().state()==3,"Connected agents and player automatically reach official PLAYING");
                test.assertTrue(world.getScoreboard().getObjectiveForSlot(net.minecraft.scoreboard.ScoreboardDisplaySlot.SIDEBAR)!=null,"Showcase owns a sidebar score");
                mock.stopRiding();match.removeOwnedEntities(world);state.match=null;state.markDirty();test.complete();
            });
        });
    }
}
