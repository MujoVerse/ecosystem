package dev.minearena;

import dev.minearena.football.FootballMatch;
import dev.mujobots.MujoBots;
import dev.mujobots.api.ControllableRobot;
import dev.mujobots.api.RobotRegistry;
import dev.mujobots.entity.RobotEntity;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtList;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;

public final class MatchUiActions {
    public record Result(boolean success,String code,String detail){}
    private MatchUiActions(){}
    public static NbtCompound snapshot(ServerWorld world,boolean canManage){
        NbtCompound n=new NbtCompound();n.putInt("uiVersion",1);n.putBoolean("canManage",canManage);
        NbtList choices=new NbtList();
        for(var r:RobotRegistry.all())if(r.live()&&FootballMatch.admissionFailure(r.id())==null){
            NbtCompound c=new NbtCompound();c.putString("id",r.id());c.putString("en",r.name("en"));c.putString("zh",r.name("zh"));choices.add(c);
        }
        n.put("choices",choices);
        var match=MineArenaState.get(world).match;
        if(match==null)return n;
        var s=match.state();
        n.putInt("centerX",match.field().center().getX());n.putInt("centerY",match.field().center().getY());n.putInt("centerZ",match.field().center().getZ());
        n.putBoolean("active",true);n.putString("state",s.stateName());n.putInt("home",s.team(1).score());n.putInt("away",s.team(2).score());
        n.putInt("seconds",s.secondsRemaining());n.putBoolean("firstHalf",s.firstHalf());n.putBoolean("stopped",s.stopped());
        n.putString("notice",match.notice());n.putString("robotState",match.robotState().stateName());n.putInt("setPlay",s.setPlay());n.putBoolean("waiting",match.waiting());
        NbtList roster=new NbtList();
        for(var p:match.players()){
            var entity=world.getEntity(p.robot);
            NbtCompound row=new NbtCompound();row.putInt("team",p.team);row.putInt("number",p.number);row.putInt("color",p.color);row.putString("slot",p.slot.name());
            row.putString("model",entity instanceof RobotEntity robot?robot.robotId():"?");
            row.putBoolean("present",entity!=null&&MujoBots.packAvailable(entity));
            row.putBoolean("controlled",entity instanceof ControllableRobot robot&&robot.controlSource()!=null);
            row.putBoolean("passenger",entity!=null&&entity.hasPassengers());
            row.putInt("penalty",s.team(p.team).players().get(p.number-1).penalty());roster.add(row);
        }
        n.put("roster",roster);return n;
    }
    public static Result execute(ServerWorld world,BlockPos center,boolean canManage,MatchUiActionPayload p){
        String result="success",detail="";boolean success=false;
        if(!MatchUiPolicy.valid(p.action(),p.robot(),p.value(),p.side(),p.other()))result="invalid";
        else if(p.action().equals("refresh"))success=true;
        else if(!canManage)result="permission";
        else {
            var state=MineArenaState.get(world);
            try {
                if(p.action().equals("create")){
                    if(state.match!=null)throw FootballMatch.failure("message.minearena.match.exists");
                    state.match=FootballMatch.create(world,center,p.value(),p.robot());success=true;
                } else if(p.action().equals("clear")){
                    if(state.match!=null){state.match.removeOwnedEntities(world);state.match=null;}success=true;
                } else {
                    if(state.match==null)throw FootballMatch.failure("message.minearena.match.create_first");
                    if(p.action().equals("slot")){
                        state.match.slot(world,p.side(),p.value(),FootballMatch.Slot.values()[p.other()]);success=true;
                    } else {
                        int side=p.action().equals("goal")?p.side():state.match.state().kickingTeam()==FootballMatch.AWAY?1:0;
                        success=p.action().equals("resume")?state.match.resume():state.match.action(p.action(),side,0,0);
                        if(!success){result="rejected";detail=state.match.notice();}
                    }
                }
                state.markDirty();
            }catch(FootballMatch.AdmissionException failure){result="rejected";detail=failure.feedback().getString();}
            catch(IllegalArgumentException|IllegalStateException failure){result="failed";MineArena.LOGGER.warn("Match UI action {} failed",p.action(),failure);}
        }
        return new Result(success,result,detail);
    }
    public static void handle(ServerPlayerEntity player,MatchUiActionPayload p){
        var result=execute(player.getServerWorld(),player.getBlockPos(),player.hasPermissionLevel(2),p);
        NbtCompound n=snapshot(player.getServerWorld(),player.hasPermissionLevel(2));
        n.putInt("uiRequest",p.request());n.putBoolean("uiSuccess",result.success());n.putString("uiResult",result.code());n.putString("uiDetail",result.detail());
        if(ServerPlayNetworking.canSend(player,MatchStatusPayload.ID))ServerPlayNetworking.send(player,new MatchStatusPayload(n));
    }
}
