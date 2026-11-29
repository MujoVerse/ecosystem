package dev.minearena.testing;

import dev.minearena.football.FootballTask;
import dev.mujobots.MujoBots;
import dev.mujobots.entity.RobotEntity;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.test.CustomTestProvider;
import net.minecraft.test.TestFunction;
import net.minecraft.test.TestContext;
import net.minecraft.util.math.BlockPos;
import java.nio.file.Files;

/** Opt-in single-robot acceptance; standalone batch keeps every trajectory and native contact in one scene. */
public final class G1FootballGameTests implements FabricGameTest {
    @CustomTestProvider
    public java.util.Collection<TestFunction> optInTests() {
        return dev.mujobots.testing.PackGameTests.installed(this);
    }

    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",tickLimit=2100,
        batchId="minearena_g1",pack="g1",shooting=true,optIn="minearena.g1FootballGametest")
    public void oneG1DribblesThreeMetresThenScoresThroughPhysicalContacts(TestContext context) {
        var world=context.getWorld();
        BlockPos center=context.getAbsolutePos(BlockPos.ORIGIN).add(12288,0,0);
        RobotEntity robot=FootballTask.start(world,center,"g1");
        int[] ticks={0};String[] previous={""};
        context.runAtEveryTick(()->{
            FootballTask task=FootballTask.get(robot);ticks[0]++;
            if(!previous[0].equals(task.state().name())||ticks[0]%100==0) {
                MujoBots.LOGGER.info("G1 football {} at {}s: {}",task.state(),task.elapsed(),task.receipt());
                previous[0]=task.state().name();
            }
            if(task.state()==FootballTask.State.FAILED||task.state()==FootballTask.State.CANCELLED)
                context.throwGameTestException("G1 football "+task.receipt().get("failureReason").getAsString()+"; run="+task.receipt().get("runId").getAsString());
            if(!task.goal())return;
            var receipt=task.receipt();
            context.assertTrue(world.getEntitiesByType(MujoBots.ROBOT,e->e.robotId().equals("g1")&&e.getPos().squaredDistanceTo(robot.getPos())<40*40).size()==1,"The task field has one actual G1");
            context.assertTrue(world.getEntitiesByType(MujoBots.ROBOT,e->!e.robotId().equals("g1")&&e.getPos().squaredDistanceTo(robot.getPos())<40*40).isEmpty(),"The G1 task must not use a hidden T2 or opponent");
            context.assertTrue(receipt.get("dribbleQualified").getAsBoolean(),"Goal needs continuous nearby repeated-contact dribbling");
            context.assertTrue(receipt.get("controlledDribbleAdvanceMetres").getAsDouble()>=3,"The controlled dribble must advance at least three metres");
            context.assertTrue(receipt.get("bestSegmentContactEpisodes").getAsInt()>=3,"One shot followed by chasing is not a dribble");
            context.assertTrue(receipt.get("genuineFootContactAfterShoot").getAsBoolean(),"Separate SHOOT phase must have native foot-ball impulse");
            context.assertTrue(receipt.get("firstShotFootContactNativeTime").getAsDouble()>=receipt.get("shootStartedNativeTime").getAsDouble(),"The shot contact follows the actual SHOOT command");
            context.assertTrue(receipt.has("goalCrossing"),"The whole ball crosses the unchanged actual goal mouth");
            context.assertTrue(FootballTask.restore(task.save()).goal(),"Task and evidence survive serialization");
            context.assertTrue(robot.physicsSteps()>0&&robot.policySteps()>0,"Native G1 body and SONIC policy must both execute");
            try{Files.writeString(FabricLoader.getInstance().getGameDir().resolve("g1-football-gametest.json"),receipt.toString());}
            catch(Exception failure){throw new IllegalStateException("Cannot persist G1 acceptance receipt",failure);}
            if(world.getEntity(task.ballId())!=null)world.getEntity(task.ballId()).discard();robot.discard();context.complete();
        });
    }
}
