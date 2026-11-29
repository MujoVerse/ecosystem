package dev.minearena.testing;

import dev.minearena.MineArenaState;
import dev.minearena.football.FootballMatch;
import dev.mujobots.api.RobotCommandRules;
import dev.mujobots.entity.FootballBallEntity;
import dev.mujobots.entity.RobotEntity;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.test.TestContext;
import net.minecraft.util.math.BlockPos;

/** Actual server entities, native placement queues, source gates and official C ABI together. */
public final class MatchLifecycleGameTests implements FabricGameTest {
    @net.minecraft.test.CustomTestProvider
    public java.util.Collection<net.minecraft.test.TestFunction> installedRobotTests() { return dev.mujobots.testing.PackGameTests.installed(this); }

    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",tickLimit=100,batchId="minearena_match_ui",pack="t2")
    public void managementRequestsEnforcePermissionAndPublishActualRoster(TestContext context){
        var world=context.getWorld();var container=MineArenaState.get(world);
        var center=context.getAbsolutePos(BlockPos.ORIGIN).add(4096,0,512);
        var before=world.getBlockState(center);
        var create=new dev.minearena.MatchUiActionPayload(1,"create","t2",1,0,0);
        var denied=dev.minearena.MatchUiActions.execute(world,center,false,create);
        context.assertTrue(!denied.success()&&denied.code().equals("permission"),"Non-operator create is rejected on the server");
        context.assertTrue(container.match==null&&world.getBlockState(center).equals(before),"Denied create cannot edit terrain or create a match");
        var invalid=dev.minearena.MatchUiActions.execute(world,center,true,new dev.minearena.MatchUiActionPayload(2,"create","t2",6,0,0));
        context.assertTrue(!invalid.success()&&invalid.code().equals("invalid")&&container.match==null,"Invalid packet is rejected before mutation");
        context.assertTrue(dev.minearena.MatchUiActions.execute(world,center,true,create).success(),"Operator creates an admitted match");
        var match=container.match;
        var snapshot=dev.minearena.MatchUiActions.snapshot(world,false);
        context.assertTrue(snapshot.getBoolean("active")&&!snapshot.getBoolean("canManage"),"Read-only snapshot still shows the actual match");
        context.assertTrue(snapshot.getList("roster",10).size()==2,"Snapshot publishes both real players");
        context.assertTrue(snapshot.getList("roster",10).getCompound(0).getString("model").equals("t2"),"Roster names the real installed model");
        var slot=new dev.minearena.MatchUiActionPayload(3,"slot","",1,1,2);
        context.assertTrue(!dev.minearena.MatchUiActions.execute(world,center,false,slot).success(),"Non-operator cannot change a controller");
        context.assertTrue(dev.minearena.MatchUiActions.execute(world,center,true,slot).success(),"Operator can select the player slot");
        context.assertTrue(match.players().getFirst().slot==FootballMatch.Slot.PLAYER,"Controller selection reaches saved match state");
        var clear=new dev.minearena.MatchUiActionPayload(4,"clear","",0,0,0);
        context.assertTrue(!dev.minearena.MatchUiActions.execute(world,center,false,clear).success()&&container.match==match,"Non-operator cannot remove a match");
        context.assertTrue(dev.minearena.MatchUiActions.execute(world,center,true,clear).success()&&container.match==null,"Operator clear removes the active match");
        context.complete();
    }

