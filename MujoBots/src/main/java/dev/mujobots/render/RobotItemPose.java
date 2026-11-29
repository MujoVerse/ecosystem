package dev.mujobots.render;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mujobots.api.RobotDefinition;
import dev.mujobots.controller.policy.PolicyPack;
import dev.mujobots.pack.PackValidator;
import dev.mujobots.pack.RobotPacks;
import dev.mujocraft.api.RobotModel;
import dev.mujocraft.physics.Frames;
import dev.mujocraft.physics.NativePhysicsWorld;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

/** One static forward-kinematics query, without entities, simulation steps or inference. */
public record RobotItemPose(List<String> bodies, PoseTimeline.Sample sample) {
    public RobotItemPose { bodies=List.copyOf(bodies); }

    public static RobotItemPose load(RobotDefinition definition) throws IOException {
        if(definition.kind().equals("policy")){
            var pack=new PolicyPack(definition);
            return solve(pack.previewModelPath(),pack.spec.rootBody,List.of(pack.spec.bodies),pack.spec.joints,pack.spec.defaults);
        }
        if(!definition.kind().equals("builtin:t2")&&!definition.kind().equals("builtin:g1"))
            throw new IllegalArgumentException("No inventory pose metadata for "+definition.kind());
        String root="assets/mujobots/"+definition.root();
        var joints=definition.data().getAsJsonObject("joints");
        var profile=json(root+joints.get("profile").getAsString());
        var manifest=json(root+definition.parameters().get("manifest").getAsString());
        var bodies=strings(profile,joints.get("bodies").getAsString());
        String[] names=strings(profile,joints.get("names").getAsString()).toArray(String[]::new);
        double[] defaults=profile.getAsJsonArray(joints.get("defaults").getAsString()).asList().stream().mapToDouble(e->e.getAsDouble()).toArray();
        String version=manifest.get("sourceModelSha256").getAsString();
        Path directory=FabricLoader.getInstance().getGameDir().resolve(".mujobots/item-models/"+definition.id()+"-"+version);
        for(var entry:manifest.getAsJsonArray("modelFiles")){
            String name=PackValidator.path(entry.getAsString());
            Path target=directory.resolve(name);
            Files.createDirectories(target.getParent());
            try(var input=RobotPacks.resource(root+name)){
                if(input==null)throw new IOException("Missing item model "+name);
                byte[] bytes=input.readAllBytes();
                if(!Files.isRegularFile(target)||!Arrays.equals(bytes,Files.readAllBytes(target)))Files.write(target,bytes);
            }
        }
        return solve(directory.resolve(PackValidator.path(definition.data().get("mjcf").getAsString())),
            bodies.getFirst(),bodies,names,defaults);
    }

    public static RobotItemPose solve(Path mjcf,String root,List<String> bodies,String[] joints,double[] defaults){
        var model=new RobotModel("item_",mjcf,root);
        try(var nativeWorld=new NativePhysicsWorld()){
            nativeWorld.rebuild("<mujoco><worldbody/></mujoco>",new RobotModel[]{model});
            nativeWorld.jointPositions(Arrays.stream(joints).map(model::qualified).toArray(String[]::new),defaults);
            double[] poses=nativeWorld.bodyPoses(bodies.stream().map(model::qualified).toArray(String[]::new));
            float[] links=new float[poses.length];
            for(int i=0;i<poses.length;i+=7){
                double[] p=Frames.toMinecraft(poses[i],poses[i+1],poses[i+2]);
                double[] q=Frames.quaternionToMinecraft(poses[i+3],poses[i+4],poses[i+5],poses[i+6]);
                for(int j=0;j<3;j++)links[i+j]=(float)p[j];
                for(int j=0;j<4;j++)links[i+3+j]=(float)q[j];
            }
            return new RobotItemPose(bodies,new PoseTimeline.Sample(0,0,0,0,0,0,0,links));
        }
    }
    private static JsonObject json(String path) throws IOException {
        try(var input=RobotPacks.resource(path)){
            if(input==null)throw new IOException("Missing item metadata "+path);
            return JsonParser.parseReader(new InputStreamReader(input,StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }
    private static List<String> strings(JsonObject json,String key){
        return json.getAsJsonArray(key).asList().stream().map(e->e.getAsString()).toList();
    }
}
