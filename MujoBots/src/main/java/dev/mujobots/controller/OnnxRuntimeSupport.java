package dev.mujobots.controller;

/** Lazy native-runtime admission shared by G1 and data-driven policies. */
public final class OnnxRuntimeSupport {
    private static boolean checked;
    private static String failure;
    private OnnxRuntimeSupport() {}
    public static synchronized String failure() {
        if(!checked) {
            checked=true;
            failure=diagnose(OnnxRuntimeSupport.class.getClassLoader(),System.getProperty("os.name"),System.getProperty("os.arch"));
            if(failure!=null)dev.mujobots.MujoBots.LOGGER.error(failure);
        }
        return failure;
    }
    static String diagnose(ClassLoader loader,String os,String arch) {
        String platform=os.toLowerCase(java.util.Locale.ROOT),cpu=arch.toLowerCase(java.util.Locale.ROOT);
        String nativePlatform=(platform.contains("mac")?"osx":platform.contains("win")?"win":"linux")+"-"
            +(cpu.equals("arm64")||cpu.equals("aarch64")?"aarch64":cpu.equals("amd64")||cpu.equals("x86_64")?"x64":cpu);
        if(loader.getResource("ai/onnxruntime/OrtEnvironment.class")==null)
            return "ONNX Runtime library mod missing. Install the MujoBots ONNX Runtime library mod.";
        if(!java.util.Set.of("linux-x64","osx-aarch64","win-x64").contains(nativePlatform))
            return "ONNX Runtime library mod is installed, but has no native for "+nativePlatform
                +". Supported platforms: linux-x64, osx-aarch64, win-x64.";
        try {Class.forName("ai.onnxruntime.OrtEnvironment",true,loader).getMethod("getEnvironment").invoke(null);return null;}
        catch(ReflectiveOperationException|LinkageError error) {
            return "ONNX Runtime library mod is installed, but its "+nativePlatform+" native failed to load. "
                +(platform.contains("win")?"Install Microsoft Visual C++ 2015-2022 x64 Redistributable. ":"")+error;
        }
    }
}
