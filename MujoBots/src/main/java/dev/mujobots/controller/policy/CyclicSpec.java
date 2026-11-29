package dev.mujobots.controller.policy;

import com.google.gson.*;
import java.util.*;
import static dev.mujobots.controller.policy.PolicySpec.*;

/** Data contract for a shared cyclic walking/ball-policy session. */
public final class CyclicSpec {
    private CyclicSpec() {}
    public static int validate(PolicySpec spec) {
        var phase=spec.observation.getAsJsonObject("phase");
        check(spec.floatState&&spec.floatAction&&!spec.positionActuation&&spec.action.has("frequency")&&spec.action.get("frequency").getAsBoolean(),
            "cyclic history requires float32 state/action and a frequency output");
        int n=spec.actionJoints.length;
        check(!spec.observation.has("terms")&&!spec.observation.has("history"),"cyclic observation uses phase.history and its declared layout");
        int history=integer(phase,"history");check(history>0,"positive phase history");
        var limits=phase.getAsJsonArray("joint_limits");check(limits.size()==n,"phase joint limits");
        for(var item:limits){var pair=numbers(item,2);check(pair[0]<=pair[1],"ordered phase joint limits");}
        for(String key:List.of("base_frequency","velocity_scale","velocity_change_limit","stop_delay","stop_forward",
                "ball_position_limit","old_ball_reset_distance"))check(numbers(phase.get(key),1)[0]>0,"positive phase "+key);
        var frequency=numbers(phase.get("frequency_clip"),2);
        check(frequency[0]<=frequency[1]&&phase.get("base_frequency").getAsDouble()+frequency[0]>0,"positive ordered frequency");
        numbers(phase.get("slow_command"),3);
        var soles=phase.getAsJsonArray("soles");check(soles.size()==2,"two sole bodies");
        for(var value:soles){var sole=value.getAsJsonObject();check(Arrays.asList(spec.bodies).contains(text(sole,"body")),"sole body");numbers(sole.get("offset"),3);}
        if(spec.data.has("ball_skill")) {
            var skill=spec.data.getAsJsonObject("ball_skill");
            check(text(skill,"handoff").equals("shared_phase"),"cyclic ball handoff must share phase state");
            var action=skill.getAsJsonObject("action");
            check(Arrays.equals(strings(action,"joints"),spec.actionJoints)&&action.get("frequency").getAsBoolean()&&text(action,"dtype").equals("float32"),
                "shared phase requires the same ordered joints and frequency channel");
            for(String key:List.of("scale","bias","offset"))numbers(action.has(key)?action.get(key):new JsonPrimitive(key.equals("scale")?1:0),n);
            range(action,"clip");double filter=action.has("filter")?numbers(action.get("filter"),1)[0]:1;
            check(filter>0&&filter<=1,"ball action filter");
            var observation=skill.getAsJsonObject("observation");check(text(observation,"layout").equals("cyclic_ball"),"cyclic ball observation layout");
            range(observation,"clip");
            for(String key:List.of("position_scale","velocity_scale","velocity_limit","speed_scale"))check(numbers(observation.get(key),1)[0]>0,"positive ball "+key);
            for(double flag:numbers(observation.get("flags"),3))check(flag==0||flag==1,"binary ball flags");
            var entry=skill.getAsJsonObject("entry");double distance=numbers(entry.get("distance"),1)[0],hysteresis=numbers(entry.get("hysteresis"),1)[0];
            check(hysteresis>=0&&hysteresis<distance,"ball entry envelope");
            if(skill.has("approach")) {
                var approach=skill.getAsJsonObject("approach");
                for(String key:List.of("speed","turn_gain","turn_before_angle"))check(numbers(approach.get(key),1)[0]>0,"positive ball approach "+key);
                check(approach.get("turn_before_angle").getAsDouble()<=Math.PI,"ball approach turn angle");
            }
            check(numbers(skill.getAsJsonObject("exit").get("unseen_seconds"),1)[0]>0,"positive ball age");
            var speed=numbers(skill.get("speed"),2);check(speed[0]>0&&speed[0]<=speed[1],"ordered positive ball speed");
            var model=skill.getAsJsonObject("model");dev.mujobots.pack.PackValidator.path(text(model,"file"));text(model,"input");text(model,"output");
            for(String key:List.of("input_dtype","output_dtype"))check(!model.has(key)||text(model,key).equals("float32"),"ball model "+key);
            check(Arrays.equals(shape(model,"input_shape"),new long[]{1,23+3L*n})&&Arrays.equals(shape(model,"output_shape"),new long[]{1,n+1}),"cyclic ball tensor contract");
        }
        return history*(8+2*n)+n+12;
    }
    public static long[] shape(JsonObject network,String key){
        var values=network.getAsJsonArray(key);long[] shape=new long[values.size()];
        for(int i=0;i<shape.length;i++) {
            var value=values.get(i);check(value.isJsonPrimitive()&&value.getAsJsonPrimitive().isNumber()&&value.getAsString().matches("[0-9]+"),"integer tensor shape");
            shape[i]=value.getAsLong();check(shape[i]>0,"positive tensor shape");
        }
        return shape;
    }
}
