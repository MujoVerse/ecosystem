package dev.mujobots.controller.g1;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import java.nio.FloatBuffer;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** A shared stateless actor; graph includes source observation/action normalizers. */
public final class G1AmpModel implements G1Inference.Amp {
    private static final Map<Path,G1AmpModel> MODELS=new ConcurrentHashMap<>();
    private final OrtEnvironment environment=OrtEnvironment.getEnvironment("MujoBots G1 AMP");
    private final OrtSession actor;

    private G1AmpModel(Path path) {
        try(var options=new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(2);options.setInterOpNumThreads(1);
            actor=environment.createSession(path.toString(),options);
        }catch(OrtException error){throw new IllegalStateException("Cannot load G1 AMP actor "+path,error);}
    }
    public static G1AmpModel load(Path path){return MODELS.computeIfAbsent(path.toAbsolutePath().normalize(),G1AmpModel::new);}
    public float[] targets(float[] observation) {
        long phaseStart=dev.mujocraft.physics.PhysicsTimings.start();
        try {
        try(var input=OnnxTensor.createTensor(environment,FloatBuffer.wrap(observation),new long[]{1,246});
            var result=actor.run(Map.of("observation",input),Set.of("joint_targets"))) {
            return ((float[][])result.get(0).getValue())[0].clone();
        }catch(OrtException error){throw new IllegalStateException("G1 AMP inference failed",error);}
    
        } finally { dev.mujocraft.physics.PhysicsTimings.finish(dev.mujocraft.physics.PhysicsTimings.INFERENCE,phaseStart); }
    }
}
