package dev.mujobots.controller.g1;

/** No ONNX types cross this boundary; implementation is resolved only on inference. */
public final class G1Inference {
    public interface Sonic {float[] encode(float[] observation);float[] decode(float[] observation);}
    public interface Amp {float[] targets(float[] observation);}
    private G1Inference() {}
    private static Object load(String type,String factory,Class<?>[] types,Object... args) {
        // Unit-test assets use this factory without Fabric; in game the owning entity
        // is created only after pack discovery and the friendly runtime check.
        try{return Class.forName("dev.mujobots.controller.g1."+type).getMethod(factory,types).invoke(null,args);}
        catch(ReflectiveOperationException error){throw new IllegalStateException("G1 inference runtime unavailable. On Windows install Microsoft Visual C++ 2015-2022 x64 Redistributable.",error);}
    }
    public static Sonic sonic(){return sonic(G1Pack.instance());}
    public static Sonic sonic(G1Pack pack){return (Sonic)load("G1SonicModel","instance",new Class<?>[]{G1Pack.class},pack);}
    public static Amp amp(java.nio.file.Path path){return (Amp)load("G1AmpModel","load",new Class<?>[]{java.nio.file.Path.class},path);}
}
