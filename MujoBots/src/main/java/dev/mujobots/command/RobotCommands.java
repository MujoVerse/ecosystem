package dev.mujobots.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.*;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.mujobots.MujoBots;
import dev.mujobots.api.*;
import dev.mujobots.entity.RobotEntity;
import dev.mujobots.exhibit.ExhibitEntity;
import net.minecraft.command.CommandSource;
import net.minecraft.command.argument.*;
import net.minecraft.entity.Entity;
import net.minecraft.server.command.*;
import net.minecraft.text.*;
import net.minecraft.util.Formatting;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import java.util.*;
import static net.minecraft.server.command.CommandManager.*;

public final class RobotCommands {
    private RobotCommands() {}
    public static void register(CommandDispatcher<ServerCommandSource> dispatcher) {
        var root=literal("mujobots").requires(s->s.hasPermissionLevel(2))
            .executes(c->{c.getSource().sendFeedback(()->Text.translatable("message.mujobots.help"),false);return 1;})
            .then(dev.mujobots.recording.RecordingCommands.command())
            .then(dev.mujobots.drone.DroneCommands.command())
            .then(literal("spawn").then(argument("robot",StringArgumentType.word())
                .suggests((c,b)->CommandSource.suggestMatching(RobotRegistry.all().stream().map(RobotDefinition::id),b))
                .executes(c->spawn(c,c.getSource().getPosition(),facing(c.getSource())))
                .then(literal("motion").then(argument("profile",StringArgumentType.word())
                    .suggests((c,b)->{
                        var robot=RobotRegistry.get(StringArgumentType.getString(c,"robot"));
                        return CommandSource.suggestMatching(robot==null?List.of():RobotMotionProfiles.profiles(robot).stream().map(RobotMotionProfiles.Profile::id).toList(),b);
                    }).executes(c->spawnMotion(c))))
                .then(argument("pos",Vec3ArgumentType.vec3())
                    .executes(c->spawn(c,Vec3ArgumentType.getVec3(c,"pos"),facing(c.getSource())))
                    .then(argument("yaw",FloatArgumentType.floatArg()).executes(c->spawn(c,Vec3ArgumentType.getVec3(c,"pos"),FloatArgumentType.getFloat(c,"yaw")))))))
            .then(literal("robots").executes(c->robots(c.getSource(),""))
                .then(argument("category",StringArgumentType.word())
                    .suggests((c,b)->CommandSource.suggestMatching(RobotRegistry.all().stream().map(RobotDefinition::category).distinct(),b))
                    .executes(c->robots(c.getSource(),StringArgumentType.getString(c,"category")))))
            .then(literal("list").executes(c->list(c.getSource(),present(c.getSource())))
                .then(argument("targets",EntityArgumentType.entities()).executes(c->list(c.getSource(),EntityArgumentType.getOptionalEntities(c,"targets")))))
            .then(walk())
            .then(literal("speeds")
                .executes(c->speeds(c.getSource()))
                .then(literal("reload").executes(c->reloadSpeeds(c.getSource()))))
            .then(action("stop",true,r->{r.stopMotion();return null;}))
            .then(action("getup",false,r->!r.capabilities().recovery()?"message.mujobots.getup.unsupported":
                r.requestRecovery()?null:"message.mujobots.getup.not_fallen"));
        dispatcher.register(root);
    }
    private static float facing(ServerCommandSource source) { return MathHelper.wrapDegrees(source.getRotation().y+180); }
    private static int speeds(ServerCommandSource source) {
        int count=0;
        for(var robot:RobotRegistry.all())if(robot.live())for(var profile:RobotMotionProfiles.profiles(robot)) {
            var selected=RobotMotionProfiles.select(robot,profile.id());
            var limits=selected.capabilities();
            String line=String.format(Locale.ROOT,"%s / %s: vx=[%.3f, %.3f] m/s; vy=+/-%.3f m/s; yaw=+/-%.3f rad/s",
                robot.id(),RobotSpeedLimits.profile(selected),limits.minimumForward(),limits.maximumForward(),limits.maximumLateral(),limits.maximumYawRate());
            source.sendFeedback(()->Text.literal(line),false);count++;
        }
        source.sendFeedback(()->Text.literal(String.valueOf(RobotSpeedLimits.path())),false);
        return count;
    }
    private static int reloadSpeeds(ServerCommandSource source) {
        try {
            int count=RobotSpeedLimits.reload(RobotRegistry.all());
            source.sendFeedback(()->Text.translatable("message.mujobots.speeds.reloaded",count),true);
            return count;
        }catch(java.io.IOException|RuntimeException error) {
            source.sendError(Text.translatable("message.mujobots.speeds.failed",error.getMessage()));return 0;
        }
    }
    private static int spawnMotion(CommandContext<ServerCommandSource> context) {
        var source=context.getSource();
        try {
            var robot=RobotRegistry.spawnLive(source.getWorld(),StringArgumentType.getString(context,"robot"),source.getPosition(),facing(source),StringArgumentType.getString(context,"profile"));
            source.sendFeedback(()->Text.literal(robot.robotId()+" / "+robot.motionProfile()+" / "+robot.getUuidAsString()),false);return 1;
        }catch(IllegalArgumentException|IllegalStateException error){source.sendError(Text.literal(error.getMessage()));return 0;}
    }
    private static int spawn(CommandContext<ServerCommandSource> context,Vec3d feet,float yaw) {
        var source=context.getSource();String id=StringArgumentType.getString(context,"robot");
        if (RobotRegistry.get(id)==null) { source.sendError(RobotRegistry.missingMessage(id));return 0; }
        try {
            var entity=RobotRegistry.spawn(source.getWorld(),id,feet,yaw);
            source.sendFeedback(()->Text.translatable("message.mujobots.spawned",id,entity.getUuidAsString()),false);
            return 1;
        } catch (IllegalStateException error) { source.sendError(Text.translatable("message.mujobots.runtime",id,error.getMessage()));return 0; }
    }
    private static int robots(ServerCommandSource source,String category) {
        int count=0;String pack="";
        for(var robot:RobotRegistry.all().stream().filter(r->category.isEmpty()||category.equals(r.category()))
                .sorted(Comparator.comparing(RobotDefinition::packId).thenComparing(RobotDefinition::id)).toList()) {
            if(!pack.equals(robot.packId())) {
                pack=robot.packId();String group=pack;
                source.sendFeedback(()->Text.translatable("message.mujobots.robots.pack",group).formatted(Formatting.GOLD),false);
            }
            String suggestion="/mujobots spawn "+robot.id();
            var line=Text.literal(robot.id()+"  ").append(robot.displayName()).styled(style->style.withColor(Formatting.AQUA)
                .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND,suggestion))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,Text.literal(suggestion))));
            source.sendFeedback(()->line,false);count++;
        }
        int total=count;source.sendFeedback(()->Text.translatable("message.mujobots.robots.count",total),false);return count;
    }
    private static List<Entity> present(ServerCommandSource source) {
        var result=new ArrayList<Entity>();
        source.getWorld().iterateEntities().forEach(e->{if(e instanceof RobotEntity||e instanceof ExhibitEntity)result.add(e);});
        return result;
    }
    private static int list(ServerCommandSource source,Collection<? extends Entity> targets) {
        int count=0;
        for(var e:targets) {
            String id,state;
            if(e instanceof RobotEntity robot) {
                id=robot.robotId();state=robot.packAvailable()?robot.motionProfile()+" / "+robot.recordingPolicy()+" / "+robot.recoveryStatus().state()
                    +(robot.recoveryStatus().state()==RobotRecoveryStatus.State.FAILED?": "+robot.recoveryStatus().message():""):robot.getName().getString();
            } else if(e instanceof ExhibitEntity exhibit) {id=exhibit.robotId();state="exhibit";}
            else continue;
            String robot=id,status=state;
            source.sendFeedback(()->Text.translatable("message.mujobots.list.entry",robot,e.getUuidAsString(),status),false);count++;
        }
        if(count==0)return none(source);
        int total=count;source.sendFeedback(()->Text.translatable("message.mujobots.list.count",total),false);return count;
    }
    private static LiteralArgumentBuilder<ServerCommandSource> walk() {
        return literal("walk").then(velocities(false)).then(argument("targets",EntityArgumentType.entities()).then(velocities(true)));
    }
    private static com.mojang.brigadier.builder.RequiredArgumentBuilder<ServerCommandSource,Double> velocities(boolean explicit) {
        return CommandManager.argument("forward",DoubleArgumentType.doubleArg())
            .then(argument("left",DoubleArgumentType.doubleArg()).then(argument("turn",DoubleArgumentType.doubleArg()).executes(c->
                apply(c,explicit,true,r->{
                    if(!r.capabilities().walking())return "message.mujobots.walk.unsupported";
                    r.walk(DoubleArgumentType.getDouble(c,"forward"),DoubleArgumentType.getDouble(c,"left"),DoubleArgumentType.getDouble(c,"turn"));
                    return null;
                }))));
    }
    @FunctionalInterface private interface RobotAction { String run(RobotEntity robot); }
    private static LiteralArgumentBuilder<ServerCommandSource> action(String name,boolean respectClaim,RobotAction action) {
        return literal(name).executes(c->apply(c,false,respectClaim,action))
            .then(argument("targets",EntityArgumentType.entities()).executes(c->apply(c,true,respectClaim,action)));
    }
    private static int apply(CommandContext<ServerCommandSource> context,boolean explicit,boolean respectClaim,RobotAction action) throws CommandSyntaxException {
        var source=context.getSource();
        Collection<? extends Entity> targets=explicit?EntityArgumentType.getOptionalEntities(context,"targets"):
            source.getWorld().getEntitiesByType(MujoBots.ROBOT,r->r.packAvailable()&&r.squaredDistanceTo(source.getPosition())<=64*64)
                .stream().min(Comparator.comparingDouble(r->r.squaredDistanceTo(source.getPosition()))).map(List::of).orElse(List.of());
        int count=0,matched=0;
        for(var entity:targets) {
            if(!(entity instanceof RobotEntity robot)||!robot.packAvailable())continue;
            matched++;
            String error=respectClaim&&robot.controlSource()!=null?"message.mujobots.controlled":action.run(robot);
            if(error==null)count++;else source.sendError(Text.translatable(error,robot.robotId()));
        }
        if(matched==0)return none(source);
        int total=count;source.sendFeedback(()->Text.translatable("message.mujobots.command.applied",total),false);return count;
    }
    private static int none(ServerCommandSource source) {
        source.sendError(Text.translatable("message.mujobots.none"));return 0;
    }
}
