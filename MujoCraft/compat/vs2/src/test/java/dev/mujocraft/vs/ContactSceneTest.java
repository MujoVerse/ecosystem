package dev.mujocraft.vs;

import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ContactSceneTest {
    private static ContactScene.ShipFrame platform() {
        return new ContactScene.ShipFrame(new Vector3d(), new Quaterniond(), new Vector3d(),
            new Vector3d(), new Vector3d(), 10000, new Matrix3d().scaling(20000));
    }

    @Test void physicalContactReturnsDownwardReactionInMinecraftCoordinates() {
        double[] state = {0, 0, 1.5, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0};
        try (ContactScene scene = new ContactScene(List.of(new double[] {0, 0, 0, 2, 0.5, 2}), platform(), state)) {
            ContactScene.Result result = null;
            double reactionImpulse = 0;
            for (int frame = 0; frame < 240; frame++) {
                result = scene.step(platform(), 1.0 / 60);
                reactionImpulse += result.force()[1] / 60;
            }
            assertNotNull(result);
            assertTrue(Double.isFinite(result.probeState()[2]));
            assertEquals(0.75, result.probeState()[2], 0.025, "half-metre probe rests on actual box surface");
            assertEquals(-40 * 9.81, result.force()[1], 30, "the VS side receives the downward reaction, in newtons");
            assertTrue(reactionImpulse < -1000, "integrated response is physical impulse, not a pose copy");
            assertEquals(9, result.substeps(), "VS 60Hz frame is divided exactly, without 20Hz polling");
        }
    }

    @Test void serializedAttachmentRestoresNativeProbeAndContinues() throws Exception {
        var boxes = List.of(new double[] {0, 0, 0, 2, 0.5, 2});
        double[] initial = {0, 0, 1.5, 1, 0, 0, 0, 0.1, 0, 0, 0, 0, 0};
        VsContactAttachment saved = new VsContactAttachment();
        saved.boxes = boxes;
        try (ContactScene scene = new ContactScene(boxes, platform(), initial)) {
            ContactScene.Result result = null;
            for (int frame = 0; frame < 90; frame++) result = scene.step(platform(), 1.0 / 60);
            assertNotNull(result);
            saved.bodies = new java.util.ArrayList<>(List.of(new VsContactAttachment.Body("minecraft:gold_block", 0.25, 40, result.probeState())));
            saved.integrationState = result.integrationState();
            saved.simulationSeconds = 1.5;
        }
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        String json = mapper.writeValueAsString(saved);
        assertFalse(json.contains("nativeWorld"));
        assertFalse(json.contains("closed"));
        VsContactAttachment loaded = mapper.readValue(json, VsContactAttachment.class);
        assertEquals(1, loaded.bodies.size());
        assertArrayEquals(saved.body(0).state, loaded.body(0).state);
        assertEquals(40, loaded.body(0).mass);
        assertArrayEquals(saved.integrationState, loaded.integrationState);
        try (ContactScene scene = new ContactScene(loaded.boxes, platform(), loaded.body(0).state,
                loaded.integrationState, loaded.simulationSeconds)) {
            assertArrayEquals(saved.body(0).state, scene.probeState());
            ContactScene.Result continued = scene.step(platform(), 1.0 / 60);
            assertTrue(Double.isFinite(continued.probeState()[2]));
            assertEquals(0.75, continued.probeState()[2], 0.025);
            assertTrue(continued.force()[1] < -300);
        }
    }

    @Test void bodiesFallingOffTheShipLandOnTheTerrainPlaneWithoutForcingTheShip() {
        var specs = List.of(new ContactScene.BodySpec(0.25, 40), new ContactScene.BodySpec(0.5, 400));
        var states = List.of(new double[] {0, 0, 1.5, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0},
                             new double[] {5, 0, 1.0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0});
        // Ground plane 1 m below the deck centre: crosses the 0.5 m-thick deck proxy, which must not collide with it.
        try (ContactScene scene = new ContactScene(List.of(new double[] {0, 0, 0, 2, 0.5, 2}), platform(), specs, states, null, 0, -1.0)) {
            ContactScene.Result result = null;
            for (int frame = 0; frame < 240; frame++) result = scene.step(platform(), 1.0 / 60);
            assertNotNull(result);
            assertEquals(0.75, result.bodyStates().get(0)[2], 0.025, "deck body still rests on the ship");
            assertEquals(-0.5, result.bodyStates().get(1)[2], 0.03, "off-deck crate rests on the terrain plane");
            assertEquals(-40 * 9.81, result.force()[1], 30, "only the deck body loads the ship; terrain contact is not fed back");
        }
    }

    @Test void hammerImpulseChangesBodyMomentum() {
        double[] state = {0, 0, 3, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0};
        try (ContactScene scene = new ContactScene(List.of(new double[] {0, 0, -20, 0.5, 0.5, 0.5}), platform(), state)) {
            // 40 kg body, 120 N*s along Minecraft +X through its centre -> +3 m/s along MuJoCo +X.
            scene.impulseAt(0, new double[] {120, 0, 0}, new double[] {0, 3, 0});
            ContactScene.Result result = scene.step(platform(), 1.0 / 60);
            assertEquals(3.0, result.probeState()[7], 0.05);
        }
    }
}
