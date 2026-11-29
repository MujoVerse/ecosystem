package dev.mujobots.controller.policy;

import ai.onnxruntime.*;
import java.io.IOException;
import java.nio.FloatBuffer;
import java.util.*;

/** CPU-only shared immutable sessions; tensors/results have per-call ownership. */
public final class OnnxPolicyModel implements PolicyInference {
    private static final Map<String,OnnxPolicyModel> MODELS=new HashMap<>();
    private final OrtEnvironment environment;
    private final OrtSession session;
    private final String input,output;
    private final long[] shape;
    private OnnxPolicyModel(PolicyPack pack,boolean ball) {
        var network=ball?pack.spec.ballNetwork():pack.spec.network;
        input=PolicySpec.text(network,"input");output=PolicySpec.text(network,"output");
        shape=CyclicSpec.shape(network,"input_shape");
        environment=OrtEnvironment.getEnvironment("MujoBots policies");
        OrtSession created=null;
        try(var options=new OrtSession.SessionOptions();var file=pack.resource(PolicySpec.text(network,"file"))) {
            options.setIntraOpNumThreads(1);options.setInterOpNumThreads(1);
            byte[] bytes=file.readAllBytes();OnnxSignature.validate(bytes,pack.spec,network);
            created=environment.createSession(bytes,options);
            PolicySpec.check(created.getInputNames().equals(Set.of(input))&&created.getOutputNames().equals(Set.of(output)),"ONNX tensor names");
            PolicySpec.check(created.getInputInfo().get(input).getInfo() instanceof TensorInfo
                &&created.getOutputInfo().get(output).getInfo() instanceof TensorInfo,"ONNX requires tensor values");
            var info=(TensorInfo)created.getInputInfo().get(input).getInfo();
            PolicySpec.check(Arrays.equals(info.getShape(),shape)&&info.type==OnnxJavaType.FLOAT,"ONNX input shape/dtype");
            var result=(TensorInfo)created.getOutputInfo().get(output).getInfo();
            long[] outputShape=shape.length==1?new long[]{pack.spec.actionWidth()}:new long[]{1,pack.spec.actionWidth()};
            PolicySpec.check(Arrays.equals(result.getShape(),outputShape)&&result.type==OnnxJavaType.FLOAT,"ONNX output shape/dtype");
            session=created;
        }catch(IOException|OrtException|RuntimeException error) {
            if(created!=null)try{created.close();}catch(OrtException close){error.addSuppressed(close);}
            throw new IllegalStateException("Cannot load policy "+pack.spec.id,error);
        }
    }
    public static synchronized PolicyInference load(PolicyPack pack) {
        return load(pack,false);
    }
    public static synchronized PolicyInference load(PolicyPack pack,boolean ball) {
        return MODELS.computeIfAbsent(pack.root+":"+pack.contractId+(ball?":ball":":walk"),key->new OnnxPolicyModel(pack,ball));
    }
    @Override public float[] infer(float[] observation) {
        long start=dev.mujocraft.physics.PhysicsTimings.start();
        try(var tensor=OnnxTensor.createTensor(environment,FloatBuffer.wrap(observation),shape);
            var result=session.run(Map.of(input,tensor),Set.of(output))) {
            FloatBuffer values=((OnnxTensor)result.get(output).orElseThrow()).getFloatBuffer();
            float[] action=new float[values.remaining()];values.get(action);return action;
        }catch(OrtException error){throw new IllegalStateException("Policy inference failed",error);}
        finally{dev.mujocraft.physics.PhysicsTimings.finish(dev.mujocraft.physics.PhysicsTimings.INFERENCE,start);}
    }
}
