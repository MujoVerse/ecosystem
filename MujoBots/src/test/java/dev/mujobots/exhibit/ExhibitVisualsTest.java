package dev.mujobots.exhibit;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mujobots.api.RobotDefinition;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ExhibitVisualsTest {
    private static final JsonObject SOURCE=JsonParser.parseString("{\"from\":\"fixture\"}").getAsJsonObject();
    private static final RobotDefinition LIVE=new RobotDefinition("fixture","policy","fixture","robots/fixture/",
        JsonParser.parseString("{\"visual\":{\"file\":\"visuals.json\"}}").getAsJsonObject());
    private static final JsonObject MESHES=JsonParser.parseString("{\"meshes\":[{\"body\":\"head\"},{\"body\":\"root\"},{\"body\":\"head\"}]}").getAsJsonObject();

    @Test void compatibleBodiesResolveByNameWithoutRequiringLiveOrder() {
        var warnings=new ArrayList<String>();
        assertSame(LIVE,ExhibitVisuals.resolve("display",List.of("root","extra","head"),SOURCE,id->LIVE,path->{
            assertEquals("assets/mujobots/robots/fixture/visuals.json",path);return MESHES;
        },warnings::add));
        assertTrue(warnings.isEmpty());
    }
    @Test void optionalOrMissingPackFallsBackWithoutReadingAssets() {
        assertNull(ExhibitVisuals.resolve("display",List.of(),null,id->{throw new AssertionError();},p->{throw new AssertionError();},s->fail(s)));
        assertNull(ExhibitVisuals.resolve("display",List.of(),SOURCE,id->null,p->{throw new AssertionError();},s->fail(s)));
    }
    @Test void bodyMismatchReportsOnceAndFallsBack() {
        var warnings=new ArrayList<String>();
        assertNull(ExhibitVisuals.resolve("display",List.of("root"),SOURCE,id->LIVE,p->MESHES,warnings::add));
        assertEquals(1,warnings.size());
        assertTrue(warnings.getFirst().contains("head"));
    }
    @Test void exhibitOrVisualLessSourceAndUnreadableVisualFallBack() {
        for(var robot:List.of(new RobotDefinition("fixture","exhibit","fixture","exhibits/fixture/",LIVE.data()),
            new RobotDefinition("fixture","policy","fixture","robots/fixture/",new JsonObject())))
            assertNull(ExhibitVisuals.resolve("display",List.of("root","head"),SOURCE,id->robot,p->{throw new AssertionError();},s->fail(s)));
        var warnings=new ArrayList<String>();
        assertNull(ExhibitVisuals.resolve("display",List.of("root","head"),SOURCE,id->LIVE,p->{throw new IllegalStateException("missing manifest");},warnings::add));
        assertEquals(1,warnings.size());
    }
    @Test void malformedOptionalVisualKeepsTheExhibitAvailable() {
        for(String input:List.of("[]","{\"from\":{}}")) {
            var warnings=new ArrayList<String>();
            assertNull(ExhibitVisuals.resolve("display",List.of(),JsonParser.parseString(input),id->LIVE,p->MESHES,warnings::add));
            assertEquals(1,warnings.size());
        }
    }
}
