package dev.mujobots.controller.policy;

import com.google.gson.*;
import dev.mujobots.api.*;
import dev.mujobots.pack.PackValidator;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import static dev.mujobots.controller.policy.PolicySpec.*;

/** Explicit official T1 binding; B-Human and unadapted candidates remain separate. */
public final class T1FootballProvider implements BallSkillProvider {
    private static final FootballCapabilities CAPABILITIES=new FootballCapabilities(Map.of(
        FootballAction.SHOOT,new FootballCapabilities.Speed(3,3)));
    private static final FootballCapabilities FANCY_CAPABILITIES=new FootballCapabilities(Map.of(
        FootballAction.SHOOT,new FootballCapabilities.Speed(3,3),FootballAction.KICK,new FootballCapabilities.Speed(3,3)));
    @Override public String robotId(){return "booster_t1";}
    @Override public String id(){return "booster_official_t1";}
    @Override public boolean supports(RobotDefinition definition) {
        return definition.id().equals(robotId())&&definition.kind().equals("policy")
            &&definition.data().has("official_football")&&definition.string("motion_profile","").equals("official");
    }
    @Override public FootballCapabilities capabilities(RobotDefinition definition){
        if(!supports(definition))return FootballCapabilities.NONE;
        var declaration=definition.data().getAsJsonObject("official_football");
        if(declaration.has("goalkeep")&&declaration.get("goalkeep").getAsBoolean()) {
            var actions=new java.util.HashMap<>(Map.of(FootballAction.SHOOT,new FootballCapabilities.Speed(3,3),
                FootballAction.KICK,new FootballCapabilities.Speed(3,3),
                FootballAction.GOALKEEP,new FootballCapabilities.Speed(0,0)));
            if(declaration.has("short_pass")&&declaration.get("short_pass").getAsBoolean())
                actions.put(FootballAction.PASS,new FootballCapabilities.Speed(1.5,1.5));
            if(declaration.has("fancy_forward")&&declaration.get("fancy_forward").getAsBoolean())
                actions.put(FootballAction.FANCY_FORWARD_KICK,new FootballCapabilities.Speed(3,3));
            return new FootballCapabilities(actions);
        }
        return declaration.has("fancy_kick")&&declaration.get("fancy_kick").getAsBoolean()?FANCY_CAPABILITIES:CAPABILITIES;
    }
    @Override public BallSkill create(RobotDefinition definition) {
        check(supports(definition),"T1 football selected profile");var pack=PolicyControllerKind.pack(definition);
        check(pack.spec.data.has("gait")&&text(pack.spec.data.getAsJsonObject("gait"),"provider").equals("booster-official"),
            "T1 football requires official locomotion");
        var declaration=definition.data().getAsJsonObject("official_football");
        String path=PackValidator.path(text(declaration,"profile"));byte[] bytes=read(pack,path);
        check(BoosterRecoveryPolicy.sha256(bytes).equals(text(declaration,"sha256")),"T1 football profile hash");
        var profile=JsonParser.parseString(new String(bytes,StandardCharsets.UTF_8)).getAsJsonObject();
        String parent=path.substring(0,path.lastIndexOf('/')+1);
        return new T1FootballSkill(new T1FootballPolicy(profile,pack.spec.joints,name->read(pack,parent+PackValidator.path(name))));
    }
    private static byte[] read(PolicyPack pack,String name) {
        try(var input=pack.resource(name)){return input.readAllBytes();}
        catch(java.io.IOException error){throw new IllegalStateException("T1 football resource "+name,error);}
    }
}
