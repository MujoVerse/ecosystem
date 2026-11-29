package dev.robomuseum;

import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import dev.mujobots.entity.RobotEntity;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricEntityTypeBuilder;
import net.minecraft.entity.EntityDimensions;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.SpawnGroup;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import java.util.List;
import java.util.Map;

public final class RoboMuseum implements ModInitializer {
    public static final EntityType<ReplayEntity> REPLAY=Registry.register(Registries.ENTITY_TYPE,Identifier.of("robomuseum","replay"),
        FabricEntityTypeBuilder.<ReplayEntity>create(SpawnGroup.MISC,ReplayEntity::new).dimensions(EntityDimensions.fixed(6,3))
            .trackRangeChunks(6).trackedUpdateRate(20).build());
    public static final Map<BlockPos,String> BUTTONS=Map.ofEntries(
        Map.entry(new BlockPos(-18,66,23),"play1"),Map.entry(new BlockPos(18,66,23),"play2"),
        Map.entry(new BlockPos(-18,66,-1),"play3"),Map.entry(new BlockPos(18,66,-1),"play4"),
        Map.entry(new BlockPos(-3,66,11),"pause"),Map.entry(new BlockPos(0,66,11),"reset"),
        Map.entry(new BlockPos(3,66,11),"slow"),Map.entry(new BlockPos(6,66,11),"normal"),
        Map.entry(new BlockPos(-4,66,-29),"live"),Map.entry(new BlockPos(0,66,-29),"walk"),Map.entry(new BlockPos(4,66,-29),"remove"),
        Map.entry(new BlockPos(0,66,28),"guide"));