    @net.minecraft.test.GameTest(templateName="mujocraft:test_room",tickLimit=40,batchId="minearena_match_admission")
    public void unsupportedControllersCannotStartOrOfferMatchCapsules(TestContext context) {
        var world=context.getWorld();
        BlockPos center=context.getAbsolutePos(BlockPos.ORIGIN).add(4096,0,0);
        var blockBefore=world.getBlockState(center);
        int entitiesBefore=world.getEntitiesByType(dev.mujobots.MujoBots.ROBOT,e->true).size();
        for(var definition:dev.mujobots.api.RobotRegistry.all()) {
            if(!definition.live())continue;
            var kind=dev.mujobots.api.RobotControllerKinds.get(definition.kind());
            boolean supported=definition.capabilities().walking();
            var failure=FootballMatch.admissionFailure(definition.id());
            context.assertTrue((failure==null)==supported,"Match admission follows the controller contracts");
            if(supported)continue;
            context.assertTrue(failure.getContent() instanceof net.minecraft.text.TranslatableTextContent text
                &&text.getKey().equals("message.minearena.match.unsupported_robot"),"Unsupported match admission is translated");
            boolean refused=false;
            try{FootballMatch.create(world,center,1,definition.id());}
            catch(FootballMatch.AdmissionException expected){refused=true;}
            context.assertTrue(refused,"Unsupported robot is refused before starting rules or editing terrain");
        }
        context.assertTrue(world.getBlockState(center).equals(blockBefore),"Refused match never edits the field");
        context.assertTrue(world.getEntitiesByType(dev.mujobots.MujoBots.ROBOT,e->true).size()==entitiesBefore,"Refused match never spawns robots");
        boolean expected=dev.mujobots.api.RobotRegistry.all().stream().anyMatch(r->r.live()&&FootballMatch.admissionFailure(r.id())==null);
        context.assertTrue(FootballMatch.available()==expected,"Match availability uses the same admission as default match start");
        if(expected)context.assertTrue(FootballMatch.admissionFailure(FootballMatch.defaultRobot())==null,"Default match skips unsupported walking robots");
        var taskCandidates=dev.mujobots.api.RobotRegistry.all().stream().filter(r->r.live()
            &&FootballMatch.admissionFailure(r.id())==null&&(r.capabilities().shooting()||r.dribble())).toList();
        context.assertTrue(dev.minearena.football.FootballTask.available()==!taskCandidates.isEmpty(),"Arena capsule offer uses the same skill admission as default demo");
        if(!taskCandidates.isEmpty()) {
            var chosen=dev.mujobots.api.RobotRegistry.get(dev.minearena.football.FootballTask.defaultRobot(false));
            context.assertTrue(chosen.capabilities().shooting()||chosen.dribble(),"Default demo admits a ball skill, not alphabetically first walking policy");
            if(taskCandidates.stream().anyMatch(r->r.capabilities().shooting()&&!r.dribble()))
                context.assertTrue(chosen.capabilities().shooting()&&!chosen.dribble(),"Corner demo prefers the admitted shooting robot");
        }
        if(dev.mujobots.api.RobotRegistry.all().stream().anyMatch(r->r.live()&&r.capabilities().walking()&&r.dribble()))
            context.assertTrue(dev.mujobots.api.RobotRegistry.get(dev.minearena.football.FootballTask.defaultRobot(true)).dribble(),
                "Standalone dribble admission does not require match appearance or referee reset");
        context.complete();
    }

    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",tickLimit=180)
    public void officialActionsMoveTheSavedPhysicalMatch(TestContext context){
        var world=context.getWorld();var container=MineArenaState.get(world);
        context.assertTrue(container.match==null,"Lifecycle test needs its own empty match container");
        var match=FootballMatch.create(world,context.getAbsolutePos(BlockPos.ORIGIN).add(4096,0,0),1);container.match=match;
        context.waitAndRun(10,()->{
            context.assertTrue(match.action("ready",0,0,0),"Official READY accepted");
            context.assertTrue(match.action("set",0,0,0),"Official SET accepted");
            context.assertTrue(match.action("play",0,0,0),"Official PLAY accepted");
            context.assertTrue(!RobotCommandRules.motionAllowed(match.players().getFirst().robot),"Robot observation still SET during official delay");
            context.waitAndRun(2,()->{
            var before=(FootballBallEntity)world.getEntity(match.ballId());
            before.refereePlace(match.field().ballCenter(FootballBallEntity.RADIUS).add(2,0,0));
            context.waitAndRun(4,()->{
                context.assertTrue(before.getPos().distanceTo(match.field().ballCenter(FootballBallEntity.RADIUS))>1,"Goal reset fixture starts away from center");
                context.assertTrue(match.action("goal",0,0,0),"Explicit referee goal accepted");
                context.waitAndRun(4,()->{
                var ball=(FootballBallEntity)world.getEntity(match.ballId());
                context.assertTrue(ball!=null&&ball.getPos().distanceTo(match.field().ballCenter(FootballBallEntity.RADIUS))<.05,"Manual goal must reach native ball center");
                context.assertTrue(match.action("finish",0,0,0)&&match.action("half",0,0,0),"Official halftime accepted");
                context.assertTrue(match.action("substitute",0,1,2),"Official substitution in INITIAL accepted");
                context.waitAndRun(4,()->{
                    var incoming=match.players().stream().filter(p->p.team==1&&p.number==2).findFirst().orElseThrow();
                    context.assertTrue(world.getEntity(incoming.robot) instanceof RobotEntity,"Selected substitute has a real robot entity");
                    context.assertTrue(match.state().teams().getFirst().number()==2,"Official teams exchanged defended goals");
                    try(var restored=FootballMatch.restore(match.save())){
                        context.assertTrue(restored.state().team(1).score()==1,"Score survives official action replay");
                        context.assertTrue(restored.players().stream().anyMatch(p->p.robot.equals(incoming.robot)),"Substitute identity persists");
                    }
                    match.removeOwnedEntities(world);container.match=null;container.markDirty();context.complete();
                });
                });
            });
            });
        });
    }
}
