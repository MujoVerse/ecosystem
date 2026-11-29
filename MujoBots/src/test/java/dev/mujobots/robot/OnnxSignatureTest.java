package dev.mujobots.robot;

import com.google.gson.*;
import dev.mujobots.controller.policy.*;
import org.junit.jupiter.api.Test;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

class OnnxSignatureTest {
    private PolicySpec spec()throws Exception {
        try(var input=getClass().getResourceAsStream("/policy-spec.json")) {
            return new PolicySpec(JsonParser.parseString(new String(input.readAllBytes(),StandardCharsets.UTF_8)).getAsJsonObject());
        }
    }
    private static byte[] cat(byte[]... values) {
        var output=new ByteArrayOutputStream();for(byte[] value:values)output.writeBytes(value);return output.toByteArray();
    }
    private static byte[] varint(long value) {
        var output=new ByteArrayOutputStream();
        do{int b=(int)(value&127);value>>>=7;output.write(value==0?b:b|128);}while(value!=0);
        return output.toByteArray();
    }
    private static byte[] scalar(int field,long value){return cat(varint(field<<3),varint(value));}
    private static byte[] message(int field,byte[] value){return cat(varint(field<<3|2),varint(value.length),value);}
    private static byte[] tensor(String name,int width,int dtype) {
        var shape=cat(message(1,scalar(1,1)),message(1,scalar(1,width)));
        return cat(message(1,name.getBytes(StandardCharsets.UTF_8)),message(2,message(1,cat(scalar(1,dtype),message(2,shape)))));
    }
    private static byte[] model(String input,String output,int inputs,int outputs,int inputType,int outputType) {
        return message(7,cat(message(11,tensor(input,inputs,inputType)),message(12,tensor(output,outputs,outputType))));
    }
    @Test void validSignatureNeedsNoRuntime()throws Exception {OnnxSignature.validate(model("obs","actions",36,2,1,1),spec());}
    @Test void namesShapesAndDtypesAreChecked()throws Exception {
        var spec=spec();
        for(byte[] bytes:new byte[][] {
            model("wrong","actions",36,2,1,1),model("obs","wrong",36,2,1,1),
            model("obs","actions",35,2,1,1),model("obs","actions",36,3,1,1),
            model("obs","actions",36,2,11,1),model("obs","actions",36,2,1,11)
        })assertThrows(IllegalArgumentException.class,()->OnnxSignature.validate(bytes,spec));
    }
    @Test void malformedGraphIsRejected()throws Exception {
        var spec=spec();assertThrows(IllegalArgumentException.class,()->OnnxSignature.validate(new byte[]{58,127},spec));
    }
}