    @Override public void onInitialize(){
        ReplayLibrary.load();
        UseBlockCallback.EVENT.register((player,world,hand,hit)->{
            if(hand!=Hand.MAIN_HAND||!(world instanceof ServerWorld server)||MuseumState.get(server).version==0)return ActionResult.PASS;
            String action=BUTTONS.get(hit.getBlockPos());
            if(action!=null){act(server,action,player);return ActionResult.PASS;}return ActionResult.PASS;
        });
        ServerTickEvents.END_WORLD_TICK.register(world->{var state=MuseumState.get(world);
            if(state.walkUntil>0&&world.getTime()>=state.walkUntil){
                if(state.live!=null&&world.getEntity(state.live) instanceof RobotEntity robot){robot.stopMotion();state.walkUntil=0;state.markDirty();}
            }});
        CommandRegistrationCallback.EVENT.register((dispatcher,access,environment)->{
            var root=CommandManager.literal("museum").requires(s->s.hasPermissionLevel(2)).executes(c->{guide(c.getSource().getPlayer());return 1;});
            root.then(CommandManager.literal("build").executes(c->{MuseumScene.build(c.getSource().getWorld());return feedback(c.getSource(),"RoboMuseum 已建成；/museum home 返回入口");}));
            root.then(CommandManager.literal("home").executes(c->{var p=c.getSource().getPlayerOrThrow();p.teleport(c.getSource().getWorld(),0,65,31,java.util.Set.of(),180,0);return 1;}));
            root.then(CommandManager.literal("guide").executes(c->{guide(c.getSource().getPlayer());return 1;}));
            root.then(CommandManager.literal("play").then(CommandManager.argument("stage",IntegerArgumentType.integer(1,4)).executes(c->{play(c.getSource().getWorld(),IntegerArgumentType.getInteger(c,"stage"),c.getSource().getPlayer());return 1;})));
            for(String action:new String[]{"pause","reset","live","walk","remove"})root.then(CommandManager.literal(action).executes(c->{act(c.getSource().getWorld(),action,c.getSource().getPlayer());return 1;}));
            root.then(CommandManager.literal("speed").then(CommandManager.argument("value",FloatArgumentType.floatArg(.25f,2f)).executes(c->{speed(c.getSource().getWorld(),FloatArgumentType.getFloat(c,"value"));return 1;})));
            dispatcher.register(root);
        });
    }
    public static List<ReplayEntity> replays(ServerWorld world){return List.copyOf(world.getEntitiesByType(REPLAY,e->e.getCommandTags().contains("robomuseum")));}
    public static void play(ServerWorld world,int stage,PlayerEntity player){
        for(var replay:replays(world)){replay.removeCommandTag("museum_paused");replay.restart(replay.stage()==stage);}
        message(player,"展项 "+stage+" 正在回放 · 右键中厅按钮可暂停、重置、慢放");
    }
    public static void speed(ServerWorld world,float value){for(var e:replays(world))e.setSpeed(value);}
    public static void act(ServerWorld world,String action,PlayerEntity player){
        if(action.startsWith("play")){play(world,Integer.parseInt(action.substring(4)),player);return;}
        switch(action){
            case "guide"->guide(player);
            case "pause"->{var all=replays(world);boolean playing=all.stream().anyMatch(ReplayEntity::playing);
                if(playing){for(var e:all)if(e.playing()){e.addCommandTag("museum_paused");e.setPlaying(false);}}
                else {for(var e:all)if(e.getCommandTags().contains("museum_paused")){e.removeCommandTag("museum_paused");e.setPlaying(true);}}
                message(player,playing?"回放已暂停":"回放已继续");}
            case "reset"->{for(var e:replays(world)){e.restart(false);e.removeCommandTag("museum_paused");}message(player,"所有回放已复位，选择展台重新播放");}
            case "slow"->{speed(world,.5f);message(player,"回放速度：0.5×");}
            case "normal"->{speed(world,1);message(player,"回放速度：1×");}
            case "live"->startLive(world,player);
            case "walk"->{var s=MuseumState.get(world);if(s.live!=null&&world.getEntity(s.live) instanceof RobotEntity robot){robot.walk(.25,0,0);s.walkUntil=world.getTime()+120;s.markDirty();message(player,"实时 G1：慢走 6 秒仿真时间，然后请求站定");}else message(player,"先按“启用实时 G1”");}
            case "remove"->{var s=MuseumState.get(world);if(s.live!=null){var entity=world.getEntity(s.live);if(entity==null){message(player,"请走近实时实验台，等待机器人载入后再收起");return;}entity.discard();}s.live=null;s.walkUntil=0;s.markDirty();message(player,"实时 G1 已收起，回放展区继续可用");}
            default->throw new IllegalArgumentException("Unknown museum action "+action);
        }
    }
    private static void startLive(ServerWorld world,PlayerEntity player){var state=MuseumState.get(world);
        if(state.live!=null){message(player,"实时实验台已有一台 G1；可慢走或收起");return;}
        var robot=dev.mujobots.api.RobotRegistry.spawnLive(world,"g1",new Vec3d(0,65,-43),-90);robot.addCommandTag("robomuseum_live");
        state.live=robot.getUuid();state.markDirty();message(player,"实时 G1 已启用：真实物理与全身控制，默认保持站立");
    }
    private static void message(PlayerEntity player,String text){if(player!=null)player.sendMessage(Text.literal(text),false);}
    private static int feedback(ServerCommandSource source,String text){source.sendFeedback(()->Text.literal(text),false);return 1;}
    public static void guide(PlayerEntity player){if(player==null)return;
        message(player,"人形运控博物馆 · 入口→左右回放展台→北侧实时实验室。右键展台按钮开始；左右身份以展牌为准。回放不进行实时推理。");
        for(int i=1;i<=4;i++){int stage=i;player.sendMessage(Text.literal("[播放展项 "+i+"] ").styled(s->s.withColor(0x65dfde).withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND,"/museum play "+stage))),false);}
        player.sendMessage(Text.literal("[SONIC 原作者项目] ").styled(s->s.withColor(0x65dfde).withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL,"https://nvlabs.github.io/GEAR-SONIC/"))),false);
    }
}
