package dev.mujobots.robot;

import com.google.gson.*;
import dev.mujobots.api.RobotDefinition;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RobotDefinitionTest {
    @Test void absentOrNullVisualsAreSafeForRendererAdmission() {
        var data=new JsonObject();
        var definition=new RobotDefinition("fixture","fixture:kind","fixture","robots/fixture/",data);
        assertNull(definition.visual());
        data.add("visual",JsonNull.INSTANCE);
        assertNull(definition.visual());
        var visual=new JsonObject();visual.addProperty("file","visuals.json");data.add("visual",visual);
        assertSame(visual,definition.visual());
    }
}
