package dev.mujobots.api;

import com.google.gson.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class RobotSpeedLimitsTest {
    @TempDir Path directory;
    @AfterEach void clearOverrides() throws Exception {
        RobotSpeedLimits.initialize(directory.resolve("reset.json"),List.of());
    }
    private RobotDefinition robot(String id) {
        var data=JsonParser.parseString("""
            {"capabilities":{"walk":[-1,2,0.5,1.5]},"parameters":{}}
            """).getAsJsonObject();
        return new RobotDefinition(id,"fixture:walking","test","robots/"+id+"/",data);
    }
    private void write(Path path,String robots)throws Exception {
        Files.writeString(path,"{\"version\":1,\"robots\":"+robots+"}");
    }
    private static String envelope(double maximum) {
        return "{\"minimum_forward\":-1,\"maximum_forward\":"+maximum+",\"maximum_lateral\":0.5,\"maximum_yaw_rate\":1.5}";
    }
    @Test void createsInstalledDefaultsWithoutLosingUserChangesOrUnavailableEntries()throws Exception {
        Path path=directory.resolve("speeds.json");
        write(path,"{\"fixture\":{\"default\":"+envelope(4)+"},\"uninstalled\":{\"official\":"+envelope(3)+"}}");
        RobotSpeedLimits.initialize(path,List.of(robot("fixture"),robot("new_robot")));
        assertEquals(4,RobotSpeedLimits.resolve("fixture","default",new double[4]).maximumForward());
        assertEquals(2,RobotSpeedLimits.resolve("new_robot","default",new double[4]).maximumForward());
        assertEquals(3,RobotSpeedLimits.resolve("uninstalled","official",new double[4]).maximumForward());
        var saved=JsonParser.parseString(Files.readString(path)).getAsJsonObject().getAsJsonObject("robots");
        assertTrue(saved.has("uninstalled"));assertTrue(saved.has("new_robot"));
    }
    @Test void reloadIsAtomicAndInvalidFileIsNotOverwritten()throws Exception {
        Path path=directory.resolve("speeds.json");
        write(path,"{\"fixture\":{\"default\":"+envelope(4)+"}}");
        RobotSpeedLimits.initialize(path,List.of());
        String invalid="{\"version\":1,\"robots\":{\"fixture\":{\"default\":{\"maximum_forward\":9}}}}";
        Files.writeString(path,invalid);
        assertThrows(IllegalArgumentException.class,()->RobotSpeedLimits.reload(List.of()));
        assertEquals(4,RobotSpeedLimits.resolve("fixture","default",new double[4]).maximumForward());
        assertEquals(invalid,Files.readString(path));
        write(path,"{\"fixture\":{\"default\":"+envelope(.3)+"}}");
        RobotSpeedLimits.reload(List.of());
        assertEquals(.3,RobotSpeedLimits.resolve("fixture","default",new double[4]).clamp(1,0,0)[0]);
    }
    @Test void independentProfilesAllowOverridesBeyondPackagedTrainingRange()throws Exception {
        Path path=directory.resolve("speeds.json");
        write(path,"{\"fixture\":{\"bhuman\":"+envelope(5)+",\"official\":"+envelope(.4)+"}}");
        RobotSpeedLimits.initialize(path,List.of());
        assertEquals(5,RobotSpeedLimits.resolve("fixture","bhuman",new double[4]).maximumForward());
        assertEquals(.4,RobotSpeedLimits.resolve("fixture","official",new double[4]).maximumForward());
        var c=new RobotCapabilities(-1,2,.5,1.5,-.5,.5,-.2,.2,true,1,4,true,true);
        var applied=RobotSpeedLimits.resolve("fixture","bhuman",new double[4]).apply(c);
        assertEquals(5,applied.maximumForward());assertEquals(c.maximumShotSpeed(),applied.maximumShotSpeed());
        assertEquals(c.maximumHeadYaw(),applied.maximumHeadYaw());assertTrue(applied.recovery());assertTrue(applied.dribble());
    }
    @Test void profileSelectionMatchesStandaloneAndCombinedPackKeys() {
        var standalone=robot("fixture");standalone.data().addProperty("speed_profile","bhuman");
        var selected=RobotMotionProfiles.select(standalone,"");
        assertEquals("bhuman",RobotSpeedLimits.profile(selected));
        var combined=JsonParser.parseString("""
            {"policy":"policy.json","joints":{"profile":"policy.json"},"speed_profile":"bhuman",
             "motion":{"default":"bhuman","profiles":[{"id":"bhuman","policy":"policy.json"},{"id":"official","policy":"official/policy.json"}]}}
            """).getAsJsonObject();
        var definition=new RobotDefinition("fixture","policy","test","robots/fixture/",combined);
        assertEquals("official",RobotSpeedLimits.profile(RobotMotionProfiles.select(definition,"official")));
    }
    @Test void rejectsInvalidNumbersSignsSchemaAndCommands()throws Exception {
        for(double[] limits:new double[][]{{Double.NaN,1,1,1},{-1,Double.POSITIVE_INFINITY,1,1},{1,2,1,1},{-1,-2,1,1},{-1,2,-1,1},{-1,2,1,-1}})
            assertThrows(IllegalArgumentException.class,()->RobotSpeedLimits.Envelope.of(limits));
        var limits=new RobotSpeedLimits.Envelope(-1,2,.5,1.5);
        assertArrayEquals(new double[]{2,-.5,1.5},limits.clamp(10,-10,10));
        assertThrows(IllegalArgumentException.class,()->limits.clamp(Double.NaN,0,0));
        assertTrue(new RobotSpeedLimits.Envelope(0,0,0,1).apply(RobotCapabilities.NONE).walking(),"Turn-only configuration remains controllable");
        Path path=directory.resolve("speeds.json");write(path,"{}");
        RobotSpeedLimits.initialize(path,List.of());
        Files.writeString(path,"{\"version\":2,\"robots\":{}}");
        assertThrows(IllegalArgumentException.class,()->RobotSpeedLimits.reload(List.of()));
        write(path,"{\"fixture\":{\"default\":"+envelope(2).replace("\"maximum_forward\":2.0","\"maximum_forward\":\"2\"")+"}}");
        assertThrows(IllegalArgumentException.class,()->RobotSpeedLimits.reload(List.of()));
    }
}
