package dev.minearena.testing;

import com.google.gson.JsonObject;
import dev.minearena.football.FootballMatch;
import dev.mujobots.entity.RobotEntity;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.test.TestContext;
import net.minecraft.util.math.BlockPos;

import java.nio.file.Files;

/** Dedicated 5v5 stress fixture; run it in its own process because the upstream native GC is single-instance. */
public final class FiveVsFiveGameTests implements FabricGameTest {
    @net.minecraft.test.CustomTestProvider
    public java.util.Collection<net.minecraft.test.TestFunction> installedRobotTests() { return dev.mujobots.testing.PackGameTests.installed(this); }

    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",tickLimit=360,batchId="minearena_5v5",manualOnly=true)
    public void rosterRunsWithNativeBodiesAndOfficialGates(TestContext context){
        var world=context.getWorld();
        var match=FootballMatch.create(world,context.getAbsolutePos(BlockPos.ORIGIN).add(8192,0,0),5);
        boolean[] finished={false};
        context.runAtEveryTick(()->{if(!finished[0])match.tick(world);});
        context.waitAndRun(12,()->{
            context.assertTrue(match.players().size()==10,"5v5 must materialize ten initial players");
            context.assertTrue(match.action("ready",0,0,0),"5v5 READY accepted");
            context.assertTrue(match.action("set",0,0,0),"5v5 SET accepted");
            context.assertTrue(match.action("play",0,0,0),"5v5 PLAY accepted");
            long before=match.players().stream().map(p->world.getEntity(p.robot)).filter(e->e instanceof RobotEntity)
                .mapToLong(e->((RobotEntity)e).physicsSteps()).min().orElse(0);
            context.waitAndRun(90,()->{
                context.assertTrue(match.players().stream().allMatch(p->world.getEntity(p.robot) instanceof RobotEntity),"Every 5v5 roster slot must have a real T2 entity");
                context.assertTrue(match.players().stream().allMatch(p->{var robot=(RobotEntity)world.getEntity(p.robot);return robot.bodyColor()!=0&&robot.playerNumber()==p.number&&robot.controlSource()!=null;}),"Every 5v5 player must keep appearance and a scenario source");
                long after=match.players().stream().map(p->world.getEntity(p.robot)).filter(e->e instanceof RobotEntity).mapToLong(e->((RobotEntity)e).physicsSteps()).min().orElse(0);
                context.assertTrue(after>before,"All 5v5 bodies must advance through native physics");
                context.assertTrue(match.action("penalty",0,5,4),"Official penalty action for player 5 accepted");
                context.waitAndRun(12,()->{
                    context.assertTrue(!match.motionAllowed(match.players().stream().filter(p->p.team==FootballMatch.HOME&&p.number==5).findFirst().orElseThrow().robot),"Penalized player must be blocked by official state");
                    context.assertTrue(match.action("stop",0,0,0)&&match.action("resume",0,0,0),"5v5 stop/resume accepted");
                    try{JsonObject receipt=new JsonObject();receipt.addProperty("status","passed");receipt.addProperty("scenario","5v5");receipt.addProperty("players",match.players().size());receipt.addProperty("nativeStepsBefore",before);receipt.addProperty("nativeStepsAfter",after);receipt.addProperty("penalizedPlayer",5);receipt.addProperty("batchId","minearena_5v5");Files.writeString(FabricLoader.getInstance().getGameDir().resolve("minearena-5v5-gametest.json"),receipt.toString());}catch(Exception failure){throw new IllegalStateException("Cannot write 5v5 receipt",failure);}
                    // A scheduled every-tick callback can still run in this completion tick.
                    finished[0]=true;match.removeOwnedEntities(world);context.complete();
                });
            });
        });
    }
}
