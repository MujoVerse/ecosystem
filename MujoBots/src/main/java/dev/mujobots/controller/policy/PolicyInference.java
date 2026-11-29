package dev.mujobots.controller.policy;

/** ONNX types are resolved only when a server first runs an installed policy. */
@FunctionalInterface
public interface PolicyInference {
    float[] infer(float[] observation);
    static PolicyInference load(PolicyPack pack) {
        return load(pack,false);
    }
    static PolicyInference load(PolicyPack pack,boolean ball) {
        try {
            return (PolicyInference)Class.forName("dev.mujobots.controller.policy.OnnxPolicyModel")
                .getMethod("load",PolicyPack.class,boolean.class).invoke(null,pack,ball);
        }catch(ReflectiveOperationException error){throw new IllegalStateException("Cannot load policy inference runtime",error);}
    }
}
