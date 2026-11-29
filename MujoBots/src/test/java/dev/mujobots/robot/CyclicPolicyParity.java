package dev.mujobots.robot;

import ai.onnxruntime.*;
import com.google.gson.*;
import dev.mujobots.api.BallSkill;
import dev.mujobots.controller.policy.*;
import java.nio.FloatBuffer;
import java.nio.file.*;
import java.util.*;

/** Independent JVM replay of complete recorded 2 ms native-state sequences. */
public final class CyclicPolicyParity {
    private static double[] values(JsonElement value){return value.getAsJsonArray().asList().stream().mapToDouble(JsonElement::getAsDouble).toArray();}
    private static double difference(double[] a,double[] b) {
        if(a.length!=b.length)throw new IllegalArgumentException("Parity shape mismatch");
        double max=0;for(int i=0;i<a.length;i++){if(!Double.isFinite(a[i])||!Double.isFinite(b[i]))throw new IllegalArgumentException("Non-finite parity element");max=Math.max(max,Math.abs(a[i]-b[i]));}return max;
    }
    private static double[] doubles(float[] value){double[] result=new double[value.length];for(int i=0;i<value.length;i++)result[i]=value[i];return result;}
    private static void update(Map<String,Double> errors,String key,double value){errors.put(key,Math.max(errors.getOrDefault(key,0.),value));}
    private static PolicyInference inference(OrtEnvironment environment,OrtSession session,JsonObject network) {
        String input=PolicySpec.text(network,"input"),output=PolicySpec.text(network,"output");
        long[] shape=CyclicSpec.shape(network,"input_shape");
        return observation->{
            try(var tensor=OnnxTensor.createTensor(environment,FloatBuffer.wrap(observation),shape);var result=session.run(Map.of(input,tensor),Set.of(output))) {
                var buffer=((OnnxTensor)result.get(output).orElseThrow()).getFloatBuffer();float[] values=new float[buffer.remaining()];buffer.get(values);return values;
            }catch(OrtException error){throw new IllegalStateException(error);}
        };
    }
    public static void main(String[] args)throws Exception {
        var fixture=JsonParser.parseString(Files.readString(Path.of(args[0]))).getAsJsonObject();
        Path root=Path.of(PolicySpec.text(fixture,"root"));var spec=new PolicySpec(fixture.getAsJsonObject("spec"));
        var environment=OrtEnvironment.getEnvironment("Cyclic policy parity");
        try(var options=new OrtSession.SessionOptions()) {
            options.setInterOpNumThreads(1);options.setIntraOpNumThreads(1);
            byte[] walkBytes=Files.readAllBytes(root.resolve(PolicySpec.text(spec.network,"file"))),ballBytes=Files.readAllBytes(root.resolve(PolicySpec.text(spec.ballNetwork(),"file")));
            OnnxSignature.validate(walkBytes,spec);OnnxSignature.validate(ballBytes,spec,spec.ballNetwork());
            try(var walkSession=environment.createSession(walkBytes,options);var ballSession=environment.createSession(ballBytes,options)) {
                var errors=new LinkedHashMap<String,Double>();int walkCount=0,ballCount=0,nativeCount=0;
                for(var episodeValue:fixture.getAsJsonArray("episodes")) {
                    var episode=episodeValue.getAsJsonObject();var motion=new CyclicPolicy(spec);motion.trace(true);
                    motion.initialize(inference(environment,walkSession,spec.network),inference(environment,ballSession,spec.ballNetwork()));
                    var frames=episode.getAsJsonArray("frames");int frameIndex=0,nativeIndex=0;boolean requested=false;
                    for(var nativeValue:episode.getAsJsonArray("native")) {
                        var sample=nativeValue.getAsJsonObject();double[] rootState=values(sample.get("root")),ball=values(sample.get("ball"));
                        motion.walk(values(sample.get("command")));motion.supportDifference(sample.get("sole_height_difference").getAsDouble());
                        if(ball[7]!=0&&!requested){motion.begin(new BallSkill.Handoff(motion.countdown(),motion.targets()));requested=true;}
                        else if(ball[7]==0&&requested){motion.stop();requested=false;}
                        motion.ballKinematics(ball[2],ball[3],0,0);motion.command(ball[0],ball[1],ball[6]!=0,ball[4],ball[5],0);
                        long prior=motion.totalPolicySteps();
                        motion.substep(values(sample.get("q")),values(sample.get("dq")),Arrays.copyOfRange(rootState,3,7),Arrays.copyOfRange(rootState,10,13));nativeCount++;
                        if(motion.totalPolicySteps()!=prior) {
                            var expected=frames.get(frameIndex++).getAsJsonObject();
                            if(expected.get("step").getAsInt()!=nativeIndex)throw new IllegalStateException("Inference boundary shifted");
                            update(errors,"observation",difference(doubles(motion.lastObservation()),values(expected.get("observation"))));
                            update(errors,"action",difference(doubles(motion.lastOutput()),values(expected.get("action"))));
                            update(errors,"targets",difference(motion.targets(),values(expected.get("targets"))));
                            var snapshot=expected.getAsJsonObject("phase");var actual=motion.lastCheckpoint();
                            update(errors,"velocity_filter",difference(doubles((float[])actual.get("filtered_velocity")),values(snapshot.get("filtered_velocity"))));
                            update(errors,"phase",Math.abs(((Number)actual.get("phase")).doubleValue()-snapshot.get("phase").getAsDouble()));
                            if(expected.get("kicking").getAsBoolean()!=motion.kicking())throw new IllegalStateException("Model selection mismatch");
                            if(motion.kicking())ballCount++;else walkCount++;
                        }
                        nativeIndex++;
                    }
                    if(frameIndex!=frames.size())throw new IllegalStateException("Unconsumed recorded inferences");
                }
                var report=new LinkedHashMap<String,Object>();report.put("robot",spec.id);report.put("native_states",nativeCount);report.put("walk_states",walkCount);report.put("kick_states",ballCount);report.put("tolerance",1e-5);report.put("max_abs_error",errors);
                boolean passed=walkCount>=200&&ballCount>=200&&errors.values().stream().allMatch(e->e<=1e-5);
                report.put("passed",passed);String json=new GsonBuilder().setPrettyPrinting().create().toJson(report)+"\n";
                Files.writeString(Path.of(args[1]),json);System.out.print(json);if(!passed)System.exit(1);
            }
        }
    }
}
