package dev.mujobots.testing;

import dev.mujobots.MujoBots;
import dev.mujobots.api.*;
import dev.mujobots.entity.RobotEntity;
import dev.mujobots.exhibit.*;
import dev.mujobots.item.RobotItems;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Blocks;
import net.minecraft.entity.Entity;
import net.minecraft.item.ItemUsageContext;
import net.minecraft.server.command.*;
import net.minecraft.test.*;
import net.minecraft.text.*;
import net.minecraft.util.*;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.*;
import net.minecraft.world.GameMode;
import java.util.*;

/** Real dispatcher, item/component and native motion acceptance for the shared catalogue. */
public final class GenericRobotGameTests implements FabricGameTest {
    @CustomTestProvider public Collection<TestFunction> installedTests() {return PackGameTests.installed(this);}
    private static final class Output implements CommandOutput {
        final List<Text> messages=new ArrayList<>();
        @Override public void sendMessage(Text message){messages.add(message);}
        @Override public boolean shouldReceiveFeedback(){return true;}
        @Override public boolean shouldTrackOutput(){return true;}
        @Override public boolean shouldBroadcastConsoleToOps(){return false;}
        boolean has(String key) {return messages.stream().anyMatch(t->has(t,key));}
        private boolean has(Text text,String key) {
            return text.getContent() instanceof TranslatableTextContent c&&c.getKey().equals(key)
                ||text.getSiblings().stream().anyMatch(t->has(t,key));
        }
    }
    private static int command(ServerCommandSource source,String text) {
        try{return source.getServer().getCommandManager().getDispatcher().execute(text,source);}
        catch(com.mojang.brigadier.exceptions.CommandSyntaxException error){throw new IllegalStateException(text,error);}
    }
    @GameTest(templateName="mujocraft:test_room",tickLimit=40,batchId="mujobots_generic_catalogue")
    public void spawnEveryInstalledIdAndListThroughCommands(TestContext context) {
        var world=context.getWorld();var output=new Output();
        var feet=context.getAbsolute(new Vec3d(4.5,4,5.5));
        var source=world.getServer().getCommandSource().withWorld(world).withPosition(feet).withRotation(new Vec2f(0,35)).withOutput(output).withLevel(2);
        var spawned=new ArrayList<Entity>();
        try {
            for(var entry:RobotRegistry.all()) {
                Set<UUID> previous=new HashSet<>();world.iterateEntities().forEach(e->previous.add(e.getUuid()));
                context.assertTrue(command(source,"mujobots spawn "+entry.id())==1,"Spawn installed "+entry.id());
                var fresh=new ArrayList<Entity>();world.iterateEntities().forEach(e->{if(!previous.contains(e.getUuid()))fresh.add(e);});
                context.assertTrue(fresh.size()==1&&RobotRegistry.id(fresh.getFirst()).equals(entry.id()),"Exactly the requested registry entry");
                spawned.add(fresh.getFirst());
                var actual=fresh.getFirst();
                float spawnYaw=actual instanceof RobotEntity live?live.writeNbt(new net.minecraft.nbt.NbtCompound()).getFloat("spawnYaw"):actual.getYaw();
                context.assertTrue(spawnYaw==-145,"Default spawn faces the command source");
                context.assertTrue(command(source,"mujobots list "+fresh.getFirst().getUuidAsString())==1,"List with selector");
                var stack=RobotItems.capsule(entry.id());
                context.assertTrue(stack.isOf(RobotItems.CAPSULE)&&stack.get(RobotItems.ROBOT_ID).equals(entry.id()),"One item, identity component");
            }
            context.assertTrue(command(source,"mujobots robots")==RobotRegistry.all().size(),"List installed catalogue");
            context.assertTrue(command(source,"mujobots list")>=spawned.size(),"List both live and exhibit instances");
            var dispatcher=source.getServer().getCommandManager().getDispatcher();
            var suggestions=dispatcher.getCompletionSuggestions(dispatcher.parse("mujobots spawn ",source)).join().getList();
            context.assertTrue(suggestions.stream().map(s->s.getText()).collect(java.util.stream.Collectors.toSet())
                .equals(RobotRegistry.all().stream().map(RobotDefinition::id).collect(java.util.stream.Collectors.toSet())),"Completion is exactly installed ids");
            context.assertTrue(RobotRegistry.creativeOrder().stream().takeWhile(RobotDefinition::live).count()
                ==RobotRegistry.all().stream().filter(RobotDefinition::live).count(),"Creative capsules put live robots first");
            if(!RobotRegistry.all().isEmpty()) {
                String id=RobotRegistry.all().iterator().next().id();
                context.assertTrue(command(source,"mujobots spawn "+id+" ~ ~ ~ 37.5")==1,"Position and explicit yaw");
                world.iterateEntities().forEach(e->{if(!spawned.contains(e)&&RobotRegistry.id(e).equals(id)&&e.squaredDistanceTo(feet)<9)spawned.add(e);});
                var explicit=spawned.getLast();
                float explicitYaw=explicit instanceof RobotEntity live?live.writeNbt(new net.minecraft.nbt.NbtCompound()).getFloat("spawnYaw"):explicit.getYaw();
                context.assertTrue(explicitYaw==37.5,"Explicit yaw overrides source-facing default");
            }
            context.assertTrue(output.has("message.mujobots.robots.count"),"Catalogue uses language keys");
            MujoBots.LOGGER.info("Generic catalogue acceptance: installed={}, spawned={}, completions={}",RobotRegistry.all().size(),spawned.size(),suggestions.size());
        } finally {spawned.forEach(Entity::discard);}
        context.complete();
    }
    @GameTest(templateName="mujocraft:test_room",tickLimit=40,batchId="mujobots_generic_missing")
    public void missingPackFeedbackAndCapsuleNeverSpawn(TestContext context) {
        var world=context.getWorld();var output=new Output();
        var source=world.getServer().getCommandSource().withWorld(world).withPosition(context.getAbsolute(new Vec3d(4,4,4))).withOutput(output);
        String id=List.of("t2","g1").stream().filter(name->RobotRegistry.get(name)==null).findFirst().orElse("not_installed_robot");
        long before=world.getEntitiesByType(MujoBots.ROBOT,e->true).size();
        context.assertTrue(command(source,"mujobots spawn "+id)==0,"Missing id must fail admission");
        context.assertTrue(output.has(id.equals("not_installed_robot")?"message.mujobots.robot.unknown":"message.mujobots.pack.required"),"Missing pack feedback is translated");
        var player=context.createMockPlayer(GameMode.CREATIVE);
        var stack=RobotItems.capsule(id);stack.set(RobotItems.PACK_ID,"fixture_absent_pack");
        player.setStackInHand(Hand.MAIN_HAND,stack);
        var hit=new BlockHitResult(source.getPosition(),Direction.UP,BlockPos.ofFloored(source.getPosition()).down(),false);
        context.assertTrue(RobotItems.CAPSULE.useOnBlock(new ItemUsageContext(player,Hand.MAIN_HAND,hit))==ActionResult.FAIL,"Missing capsule does nothing");
        var tooltip=new ArrayList<Text>();
        stack.getItem().appendTooltip(stack,net.minecraft.item.Item.TooltipContext.DEFAULT,tooltip,net.minecraft.item.tooltip.TooltipType.BASIC);
        context.assertTrue(tooltip.stream().anyMatch(t->t.getString().contains("fixture_absent_pack")),"Capsule retains the owning pack hint");
        context.assertTrue(world.getEntitiesByType(MujoBots.ROBOT,e->true).size()==before,"No placeholder spawned by a missing capsule");
        context.complete();
    }
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=180,batchId="mujobots_generic_t2",pack="t2")
    public void capsuleRemoteAndSelectorWalkForT2(TestContext context) {drive(context,"t2");}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=180,batchId="mujobots_generic_g1",pack="g1")
    public void capsuleRemoteAndSelectorWalkForG1(TestContext context) {drive(context,"g1");}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=180,batchId="mujobots_generic_k1",pack="booster_k1")
    public void capsuleRemoteAndSelectorWalkForK1(TestContext context) {drive(context,"booster_k1");}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=180,batchId="mujobots_generic_go1",pack="unitree_go1")
    public void capsuleRemoteAndSelectorWalkForGo1(TestContext context) {drive(context,"unitree_go1");}
    private void drive(TestContext context,String id) {
        var world=context.getWorld();BlockPos origin=context.getAbsolutePos(BlockPos.ORIGIN);
        for(int x=0;x<32;x++)for(int z=0;z<14;z++)world.setBlockState(origin.add(x,3,z),Blocks.STONE.getDefaultState());
        var player=context.createMockPlayer(GameMode.CREATIVE);player.setYaw(90);
        var stack=RobotItems.capsule(id);player.setStackInHand(Hand.MAIN_HAND,stack);
        var block=origin.add(4,3,6);var feet=Vec3d.ofBottomCenter(block.up());
        context.assertTrue(RobotItems.CAPSULE.useOnBlock(new ItemUsageContext(player,Hand.MAIN_HAND,
            new BlockHitResult(Vec3d.ofCenter(block),Direction.UP,block,false))).isAccepted(),"Capsule use on block");
        RobotEntity robot=world.getEntitiesByType(MujoBots.ROBOT,e->e.robotId().equals(id)&&e.squaredDistanceTo(feet)<4).getFirst();
        var saved=robot.writeNbt(new net.minecraft.nbt.NbtCompound());
        context.assertTrue(saved.getString("robot").equals(id)&&saved.getFloat("spawnYaw")==-90,"Capsule identity and facing persist");
        var output=new Output();var source=world.getServer().getCommandSource().withWorld(world).withPosition(feet).withOutput(output);
        String selector="@e[type=mujobots:robot,nbt={robot:\""+id+"\"},sort=nearest,limit=1]";
        context.assertTrue(command(source,"mujobots walk "+selector+" 0.2 0 0")==1,"Explicit selector WALK");
        context.assertTrue(robot.walkCommand()[0]==.2,"Selector command reached controller");
        context.assertTrue(command(source,"mujobots stop "+selector)==1&&robot.walkCommand()[0]==0,"Explicit selector STOP");
        context.assertTrue(command(source,"mujobots walk 0.35 0 0")==1,"Nearest live robot WALK");
        double[] start={0};long[] steps={0};
        context.waitAndRun(35,()->{start[0]=robot.getX();steps[0]=robot.physicsSteps();});
        context.waitAndRun(105,()->{
            try {
                context.assertTrue(robot.physicsSteps()>steps[0],"Native stepping advanced");
                context.assertTrue(robot.getX()-start[0]>.2,"Command WALK physically moves the "+id);
                context.assertTrue(robot.uprightCosine()>.65,"Walking robot stays upright");
                context.assertTrue(command(source,"mujobots stop")==1&&robot.walkCommand()[0]==0,"Nearest STOP");
                player.setStackInHand(Hand.MAIN_HAND,new net.minecraft.item.ItemStack(RobotItems.REMOTE));
                var event=UseEntityCallback.EVENT.invoker();
                context.assertTrue(event.interact(player,world,Hand.MAIN_HAND,robot,null)==ActionResult.PASS&&robot.walkCommand()[0]==0,
                    "A remote without a real server player cannot create an invisible control lease");
                player.setSneaking(true);
                context.assertTrue(event.interact(player,world,Hand.MAIN_HAND,robot,null)==ActionResult.PASS&&robot.walkCommand()[0]==0,
                    "Sneaking does not bypass explicit remote connection");
                player.setSneaking(false);
                String recoveryMessage=robot.capabilities().recovery()?"message.mujobots.getup.not_fallen":"message.mujobots.getup.unsupported";
                var recoveryCapabilities=robot.capabilities();
                context.assertTrue(command(source,"mujobots getup "+selector)==0&&output.has(recoveryMessage),"Selector recovery admission message");
                output.messages.clear();
                context.assertTrue(command(source,"mujobots getup")==0&&output.has(recoveryMessage),"Nearest recovery admission message");
                context.assertTrue(robot.claimControl(c->{}),"Claim for admission check");
                context.assertTrue(command(source,"mujobots walk "+selector+" 1 0 0")==0,"Commands cannot steal an external claim");
                context.assertTrue(event.interact(player,world,Hand.MAIN_HAND,robot,null)==ActionResult.PASS&&robot.controlSource()!=null,"Remote cannot steal an external claim");
                output.messages.clear();
                var owner=robot.controlSource();
                context.assertTrue(command(source,"mujobots getup "+selector)==0&&output.has(recoveryMessage)
                    &&!output.has("message.mujobots.controlled")&&robot.controlSource()==owner,
                    "Get-up checks recovery under an external claim without stealing it");
                context.assertTrue(robot.capabilities().equals(recoveryCapabilities),"Recovery checks preserve current capability limits");
                robot.releaseControl("Fixture finished");
                MujoBots.LOGGER.info("Generic control acceptance {}: forward={} m, nativeSteps={}",id,robot.getX()-start[0],robot.physicsSteps()-steps[0]);
                context.complete();
            } finally {robot.discard();}
        });
    }
    @GameTest(templateName="mujocraft:test_room",tickLimit=40,batchId="mujobots_generic_empty_selectors")
    public void emptyAndNonRobotSelectorsReportTranslatedFailure(TestContext context) {
        var world=context.getWorld();var output=new Output();
        var source=world.getServer().getCommandSource().withWorld(world).withOutput(output);
        var marker=new net.minecraft.entity.decoration.ArmorStandEntity(world,source.getPosition().x,source.getPosition().y,source.getPosition().z);
        world.spawnEntity(marker);
        try {
            for(String target:List.of("@e[tag=absent_f5_fixture]",marker.getUuidAsString()))
                for(String verb:List.of("list ","walk ","stop ","getup ")) {
                    output.messages.clear();
                    String tail=verb.equals("walk ")?" 0.2 0 0":"";
                    context.assertTrue(command(source,"mujobots "+verb+target+tail)==0,"No matching robot returns zero");
                    context.assertTrue(output.has("message.mujobots.none"),"No matching robot uses a translated error");
                    context.assertTrue(!output.has("message.mujobots.command.applied")&&!output.has("message.mujobots.list.count"),"No success summary for unmatched selectors");
                }
        } finally {marker.discard();}
        context.complete();
    }
}
