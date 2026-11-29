package dev.mujobots.controller.g1;

import dev.mujobots.api.RobotDefinition;
import dev.mujobots.controller.ControllerPackValidation;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import static dev.mujobots.controller.ControllerPackValidation.check;

final class G1PackValidator {
    private G1PackValidator() {}
    static void validate(Path root,RobotDefinition definition)throws IOException {
        var data=new ControllerPackValidation(root,definition);
        var c=definition.data().getAsJsonObject("capabilities");
        check(!c.get("recovery").getAsBoolean(),"G1 recovery is not supplied");
        if(c.has("head"))for(var value:c.getAsJsonArray("head"))check(value.getAsDouble()==0,"G1 head control is not supplied");
        data.strings(data.jointKey);data.strings("bodies");
        check(data.profile.getAsJsonArray(data.jointKey).size()==29,"joint count");
        for(var key:List.of("default_angles","kps","kds","g1_action_scale"))data.numbers(key,29);
        for(var key:List.of("isaaclab_to_mujoco","mujoco_to_isaaclab"))data.indices(key,29,29);
        check(data.profile.has("rootHeight")&&data.profile.get("rootHeight").isJsonPrimitive()
            &&data.profile.getAsJsonPrimitive("rootHeight").isNumber()&&Double.isFinite(data.profile.get("rootHeight").getAsDouble())
            &&data.profile.get("rootHeight").getAsDouble()>0,"rootHeight");
        data.file(data.parameter("encoder"));data.file(data.parameter("decoder"));
        var motions=data.json(data.parameter("motions"));check(motions.has("stand")&&motions.has("walk"),"stand/walk references");
        var walk=c.getAsJsonArray("walk");
        check(walk.get(0).getAsDouble()==0||motions.has("backward"),"backward envelope needs reference");
        check(walk.get(2).getAsDouble()==0||motions.has("left")&&motions.has("right"),"lateral envelope needs references");
        check(!c.get("dribble").getAsBoolean()||motions.has("dribble"),"dribble capability needs reference");
        for(var motion:motions.entrySet())data.file(motion.getValue().getAsJsonObject().get("resource").getAsString());
        data.visuals();
    }
}
