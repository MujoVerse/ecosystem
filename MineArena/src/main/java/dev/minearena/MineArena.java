package dev.minearena;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import dev.minearena.arena.ArenaScene;
import dev.minearena.football.FootballMatch;
import dev.minearena.football.FootballTask;
import dev.minearena.item.FootballItem;
import dev.mujobots.api.RobotRegistry;
import dev.minearena.scenario.ScenarioType;
import dev.minearena.scenario.Scenarios;
import dev.mujobots.MujoBots;
import dev.mujobots.api.ControllableRobot;
import dev.mujobots.api.RobotCommandRules;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents;
import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.command.argument.Vec3ArgumentType;
import net.minecraft.item.Item;
import net.minecraft.item.ItemGroups;
import net.minecraft.item.ItemUsageContext;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class MineArena implements ModInitializer {
    public static final Logger LOGGER=LoggerFactory.getLogger("MineArena");
    public static final Item FOOTBALL=Registry.register(Registries.ITEM,Identifier.of("minearena","football"),new FootballItem(new Item.Settings().maxCount(16)));
    public static final Item ARENA_CAPSULE=Registry.register(Registries.ITEM,Identifier.of("minearena","arena_capsule"),new Item(new Item.Settings().maxCount(1)){
        @Override public ActionResult useOnBlock(ItemUsageContext c){if(c.getWorld() instanceof ServerWorld world){try{FootballTask.start(world,c.getBlockPos().offset(c.getSide()));MineArenaState.get(world).markDirty();}catch(IllegalArgumentException|IllegalStateException failure){if(c.getPlayer()!=null)c.getPlayer().sendMessage(failure instanceof FootballMatch.AdmissionException admission?admission.feedback():Text.literal(failure.getMessage()),true);return ActionResult.FAIL;}}return ActionResult.success(c.getWorld().isClient);}
    });
    @Override public void onInitialize(){
        ItemGroupEvents.modifyEntriesEvent(ItemGroups.TOOLS).register(entries->{entries.add(FOOTBALL);if(FootballTask.available())entries.add(ARENA_CAPSULE);});
        PayloadTypeRegistry.playS2C().register(MatchStatusPayload.ID,MatchStatusPayload.CODEC);
        PayloadTypeRegistry.playC2S().register(MatchUiActionPayload.ID,MatchUiActionPayload.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(MatchUiActionPayload.ID,(packet,context)->
            context.server().execute(()->MatchUiActions.handle(context.player(),packet)));
        RobotCommandRules.register(new RobotCommandRules.Rule(){
            @Override public boolean motionAllowed(java.util.UUID robot){for(MineArenaState s:MineArenaState.active())if(s.match!=null&&!s.match.motionAllowed(robot))return false;return true;}
            @Override public boolean ballTaskAllowed(java.util.UUID robot){for(MineArenaState s:MineArenaState.active())if(s.match!=null&&!s.match.ballAllowed(robot))return false;return true;}
        });
        ServerWorldEvents.LOAD.register((server,world)->MineArenaState.get(world));
        ServerWorldEvents.UNLOAD.register((server,world)->MineArenaState.unload(world));
        ServerEntityEvents.ENTITY_LOAD.register((entity,world)->{if(entity instanceof ControllableRobot && MujoBots.packAvailable(entity)){MineArenaState.get(world);
            FootballTask task=FootballTask.get(entity);if(task!=null)task.attach(entity);}});
        ServerEntityEvents.ENTITY_UNLOAD.register((entity,world)->{if(entity instanceof ControllableRobot){FootballTask task=FootballTask.get(entity);if(task!=null)task.releaseTickets(world);}});
        ServerTickEvents.END_WORLD_TICK.register(world->{MineArenaState state=MineArenaState.get(world);state.tick();if(world.getTime()%5==0)publish(world,state);});
        Scenarios.register(new ScenarioType(){public Identifier id(){return Identifier.of("minearena","football");}public String description(){return "RoboCup football with the official HSL GameController";}public void create(ServerWorld world,BlockPos center){MineArenaState s=MineArenaState.get(world);if(s.match!=null)throw new IllegalArgumentException("A match already exists in this world");s.match=FootballMatch.create(world,center,1);s.markDirty();}});
        Scenarios.register(new ScenarioType(){public Identifier id(){return Identifier.of("minearena","dribble_football");}public String description(){return "Controlled dribble for at least 3 metres, then shoot";}public void create(ServerWorld world,BlockPos center){FootballTask.start(world,center,FootballTask.defaultRobot(true));MineArenaState.get(world).markDirty();}});
        CommandRegistrationCallback.EVENT.register((dispatcher,access,environment)->{
            var root=CommandManager.literal("minearena").requires(s->s.hasPermissionLevel(2)).executes(c->feedback(c.getSource(),"MineArena: field [x y z], demo [x y z], match create [1..5], match ready|set|play|stop|resume|finish|half|extra|shootout|status, roster home|away number RRGGBB"));
            root.then(CommandManager.literal("field").executes(c->field(c.getSource(),BlockPos.ofFloored(c.getSource().getPosition()))).then(CommandManager.argument("center",Vec3ArgumentType.vec3()).executes(c->field(c.getSource(),BlockPos.ofFloored(Vec3ArgumentType.getVec3(c,"center"))))));
            root.then(CommandManager.literal("showcase").then(CommandManager.literal("champion")
                .executes(c->showcase(c.getSource(),BlockPos.ofFloored(c.getSource().getPosition())))
                .then(CommandManager.argument("center",Vec3ArgumentType.vec3()).executes(c->showcase(c.getSource(),BlockPos.ofFloored(Vec3ArgumentType.getVec3(c,"center")))))));
            root.then(CommandManager.literal("demo").executes(c->demo(c.getSource(),BlockPos.ofFloored(c.getSource().getPosition()),FootballTask.defaultRobot(false)))
                .then(CommandManager.argument("robot",StringArgumentType.word()).suggests((c,b)->net.minecraft.command.CommandSource.suggestMatching(RobotRegistry.all().stream().filter(r->r.live()).map(r->r.id()),b))
                    .executes(c->demo(c.getSource(),BlockPos.ofFloored(c.getSource().getPosition()),StringArgumentType.getString(c,"robot")))
                    .then(CommandManager.argument("center",Vec3ArgumentType.vec3()).executes(c->demo(c.getSource(),BlockPos.ofFloored(Vec3ArgumentType.getVec3(c,"center")),StringArgumentType.getString(c,"robot"))))));
            root.then(CommandManager.literal("task")
                .then(CommandManager.literal("status").executes(c->feedback(c.getSource(),nearestTask(c.getSource()).receipt().toString())))
                .then(CommandManager.literal("stop").executes(c->{nearestTask(c.getSource()).cancel();MineArenaState.get(c.getSource().getWorld()).markDirty();return feedback(c.getSource(),"Football scenario stopped");})));
            var match=CommandManager.literal("match").then(CommandManager.literal("create").executes(c->create(c.getSource(),1))
                .then(CommandManager.argument("players",IntegerArgumentType.integer(1,5)).executes(c->create(c.getSource(),IntegerArgumentType.getInteger(c,"players")))));
            for(String name:new String[]{"ready","set","play","stop","resume","finish","half","extra","shootout","finishplay","waitshot","freeshot","finishshot","additional","stuck","refereetimeout"})match.then(CommandManager.literal(name).executes(c->{FootballMatch m=match(c.getSource());boolean ok=name.equals("resume")?m.resume():m.action(name,kickingSide(m),0,0);MineArenaState.get(c.getSource().getWorld()).markDirty();feedback(c.getSource(),(ok?"✓ ":"Rejected · ")+m.notice());return ok?1:0;}));
            match.then(CommandManager.literal("status").executes(c->{FootballMatch m=match(c.getSource());var s=m.state();return feedback(c.getSource(),"Official GC 7.0.0 · "+s.stateName()+" · "+s.team(1).score()+":"+s.team(2).score()+" · "+s.secondsRemaining()+"s · "+(s.firstHalf()?"first":"second")+" half · "+m.notice());}));
            match.then(CommandManager.literal("lasttouch").then(CommandManager.argument("team",StringArgumentType.word()).executes(c->{return lastTouch(c.getSource(),StringArgumentType.getString(c,"team"));})));
            match.then(CommandManager.literal("goal").then(CommandManager.argument("team",StringArgumentType.word()).executes(c->action(c.getSource(),"goal",team(StringArgumentType.getString(c,"team"))-1,0,0))));
            for(String name:new String[]{"penalty","unpenalty","keeper","selectshot","substitute","setplay","timeout"})match.then(CommandManager.literal(name).then(CommandManager.argument("team",StringArgumentType.word()).then(CommandManager.argument("value",IntegerArgumentType.integer(0,20)).executes(c->action(c.getSource(),name,team(StringArgumentType.getString(c,"team"))-1,IntegerArgumentType.getInteger(c,"value"),0)).then(CommandManager.argument("other",IntegerArgumentType.integer(0,20)).executes(c->action(c.getSource(),name,team(StringArgumentType.getString(c,"team"))-1,IntegerArgumentType.getInteger(c,"value"),IntegerArgumentType.getInteger(c,"other")))))));
            match.then(CommandManager.literal("clear").executes(c->{MineArenaState state=MineArenaState.get(c.getSource().getWorld());if(state.match!=null){state.match.removeOwnedEntities(c.getSource().getWorld());state.match=null;state.markDirty();}return feedback(c.getSource(),"Match removed; field blocks remain");}));
            match.then(CommandManager.literal("slot").then(CommandManager.argument("team",StringArgumentType.word())
                .then(CommandManager.argument("number",IntegerArgumentType.integer(1,5)).then(CommandManager.argument("controller",StringArgumentType.word())
                    .suggests((c,b)->net.minecraft.command.CommandSource.suggestMatching(java.util.List.of("champion","builtin","player"),b))
                    .executes(c->slot(c.getSource(),StringArgumentType.getString(c,"team"),IntegerArgumentType.getInteger(c,"number"),StringArgumentType.getString(c,"controller")))))));
            root.then(match);
            root.then(CommandManager.literal("roster").then(CommandManager.argument("team",StringArgumentType.word()).then(CommandManager.argument("number",IntegerArgumentType.integer(1,20)).then(CommandManager.argument("color",StringArgumentType.word()).executes(c->{return roster(c.getSource(),StringArgumentType.getString(c,"team"),IntegerArgumentType.getInteger(c,"number"),StringArgumentType.getString(c,"color"));})))));
            dispatcher.register(root);
        });
    }
    public static FootballMatch stageShowcase(ServerWorld world,BlockPos center) {
        var state=MineArenaState.get(world);if(state.match!=null)throw FootballMatch.failure("message.minearena.match.exists");
        state.match=FootballMatch.showcase(world,center);state.markDirty();return state.match;
    }
    private static int showcase(ServerCommandSource source,BlockPos center) {
        try{stageShowcase(source.getWorld(),center);source.sendFeedback(()->Text.translatable("message.minearena.showcase.created"),false);return 1;}
        catch(FootballMatch.AdmissionException failure){source.sendError(failure.feedback());return 0;}
        catch(IllegalArgumentException|IllegalStateException failure){LOGGER.warn("Showcase creation failed",failure);source.sendError(Text.translatable("message.minearena.showcase.failed"));return 0;}
    }
    private static int slot(ServerCommandSource source,String name,int number,String controller) {
        try {
            int side=switch(name){case "home","1"->1;case "away","2"->2;default->throw FootballMatch.failure("message.minearena.match.invalid_team",name);};
            var m=MineArenaState.get(source.getWorld()).match;
            if(m==null)throw FootballMatch.failure("message.minearena.match.create_first");
            m.slot(source.getWorld(),side,number,FootballMatch.Slot.parse(controller));
            MineArenaState.get(source.getWorld()).markDirty();return 1;
        }catch(FootballMatch.AdmissionException failure){source.sendError(failure.feedback());return 0;}
    }
    private static int lastTouch(ServerCommandSource source,String name)throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        try{match(source).lastTouch(source.getWorld(),team(name));MineArenaState.get(source.getWorld()).markDirty();return 1;}
        catch(FootballMatch.AdmissionException failure){source.sendError(failure.feedback());return 0;}
    }
    private static int roster(ServerCommandSource source,String name,int number,String color)throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        int side=team(name);String hex=color.startsWith("#")?color.substring(1):color;
        if(!hex.matches("[0-9a-fA-F]{6}")){source.sendError(Text.translatable("message.minearena.match.invalid_color",color));return 0;}
        try{match(source).appearance(source.getWorld(),side,number,Integer.parseInt(hex,16));return feedback(source,"Player appearance updated");}
        catch(FootballMatch.AdmissionException failure){source.sendError(failure.feedback());return 0;}
    }
    private static int kickingSide(FootballMatch m){return m.state().kickingTeam()==FootballMatch.AWAY?1:0;}
    private static int team(String name)throws com.mojang.brigadier.exceptions.CommandSyntaxException{return switch(name){case "home","1"->1;case "away","2"->2;default->throw new com.mojang.brigadier.exceptions.SimpleCommandExceptionType(Text.translatable("message.minearena.match.invalid_team",name)).create();};}
    private static FootballMatch match(ServerCommandSource source)throws com.mojang.brigadier.exceptions.CommandSyntaxException{FootballMatch m=MineArenaState.get(source.getWorld()).match;if(m==null)throw new com.mojang.brigadier.exceptions.SimpleCommandExceptionType(Text.translatable("message.minearena.match.create_first")).create();return m;}
    private static int action(ServerCommandSource source,String name,int side,int value,int other)throws com.mojang.brigadier.exceptions.CommandSyntaxException{FootballMatch m=match(source);boolean ok=m.action(name,side,value,other);MineArenaState.get(source.getWorld()).markDirty();feedback(source,(ok?"✓ ":"Rejected · ")+m.notice());return ok?1:0;}
    private static int field(ServerCommandSource source,BlockPos center){ArenaScene.build(source.getWorld(),center);return feedback(source,"MineArena field built from ordinary saved Minecraft blocks");}
    private static int demo(ServerCommandSource source,BlockPos center,String id){var robot=FootballTask.start(source.getWorld(),center,id);MineArenaState.get(source.getWorld()).markDirty();return feedback(source,"MineArena demo robot "+robot.getUuidAsString());}
    private static FootballTask nearestTask(ServerCommandSource source){return source.getWorld().getEntitiesByType(dev.mujobots.MujoBots.ROBOT,e->FootballTask.get(e)!=null&&e.squaredDistanceTo(source.getPosition())<128*128).stream().min(java.util.Comparator.comparingDouble(e->e.squaredDistanceTo(source.getPosition()))).map(FootballTask::get).orElseThrow(()->new IllegalArgumentException("No football scenario within 128 m"));}
    private static int create(ServerCommandSource source,int count){MineArenaState state=MineArenaState.get(source.getWorld());if(state.match!=null)throw new IllegalArgumentException("A saved match already exists in this world");try{state.match=FootballMatch.create(source.getWorld(),BlockPos.ofFloored(source.getPosition()),count);}catch(FootballMatch.AdmissionException failure){source.sendError(failure.feedback());return 0;}state.markDirty();return feedback(source,"Official HSL match created: "+count+" v "+count+" · /minearena match ready");}
    private static int feedback(ServerCommandSource source,String text){source.sendFeedback(()->Text.literal(text),false);return 1;}
    private static void publish(ServerWorld world,MineArenaState state){
        NbtCompound n=MatchUiActions.snapshot(world,false);
        for(var player:world.getPlayers())if(ServerPlayNetworking.canSend(player,MatchStatusPayload.ID)){
            NbtCompound copy=n.copy();copy.putBoolean("canManage",player.hasPermissionLevel(2));
            ServerPlayNetworking.send(player,new MatchStatusPayload(copy));
        }
    }
}
