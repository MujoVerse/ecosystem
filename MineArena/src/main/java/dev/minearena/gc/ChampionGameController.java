package dev.minearena.gc;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** JSON vocabulary used by the pinned Champion developer protocol (v19 semantics). */
public final class ChampionGameController {
    private ChampionGameController() {}
    public static JsonObject json(GameControlPacket packet) {
        JsonObject out=new JsonObject();out.addProperty("version",19);out.addProperty("packetNumber",packet.packetNumber());
        out.addProperty("playersPerTeam",packet.playersPerTeam());out.addProperty("competitionType",new String[]{"SMALL","MIDDLE","LARGE"}[packet.division()]);
        out.addProperty("stopped",packet.stopped());out.addProperty("gamePhase",new String[]{"NORMAL","PENALTY_SHOOT_OUT","EXTRA_TIME","TIMEOUT"}[packet.phase()]);
        out.addProperty("state",packet.stateName());out.addProperty("setPlay",new String[]{"NONE","DIRECT_FREE_KICK","INDIRECT_FREE_KICK","PENALTY_KICK","THROW_IN","GOAL_KICK","CORNER_KICK"}[packet.setPlay()]);
        out.addProperty("firstHalf",packet.firstHalf());out.addProperty("kickingTeam",packet.kickingTeam());
        out.addProperty("secsRemaining",packet.secondsRemaining());out.addProperty("secondaryTime",packet.secondaryTime());
        JsonArray teams=new JsonArray();
        for(var team:packet.teams()) {
            JsonObject t=new JsonObject();t.addProperty("teamNumber",team.number());t.addProperty("fieldPlayerColour",team.bodyColor());
            t.addProperty("goalkeeperColour",team.keeperColor());t.addProperty("goalkeeper",team.keeper());t.addProperty("score",team.score());
            t.addProperty("penaltyShot",team.penaltyShot());t.addProperty("singleShots",team.shotMask());t.addProperty("messageBudget",team.messageBudget());
            JsonArray players=new JsonArray();
            for(var player:team.players()) {
                JsonObject p=new JsonObject();p.addProperty("penalty",penalty(packet.version(),player.penalty()));
                p.addProperty("secsTillUnpenalised",player.secondsRemaining());p.addProperty("warnings",player.warnings());p.addProperty("cautions",player.cautions());
                // v20 added MOTION_IN_STOP and CAUTIONED. Preserve their precise native identity as an extension.
                p.addProperty("sourcePenalty",player.penalty());p.addProperty("sourceVersion",packet.version());players.add(p);
            }
            t.add("players",players);teams.add(t);
        }
        out.add("teams",teams);return out;
    }
    public static String penalty(int version,int value) {
        if(version==19)return switch(value) {
            case 0->"NONE";case 1->"ILLEGAL_POSITIONING";case 2->"MOTION_IN_SET";case 3->"LOCAL_GAME_STUCK";
            case 4->"INCAPABLE_ROBOT";case 5->"PICKED_UP";case 6->"BALL_HOLDING";case 7->"LEAVING_THE_FIELD";
            case 8->"PLAYING_WITH_ARMS_HANDS";case 9->"PUSHING";case 10->"SENT_OFF";case 11->"SUBSTITUTE";
            default->throw new IllegalArgumentException("Unknown v19 penalty "+value);
        };
        return switch(value) {
            case 0->"NONE";case 1->"ILLEGAL_POSITIONING";case 2,3->"MOTION_IN_SET";case 4->"LOCAL_GAME_STUCK";
            case 5->"INCAPABLE_ROBOT";case 6,11->"PICKED_UP";case 7->"BALL_HOLDING";case 8->"LEAVING_THE_FIELD";
            case 9->"PLAYING_WITH_ARMS_HANDS";case 10->"PUSHING";case 12->"SENT_OFF";case 13->"SUBSTITUTE";
            default->throw new IllegalArgumentException("Unknown v20 penalty "+value);
        };
    }
}
