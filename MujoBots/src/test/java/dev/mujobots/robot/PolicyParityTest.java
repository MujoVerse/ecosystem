package dev.mujobots.robot;
import dev.mujobots.controller.t2.T2WalkController;
import dev.mujobots.controller.t2.T2Pack;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

final class PolicyParityTest {
    @org.junit.jupiter.api.BeforeAll
    static void requireInstalledPackAssets() {
        org.junit.jupiter.api.Assumptions.assumeTrue(PolicyParityTest.class.getClassLoader().getResource("assets/mujobots/robots/t2/profile.json") != null, "Required robot pack assets are not installed");
    }

    @Test void controlHistoryAndStartupMatchOwningArenaRuntime() {
        T2WalkController controller = new T2WalkController(T2Pack.instance());
        try (var reader = new InputStreamReader(getClass().getResourceAsStream("/controller-reference.json"), StandardCharsets.UTF_8)) {
            var samples = JsonParser.parseReader(reader).getAsJsonArray();
            for (var entry : samples) {
                var sample = entry.getAsJsonObject();
                double[] command = values(sample,"command");
                controller.command(command[0],command[1],command[2]);
                for (int substep = 0; substep < 10; substep++) {
                    controller.substep(values(sample,"position"), values(sample,"velocity"), values(sample,"quaternion"), values(sample,"gyro"));
                }
                assertArrayEquals(values(sample,"target"),controller.targets(),3e-5,"Arena WALK frame "+controller.policySteps());
            }
        } catch (java.io.IOException failure) { throw new IllegalStateException(failure); }
    }
    private static double[] values(com.google.gson.JsonObject object, String key) {
        return object.getAsJsonArray(key).asList().stream().mapToDouble(e -> e.getAsDouble()).toArray();
    }
    @Test void exportedNetworkMatchesPinnedTorchScript() {
        try (var reader = new InputStreamReader(getClass().getResourceAsStream("/walk-parity.json"), StandardCharsets.UTF_8)) {
            var samples = JsonParser.parseReader(reader).getAsJsonArray();
            for (var sample : samples) {
                var object = sample.getAsJsonObject();
                double[] input = object.getAsJsonArray("observation").asList().stream().mapToDouble(e -> e.getAsDouble()).toArray();
                float[] actual = T2Pack.instance().walk.predict(input);
                var expected = object.getAsJsonArray("action");
                for (int i = 0; i < actual.length; i++) assertEquals(expected.get(i).getAsFloat(),actual[i],3e-5,"TorchScript action "+i);
            }
        } catch (java.io.IOException failure) { throw new IllegalStateException(failure); }
    }
}
