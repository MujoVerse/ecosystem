package dev.mujobots.api;

import com.google.gson.*;
import dev.mujobots.pack.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Source inventory, including which adapted actor is bound to the selected profile. */
public final class FootballModels {
    public record Candidate(String resource,String sha256,String sourceImage,String source,
                            String status,boolean runtimeEnabled) {}
    private FootballModels() {}
    public static List<Candidate> candidates(RobotDefinition definition) {
        var result=new ArrayList<Candidate>();
        if(!definition.data().has("supplements"))return List.of();
        String root="assets/mujobots/"+definition.root();
        Set<String> enabled=new HashSet<>();
        boolean t1=definition.string("football_provider","default").equals("booster_official_t1")
            &&new dev.mujobots.controller.policy.T1FootballProvider().supports(definition);
        if(t1||(definition.string("football_provider","default").equals("booster_official_k1")
                &&new dev.mujobots.controller.policy.K1FootballProvider().supports(definition))) {
            var declaration=definition.data().getAsJsonObject("official_football");
            try(var input=RobotPacks.resource(root+PackValidator.path(declaration.get("profile").getAsString()))) {
                if(input==null)throw new IllegalStateException("Missing accepted football profile");
                byte[] bytes=input.readAllBytes();
                if(!dev.mujobots.controller.policy.BoosterRecoveryPolicy.sha256(bytes).equals(declaration.get("sha256").getAsString()))
                    throw new IllegalStateException("Changed accepted football profile");
                var profile=JsonParser.parseString(new String(bytes,StandardCharsets.UTF_8)).getAsJsonObject();
                for(var item:profile.getAsJsonArray("models")) {
                    var actor=item.getAsJsonObject();
                    if(t1||actor.get("index").getAsInt()==0)enabled.add("/opt/booster/Gait/"+actor.get("source").getAsString()+"#"+actor.get("source_sha256").getAsString());
                }
            }catch(IOException error){throw new IllegalStateException(error);}
        }
        for(var value:definition.data().getAsJsonArray("supplements")) {
            String pointer=PackValidator.path(value.getAsString());
            try(var input=RobotPacks.resource(root+pointer)) {
                if(input==null)throw new IllegalStateException("Missing accepted supplement catalog "+pointer);
                var catalog=JsonParser.parseReader(new InputStreamReader(input,StandardCharsets.UTF_8)).getAsJsonObject();
                if(catalog.get("runtime_enabled").getAsBoolean())throw new IllegalStateException("Candidate catalog cannot enable football");
                String base=pointer.substring(0,pointer.lastIndexOf('/')+1);
                for(var item:catalog.getAsJsonArray("files")) {
                    var file=item.getAsJsonObject();
                    if(!file.get("kind").getAsString().equals("ball-model"))continue;
                    boolean active=enabled.contains(file.get("source").getAsString()+"#"+file.get("sha256").getAsString());
                    result.add(new Candidate(base+PackValidator.path(file.get("file").getAsString()),
                        file.get("sha256").getAsString(),catalog.get("source_image").getAsString(),
                        file.get("source").getAsString(),active?"adapted-close-range":"candidate-data-only",active));
                }
            }catch(IOException error){throw new IllegalStateException("Cannot read accepted football candidates",error);}
        }
        return List.copyOf(result);
    }
}
