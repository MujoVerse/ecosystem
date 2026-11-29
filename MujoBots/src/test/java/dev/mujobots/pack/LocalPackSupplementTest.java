package dev.mujobots.pack;

import com.google.gson.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Set;
import java.util.zip.ZipFile;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.junit.jupiter.api.Assertions.*;

class LocalPackSupplementTest {
    @TempDir Path directory;
    private JsonObject robot,catalog;
    private Path payload,index;
    private void fixture()throws Exception {
        var root=directory.resolve("assets/mujobots/robots/example/supplements/booster");
        Files.createDirectories(root);payload=root.resolve("model.pt");Files.writeString(payload,"opaque candidate");
        catalog=JsonParser.parseString("""
            {"format":"mujobots-local-supplement","version":1,"robot_id":"example",
             "status":"candidate-data-only","runtime_enabled":false,
             "source_image":"sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
             "files":[{"file":"model.pt","kind":"recovery-model",
               "source":"/opt/booster/Gait/lib/K1/k1_fdr.pt","bytes":16,"sha256":""}]}
            """).getAsJsonObject();
        catalog.getAsJsonArray("files").get(0).getAsJsonObject().addProperty("sha256",
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(payload))));
        index=root.resolve("catalog.json");write();
        robot=JsonParser.parseString("{\"supplements\":[\"supplements/booster/catalog.json\"]}").getAsJsonObject();
    }
    private void write()throws Exception {Files.writeString(index,catalog.toString());}
    private void validate()throws Exception {
        LocalPackSupplement.validate(directory,"assets/mujobots/robots/example/","example",robot);
    }
    @Test void ordinaryPackNeedsNoSupplement()throws Exception {
        LocalPackSupplement.validate(directory,"assets/mujobots/robots/example/","example",new JsonObject());
    }
    @Test void validDataDoesNotEnableCapabilities()throws Exception {fixture();validate();assertFalse(catalog.get("runtime_enabled").getAsBoolean());}
    @Test void alteredPayloadIsRejected()throws Exception {fixture();Files.writeString(payload,"altered contents");assertThrows(IllegalArgumentException.class,this::validate);}
    @Test void candidateCannotBeEnabledByMetadata()throws Exception {
        fixture();catalog.addProperty("runtime_enabled",true);write();assertThrows(IllegalArgumentException.class,this::validate);
    }
    @Test void wrongIdentityIsRejected()throws Exception {
        fixture();catalog.addProperty("robot_id","other");write();assertThrows(IllegalArgumentException.class,this::validate);
    }
    @Test void duplicatePointersAreRejected()throws Exception {
        fixture();robot.getAsJsonArray("supplements").add("supplements/booster/catalog.json");
        assertThrows(IllegalArgumentException.class,this::validate);
    }
    @Test void pathTraversalIsRejected()throws Exception {
        fixture();catalog.getAsJsonArray("files").get(0).getAsJsonObject().addProperty("file","../model.pt");
        write();assertThrows(IllegalArgumentException.class,this::validate);
    }
    @Test void actualLocalBuildsPassRuntimeValidationWhenProvided()throws Exception {
        String input=System.getenv("MUJOBOTS_LOCAL_PACK_DIR");
        assumeTrue(input!=null,"Optional local image assets are not a source-test dependency");
        for(String id:new String[]{"k1","t1","t2"}) {
            Path jar=Path.of(input).resolve("mujobots-"+id+"-0.5.0-booster-local.jar");
            Path extracted=directory.resolve(id);Files.createDirectories(extracted);
            try(var zip=new ZipFile(jar.toFile())) {
                for(var entry:zip.stream().toList()) {
                    Path target=extracted.resolve(entry.getName()).normalize();
                    assertTrue(target.startsWith(extracted));
                    if(entry.isDirectory()){Files.createDirectories(target);continue;}
                    Files.createDirectories(target.getParent());
                    try(var stream=zip.getInputStream(entry)){Files.copy(stream,target);}
                }
            }
            var validated=PackValidator.validate(extracted,"assets/mujobots/packs/"+id+".json",Set.of(),Set.of());
            assertEquals(id,validated.id());assertEquals(1,validated.robots().size());
            assertEquals(id.equals("t2")?"t2":"booster_"+id,validated.robots().getFirst().id());
        }
    }
}
