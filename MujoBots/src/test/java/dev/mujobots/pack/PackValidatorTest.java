package dev.mujobots.pack;

import com.google.gson.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import static org.junit.jupiter.api.Assertions.*;

/** Both implementations consume the exact same small valid pack fixture. */
class PackValidatorTest {
    @TempDir Path root;
    private static final String POINTER="assets/mujobots/packs/demo.json";
    @BeforeEach void copyFixture()throws Exception {
        Path source=Path.of(getClass().getResource("/valid-pack/fabric.mod.json").toURI()).getParent();
        try(var files=Files.walk(source)){
            for(Path file:files.toList())if(Files.isRegularFile(file)){Path target=root.resolve(source.relativize(file));Files.createDirectories(target.getParent());Files.copy(file,target);}
        }
    }
    private PackValidator.Validated validate()throws Exception{return PackValidator.validate(root,POINTER,Set.of(),Set.of());}
    private void edit(String path,Consumer<JsonObject> mutation)throws Exception {
        Path file=root.resolve(path);JsonObject m=JsonParser.parseString(Files.readString(file)).getAsJsonObject();mutation.accept(m);Files.writeString(file,m.toString());
    }
    private void rejects(String rule)throws Exception {var error=assertThrows(Exception.class,this::validate);assertTrue(error.toString().contains(rule),error.toString());}
    @Test void validPack()throws Exception {assertEquals("demo",validate().id());assertEquals(1,validate().exhibits().size());}
    @Test void wrongFormat()throws Exception {edit(POINTER,m->m.addProperty("format",2));rejects("schema");}
    @Test void badFabricMetadata()throws Exception {edit("fabric.mod.json",m->m.remove("depends"));rejects("schema");}
    @Test void unmatchedFile()throws Exception {Files.writeString(root.resolve("assets/mujobots/uncovered"),"x");edit(POINTER,m->m.getAsJsonArray("files").get(0).getAsJsonObject().addProperty("glob","exhibits/**"));rejects("coverage");}
    @Test void doubleCoverage()throws Exception {edit(POINTER,m->m.getAsJsonArray("files").add(m.getAsJsonArray("files").get(0).deepCopy()));rejects("coverage");}
    @Test void missingNotice()throws Exception {Files.delete(root.resolve("assets/mujobots/exhibits/demo_bot/LICENSE"));rejects("licence");}
    @Test void missingPackLicense()throws Exception {Files.delete(root.resolve("LICENSE"));rejects("licence");}
    @Test void duplicateWithinPack()throws Exception {edit(POINTER,m->m.getAsJsonArray("exhibits").add(m.getAsJsonArray("exhibits").get(0).deepCopy()));rejects("uniqueness");}
    @Test void duplicateInstalledRobot(){assertThrows(IllegalArgumentException.class,()->PackValidator.validate(root,POINTER,Set.of("demo_bot"),Set.of()));}
    @Test void duplicateInstalledPack(){assertThrows(IllegalArgumentException.class,()->PackValidator.validate(root,POINTER,Set.of(),Set.of("demo")));}
    @Test void policyUsesLiveRobotSchema()throws Exception {
        Files.createDirectories(root.resolve("assets/mujobots/robots/b1"));
        Files.writeString(root.resolve("assets/mujobots/robots/b1/robot.json"),"{}");
        edit(POINTER,m->{m.getAsJsonArray("exhibits").remove(0);JsonObject e=new JsonObject();e.addProperty("id","b1");e.addProperty("kind","policy");e.addProperty("root","robots/b1/");m.getAsJsonArray("robots").add(e);});
        rejects("schema");
    }
    @Test void unsafeNotice()throws Exception {edit(POINTER,m->m.getAsJsonArray("files").get(0).getAsJsonObject().addProperty("notice","../LICENSE"));rejects("schema");}
    @Test void corruptMesh()throws Exception {Files.write(root.resolve("assets/mujobots/exhibits/demo_bot/mesh.rvmesh"),new byte[16]);rejects("exhibit");}
    @Test void corruptClip()throws Exception {Files.write(root.resolve("assets/mujobots/exhibits/demo_bot/pose.rmr"),new byte[20]);rejects("exhibit");}
    @Test void missingClipLabel()throws Exception {edit("assets/mujobots/exhibits/demo_bot/robot.json",m->m.getAsJsonObject("clips").getAsJsonObject("pose").remove("label"));rejects("schema");}
    @Test void missingYear()throws Exception {edit("assets/mujobots/exhibits/demo_bot/robot.json",m->m.remove("year"));rejects("exhibit");}
    @Test void incompleteBuiltin()throws Exception {
        Files.createDirectories(root.resolve("assets/mujobots/robots/t2"));Files.writeString(root.resolve("assets/mujobots/robots/t2/LICENSE"),"MIT");
        edit(POINTER,m->{m.add("exhibits",new JsonArray());JsonObject e=new JsonObject();e.addProperty("id","t2");e.addProperty("kind","builtin:t2");e.addProperty("root","robots/t2/");m.getAsJsonArray("robots").add(e);});
        rejects("robot.json");
        Files.writeString(root.resolve("assets/mujobots/robots/t2/robot.json"),"{}");rejects("schema");
    }
    @Test void numericStringHeightRejected()throws Exception {edit("assets/mujobots/exhibits/demo_bot/robot.json",m->m.addProperty("heightMetres","1.0"));rejects("exhibit");}
    private void liveRobotWithoutVisual()throws Exception {
        Path live=root.resolve("assets/mujobots/robots/fixture");Files.createDirectories(live);
        Files.writeString(live.resolve("model.xml"),"<mujoco/>");
        Files.writeString(live.resolve("robot.json"),"""
            {"format":"mujobots-robot","version":1,"id":"fixture","kind":"fixture:kind",
             "mjcf":"model.xml","category":"humanoid","name":{"en":"Fixture"},"width":1,"height":1,
             "capabilities":{"walk":[-1,1,1,1],"head":[0,0,0,0],"shotSpeed":[1,1],"recovery":false,"dribble":false}}
            """);
        edit(POINTER,m->{m.add("exhibits",new JsonArray());m.add("robots",JsonParser.parseString("""
            [{"id":"fixture","kind":"fixture:kind","root":"robots/fixture/"}]
            """));});
    }
    @Test void liveRobotRequiresVisualData()throws Exception {
        liveRobotWithoutVisual();rejects("live robot fixture requires visual data");
    }
    @Test void nullVisualIsRejectedClearly()throws Exception {
        liveRobotWithoutVisual();
        edit("assets/mujobots/robots/fixture/robot.json",r->r.add("visual",JsonNull.INSTANCE));
        rejects("live robot fixture requires visual data");
    }
    private void liveRobotWithVisual()throws Exception {
        liveRobotWithoutVisual();
        edit("assets/mujobots/robots/fixture/robot.json",r->{
            r.add("visual",JsonParser.parseString("{\"file\":\"visuals.json\"}"));
            r.add("joints",JsonParser.parseString("{\"profile\":\"profile.json\",\"names\":\"joints\"}"));
            r.add("parameters",new JsonObject());
        });
        Files.writeString(root.resolve("assets/mujobots/robots/fixture/profile.json"),"{\"joints\":[]}");
    }
    @Test void visualMaterialsMustBeObject()throws Exception {
        liveRobotWithVisual();
        for(String value:List.of("\"Original MJCF RGBA\"","null","[]","42","false")) {
            Files.writeString(root.resolve("assets/mujobots/robots/fixture/visuals.json"),"{\"materials\":"+value+"}");
            rejects("visual materials must be an object");
        }
    }
    @Test void visualMaterialsMayBeAbsentOrObject()throws Exception {
        liveRobotWithVisual();
        for(String value:List.of("{}","{\"materials\":{}}","{\"materials\":{\"metal\":{\"color\":[1,1,1,1],\"metallic\":0.1,\"smoothness\":0.3}}}")) {
            Files.writeString(root.resolve("assets/mujobots/robots/fixture/visuals.json"),value);
            assertEquals("demo",validate().id());
        }
    }
    @Test void globContract(){assertTrue(PackValidator.matches("robots/t2/model/x.xml","robots/t2/**"));assertFalse(PackValidator.matches("robots/t2/model/x.xml","robots/t2/*"));}
}
