package dev.mujobots.controller.g1;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import java.io.IOException;
import java.nio.FloatBuffer;
import java.util.Map;

/** The unchanged released ONNX graphs; sessions shared by server-controlled G1s. */
public final class G1SonicModel implements G1Inference.Sonic {
    private static final Map<String,G1SonicModel> MODELS=new java.util.LinkedHashMap<>();
    private final OrtEnvironment environment;
    private final OrtSession encoder,decoder;
    private G1SonicModel(G1Pack pack) {
        try (var options=new OrtSession.SessionOptions()) {
            environment=OrtEnvironment.getEnvironment("MujoBots G1 SONIC");
            options.setIntraOpNumThreads(2);options.setInterOpNumThreads(1);
            try(var input=pack.resource(pack.parameters.get("encoder").getAsString())){encoder=environment.createSession(input.readAllBytes(),options);}
            try(var input=pack.resource(pack.parameters.get("decoder").getAsString())){decoder=environment.createSession(input.readAllBytes(),options);}
        } catch(IOException|OrtException error){throw new IllegalStateException("Cannot load G1 SONIC",error);}
    }
    public static synchronized G1SonicModel instance(G1Pack pack){return MODELS.computeIfAbsent(pack.resourceRoot,key->new G1SonicModel(pack));}
    private float[] infer(OrtSession session,float[] observation) {
        try(var tensor=OnnxTensor.createTensor(environment,FloatBuffer.wrap(observation),new long[]{1,observation.length});
            var result=session.run(Map.of("obs_dict",tensor))) {
            return ((float[][])result.get(0).getValue())[0].clone();
        }catch(OrtException error){throw new IllegalStateException("G1 SONIC inference failed",error);}
    }
    public float[] encode(float[] observation){return infer(encoder,observation);}
    public float[] decode(float[] observation){return infer(decoder,observation);}
}
