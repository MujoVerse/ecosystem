package dev.mujobots.controller.g1;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

/** Cross-language parity with actual released ONNX outputs and the verified Python gatherer. */
final class G1SonicParityTest {
    @org.junit.jupiter.api.BeforeAll
    static void requireInstalledPackAssets() {
        org.junit.jupiter.api.Assumptions.assumeTrue(G1SonicParityTest.class.getClassLoader().getResource("assets/mujobots/robots/g1/policies/model_encoder.onnx") != null, "Required robot pack assets are not installed");
    }

    @Test void originalEncoderDecoderAndHistoryMatchPython() throws Exception {
        var input=getClass().getClassLoader().getResourceAsStream("g1-sonic-reference.json");
        assertNotNull(input,"Generate the reference using the pinned Python SONIC adapter");
        JsonArray records;
        try(var reader=new InputStreamReader(input,StandardCharsets.UTF_8)){records=JsonParser.parseReader(reader).getAsJsonArray();}
        G1SonicController controller=new G1SonicController(G1Pack.instance());
        for(var item:records) {
            JsonObject r=item.getAsJsonObject();
            controller.infer(array(r,"q"),array(r,"dq"),array(r,"quaternion"),array(r,"gyro"),matrix(r,"future"),matrix(r,"velocity"));
            assertClose(array(r,"encoder"),controller.lastEncoderObservation(),2e-6,"encoder input step "+r.get("step"));
            assertClose(array(r,"decoder"),controller.lastDecoderObservation(),1e-5,"decoder input step "+r.get("step"));
            double[] expected=array(r,"target"),actual=controller.targets();
            for(int i=0;i<29;i++)assertEquals(expected[i],actual[i],2e-5,"joint "+i+" step "+r.get("step"));
        }
        var saved=controller.save();G1SonicController restored=new G1SonicController(G1Pack.instance());restored.restore(saved);
        assertEquals(saved,restored.save(),"History/actions/controller schedule must round-trip exactly");
    }
    private static double[] array(JsonObject r,String name){return r.getAsJsonArray(name).asList().stream().mapToDouble(value -> value.getAsDouble()).toArray();}
    private static double[][] matrix(JsonObject r,String name){return r.getAsJsonArray(name).asList().stream().map(value -> value.getAsJsonArray().asList().stream().mapToDouble(v -> v.getAsDouble()).toArray()).toArray(double[][]::new);}
    private static void assertClose(double[] expected,float[] actual,double tolerance,String label){assertEquals(expected.length,actual.length,label);for(int i=0;i<actual.length;i++)assertEquals(expected[i],actual[i],tolerance,label+" index "+i);}
}
