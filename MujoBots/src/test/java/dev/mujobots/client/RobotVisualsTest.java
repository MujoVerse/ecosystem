package dev.mujobots.client;

import com.google.gson.*;
import dev.mujobots.api.RobotDefinition;
import dev.mujobots.exhibit.ExhibitVisuals;
import dev.mujobots.pack.RobotPacks;
import net.minecraft.util.Identifier;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Real client Visuals and installed Fabric pack resources, without a game or GL context. */
class RobotVisualsTest {
    private static JsonObject json(InputStream input) throws IOException {
        assertNotNull(input,"Missing installed pack resource");
        try(input) {
            return JsonParser.parseReader(new InputStreamReader(input,StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }
    private static JsonObject resource(String name) {
        try {return json(RobotPacks.resource(name));}
        catch(IOException error){throw new UncheckedIOException(error);}
    }
    private static Map<String,RobotDefinition> installed() throws IOException {
        var robots=new LinkedHashMap<String,RobotDefinition>();
        var metadata=RobotVisualsTest.class.getClassLoader().getResources("fabric.mod.json");
        while(metadata.hasMoreElements()) {
            var mod=json(metadata.nextElement().openStream());
            if(!mod.has("custom")||!mod.getAsJsonObject("custom").has("mujobots:pack"))continue;
            var pack=resource(mod.getAsJsonObject("custom").get("mujobots:pack").getAsString());
            for(String kind:List.of("robots","exhibits"))for(var value:pack.getAsJsonArray(kind)) {
                var entry=value.getAsJsonObject();String id=entry.get("id").getAsString(),root=entry.get("root").getAsString();
                var definition=new RobotDefinition(id,entry.get("kind").getAsString(),pack.get("id").getAsString(),root,
                    resource("assets/mujobots/"+root+"robot.json"));
                assertNull(robots.put(id,definition),"Duplicate installed robot "+id);
            }
        }
        return robots;
    }
    @Test void defaultSelectionIncludesEveryPublicLiveRobotAndExhibits() throws Exception {
        Assumptions.assumeTrue(System.getProperty("mujobots.packs","all").equals("all"));
        var robots=installed();
        assertTrue(robots.keySet().containsAll(Set.of("t2","g1","booster_k1","booster_t1","unitree_go1")),robots.keySet().toString());
        assertTrue(robots.values().stream().anyMatch(r->!r.live()),"Exhibits pack missing from test runtime");
    }
    @TestFactory List<DynamicTest> everyInstalledVisualManifestUsesRendererCpuPath() throws Exception {
        var robots=installed();var tests=new ArrayList<DynamicTest>();
        for(var robot:robots.values())tests.add(DynamicTest.dynamicTest(robot.packId()+"/"+robot.id(),()->{
            if(robot.live())checkVisuals(new RobotRenderer.Visuals(robot));
            else {
                // Exhibit fallback manifests carry the same inline mesh appearances.
                var data=new JsonObject();data.add("visual",new JsonObject());
                var fallback=new RobotDefinition(robot.id(),robot.kind(),robot.packId(),robot.root(),data);
                checkVisuals(new RobotRenderer.Visuals(fallback,robot.data()));
                var bodies=robot.data().getAsJsonArray("bodies").asList().stream().map(JsonElement::getAsString).toList();
                var borrowed=ExhibitVisuals.resolve(robot.id(),bodies,robot.data().get("visual"),robots::get,
                    RobotVisualsTest::resource,message->fail(message));
                var visual=robot.visual();
                if(visual!=null&&visual.has("from")&&robots.containsKey(visual.get("from").getAsString())) {
                    assertNotNull(borrowed,"Installed exhibit visual source must resolve");
                    checkVisuals(new RobotRenderer.Visuals(borrowed));
                }
            }
        }));
        return tests;
    }
    private static void checkVisuals(RobotRenderer.Visuals visuals) throws Exception {
        visuals.ensureCpuGeometry();
        var meshes=visuals.manifest.getAsJsonArray("meshes");
        assertFalse(meshes.isEmpty(),visuals.definition.id());
        assertEquals(meshes.size(),visuals.materialData.size());
        assertEquals(meshes.size(),visuals.textured.size());
        for(int i=0;i<meshes.size();i++) {
            var mesh=meshes.get(i).getAsJsonObject();var material=visuals.material(mesh);
            assertSame(material,visuals.materialData.get(i));
            if(mesh.has("material")&&visuals.namedMaterials.has(mesh.get("material").getAsString()))
                assertSame(visuals.namedMaterials.get(mesh.get("material").getAsString()),material);
            else assertSame(mesh,material);
            assertEquals(4,material.getAsJsonArray("color").size());
            for(var channel:material.getAsJsonArray("color"))assertTrue(Float.isFinite(channel.getAsFloat()));
            for(String key:List.of("metallic","smoothness"))assertTrue(Float.isFinite(material.get(key).getAsFloat()));
            assertTrue(visuals.textured.get(i).length>0);
        }
        var configured=new HashSet<String>();
        visuals.forEachTexturedMaterial((name,material)->{
            configured.add(name);
            for(String key:List.of("texture","metallicSmoothness")) {
                var id=Identifier.of(material.get(key).getAsString());
                try(var input=RobotPacks.resource("assets/"+id.getNamespace()+"/"+id.getPath())) {
                    assertNotNull(input,"Missing "+id);
                } catch(IOException error){throw new UncheckedIOException(error);}
            }
        });
        assertEquals(visuals.namedMaterials.entrySet().stream()
            .filter(e->e.getValue().getAsJsonObject().has("texture")).count(),configured.size());
        assertTrue(visuals.meshes.isEmpty(),"CPU parsing must not allocate GPU buffers");
    }
    @ParameterizedTest @NullSource @ValueSource(strings={"\"Original MJCF RGBA; shared MujoBots shader with approximate metal/smoothness\"","null","[]","false","42"})
    void legacyOrAbsentMaterialTableKeepsInlineAppearance(String table) {
        var manifest=JsonParser.parseString("""
            {"meshes":[{"body":"root","material":"inline","color":[0.2,0.4,0.6,1],"metallic":0.1,"smoothness":0.3}]}
            """).getAsJsonObject();
        if(table!=null)manifest.add("materials",JsonParser.parseString(table));
        var data=JsonParser.parseString("{\"visual\":{}}").getAsJsonObject();
        var visuals=new RobotRenderer.Visuals(new RobotDefinition("fixture","fixture:kind","fixture","robots/fixture/",data),manifest);
        var mesh=manifest.getAsJsonArray("meshes").get(0).getAsJsonObject();
        assertSame(mesh,visuals.material(mesh));
        assertEquals(.2f,visuals.material(mesh).getAsJsonArray("color").get(0).getAsFloat());
        assertEquals(.1f,visuals.material(mesh).get("metallic").getAsFloat());
        assertEquals(.3f,visuals.material(mesh).get("smoothness").getAsFloat());
        visuals.forEachTexturedMaterial((name,material)->fail("No named textures expected"));
        // The original crash site itself is safe without GL when there are no named textures.
        visuals.configureTextures();
        assertTrue(visuals.texturesConfigured);
    }
}
