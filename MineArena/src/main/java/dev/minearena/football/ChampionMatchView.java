package dev.minearena.football;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.minearena.gc.ChampionGameController;
import dev.mujobots.api.ControllableRobot;
import dev.mujobots.entity.FootballBallEntity;
import net.minecraft.server.world.ServerWorld;

/** Read-only bridge input. Uses the delayed robot-facing referee channel. */
public final class ChampionMatchView {
    private static final Gson GSON=new Gson();
    private ChampionMatchView() {}
    public static JsonObject snapshot(FootballMatch match,ServerWorld world) {
        JsonObject out=new JsonObject();out.addProperty("match_id",match.ballId().toString());out.addProperty("dimension",world.getRegistryKey().getValue().toString());
        out.addProperty("ball_id",match.ballId().toString());
        out.addProperty("referee_sequence",match.refereeSequence());out.addProperty("waiting",match.waiting());
        out.add("game",ChampionGameController.json(match.robotState()));
        var field=match.field();var d=field.dimensions();JsonObject geometry=new JsonObject();
        geometry.addProperty("length",d.length());geometry.addProperty("width",d.width());geometry.addProperty("goal_width",d.goalWidth());
        geometry.addProperty("circle_radius",d.circleRadius());geometry.addProperty("penalty_dist",d.penaltyDistance());
        geometry.addProperty("penalty_area_length",d.penaltyDepth());geometry.addProperty("penalty_area_width",d.penaltyWidth());
        geometry.addProperty("goal_area_length",d.goalAreaDepth());geometry.addProperty("goal_area_width",d.goalAreaWidth());out.add("field",geometry);
        out.add("center",GSON.toJsonTree(new double[]{field.centerTop().x,field.centerTop().y,field.centerTop().z}));
        out.addProperty("native_step",dev.mujocraft.world.PhysicsWorld.get(world).substeps());
        if(world.getEntity(match.ballId()) instanceof FootballBallEntity ball)out.add("ball",GSON.toJsonTree(new double[]{ball.getX(),ball.getY(),ball.getZ()}));
        JsonArray players=new JsonArray();
        for(var p:match.players()) {
            JsonObject player=new JsonObject();player.addProperty("uuid",p.robot.toString());player.addProperty("team",p.team);player.addProperty("number",p.number);
            player.addProperty("slot",p.slot.name().toLowerCase(java.util.Locale.ROOT));player.addProperty("ball_touches",p.touches);player.addProperty("falls",p.falls);
            player.addProperty("fallen_seconds",p.fallenSteps*.002);player.addProperty("pickups",p.pickups);
            var entity=world.getEntity(p.robot);
            if(entity instanceof ControllableRobot robot&&dev.mujobots.MujoBots.packAvailable(entity)) {
                player.addProperty("type",dev.mujobots.api.RobotRegistry.id(entity));player.addProperty("controlled",robot.controlSource()!=null);
                if(entity instanceof dev.mujobots.api.PhysicalRobot physical)player.addProperty("ball_skill_policy_steps",physical.ballSkillPolicySteps());
                var o=robot.observation();JsonObject observation=new JsonObject();
                observation.add("root_position",GSON.toJsonTree(new double[]{o.rootPosition().x,o.rootPosition().y,o.rootPosition().z}));
                observation.addProperty("yaw",o.yaw());observation.addProperty("upright",o.upright());observation.add("recovery",GSON.toJsonTree(o.recovery()));
                observation.addProperty("native_step",o.worldSubsteps());player.add("observation",observation);
            }
            players.add(player);
        }
        out.add("players",players);return out;
    }
}
