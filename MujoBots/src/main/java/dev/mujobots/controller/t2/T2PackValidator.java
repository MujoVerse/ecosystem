package dev.mujobots.controller.t2;

import dev.mujobots.api.RobotDefinition;
import dev.mujobots.controller.ControllerPackValidation;
import java.io.IOException;
import java.nio.*;
import java.nio.file.*;
import java.util.List;
import static dev.mujobots.controller.ControllerPackValidation.check;

final class T2PackValidator {
    private T2PackValidator() {}
    static void validate(Path root,RobotDefinition definition)throws IOException {
        var data=new ControllerPackValidation(root,definition);
        check(!definition.data().getAsJsonObject("capabilities").get("dribble").getAsBoolean(),"T2 does not supply reference dribble");
        data.strings(data.jointKey);data.strings("body_names");
        check(data.profile.getAsJsonArray(data.jointKey).size()==31,"joint count");
        for(var key:List.of("T2_DEFAULTS","T2_KP","T2_KD"))data.numbers(key,31);
        data.indices("T2_POLICY_INDICES",23,31);
        network(data.file(data.parameter("walk")),800,23);
        for(var name:List.of("supine","prone"))network(data.file(data.parameter(name)),164,31);
        var recovery=data.json(data.parameter("recoveryProfile"));
        for(var key:List.of("URDF_TO_LAB","LAB_TO_URDF","PRONE_ZERO_WAYPOINT_JOINTS"))
            check(recovery.has(key)&&recovery.get(key).isJsonArray(),"recovery "+key);
        check(recovery.has("variants")&&recovery.getAsJsonObject("variants").has("supine")
            &&recovery.getAsJsonObject("variants").has("prone"),"recovery variants");
        data.visuals();
    }
    private static void network(Path path,int inputs,int outputs)throws IOException {
        try {
            var b=ByteBuffer.wrap(Files.readAllBytes(path)).order(ByteOrder.LITTLE_ENDIAN);
            check(b.getInt()==0x31564d52,"policy magic");int version=b.getInt();check(version==1||version==2,"policy version");
            check(b.getInt()==inputs&&b.getInt()==outputs,"policy shape");int layers=b.getInt();check(layers>0&&layers<=b.remaining()/8,"policy layers");if(version==2)b.getFloat();
            b.position(Math.addExact(b.position(),inputs*8));int previous=inputs;
            for(int i=0;i<layers;i++) {
                int width=b.getInt(),height=b.getInt();check(width==previous&&height>0,"policy layer shape");
                long bytes=((long)width*height+height)*4;check(bytes<=b.remaining(),"truncated policy");b.position(b.position()+(int)bytes);previous=height;
            }
            check(previous==outputs&&!b.hasRemaining(),"policy trailing bytes/output shape");
        }catch(RuntimeException error){throw new IllegalArgumentException("schema: controller invalid policy "+path.getFileName(),error);}
    }
}
