package dev.mujobots.controller.policy;

import com.google.gson.*;
import dev.mujobots.api.*;
import dev.mujobots.pack.PackValidator;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import static dev.mujobots.controller.policy.PolicySpec.*;

/** Named provider: never substitutes for B-Human or for an unadapted T1 actor. */
public final class K1FootballProvider implements BallSkillProvider {
    private static final FootballCapabilities CAPABILITIES=new FootballCapabilities(Map.of(
        FootballAction.SHOOT,new FootballCapabilities.Speed(4,4),
        FootballAction.PASS,new FootballCapabilities.Speed(.8,.8)));
    @Override public String robotId(){return "booster_k1";}
    @Override public String id(){return "booster_official_k1";}
    @Override public boolean supports(RobotDefinition definition) {
        return definition.id().equals(robotId())&&definition.kind().equals("policy")
            &&definition.data().has("official_football")&&definition.string("motion_profile","").equals("official");
    }
    @Override public FootballCapabilities capabilities(RobotDefinition definition){return supports(definition)?CAPABILITIES:FootballCapabilities.NONE;}
    @Override public BallSkill create(RobotDefinition definition) {
        check(supports(definition),"K1 football selected profile");
        var pack=PolicyControllerKind.pack(definition);
        check(pack.spec.data.has("gait")&&text(pack.spec.data.getAsJsonObject("gait"),"provider").equals("booster-official"),
            "K1 football requires the verified official locomotion contract");
        var declaration=definition.data().getAsJsonObject("official_football");
        String path=PackValidator.path(text(declaration,"profile"));
        byte[] bytes=read(pack,path);
        check(BoosterRecoveryPolicy.sha256(bytes).equals(text(declaration,"sha256")),"K1 football profile hash");
        var profile=JsonParser.parseString(new String(bytes,StandardCharsets.UTF_8)).getAsJsonObject();
        String parent=path.substring(0,path.lastIndexOf('/')+1);
        return new K1FootballSkill(new K1FootballPolicy(profile,pack.spec.joints,name->read(pack,parent+PackValidator.path(name))));
    }
    private static byte[] read(PolicyPack pack,String name) {
        try(var input=pack.resource(name)){return input.readAllBytes();}
        catch(java.io.IOException error){throw new IllegalStateException("K1 football resource "+name,error);}
    }
}
