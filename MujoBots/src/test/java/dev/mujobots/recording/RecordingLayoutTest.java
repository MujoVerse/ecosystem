package dev.mujobots.recording;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RecordingLayoutTest {
    @Test void modelPathIsRelativeToModAssetRootAndContainsNoHomeDirectory() {
        var manifest=new com.google.gson.JsonObject();manifest.addProperty("model","model/T2_v1p2_31dof.xml");
        var layout=new RecordingLayout(manifest,new String[0],new String[0]);
        assertEquals("robots/t2/model/T2_v1p2_31dof.xml",layout.modelAssetPath("t2"));
        assertFalse(java.nio.file.Path.of(layout.modelAssetPath("t2")).isAbsolute());
    }
    @Test void absoluteWorldPosesMatchBridgeAxesWithoutChangingQuaternion() {
        double[] scene={1,2,3,1,0,0,0,4,5,6,0,1,0,0};
        assertArrayEquals(new double[]{11,-28,23,1,0,0,0,14,-25,26,0,1,0,0},RecordingLayout.absolutePoses(scene,10,20,30),0);
        assertEquals(1,scene[0]);
    }
    @Test void sortsJointValuesWithTheirNamesWithoutChangingControllerOrder() {
        String[] joints = {"z_joint", "a_joint", "middle_joint"};
        int[] order = RecordingLayout.nameOrder(joints);
        assertArrayEquals(new String[]{"a_joint", "middle_joint", "z_joint"}, RecordingLayout.orderedNames(joints, order));
        assertArrayEquals(new double[]{20, 30, 10}, RecordingLayout.orderedValues(new double[]{10, 20, 30}, order));
        assertArrayEquals(new String[]{"z_joint", "a_joint", "middle_joint"}, joints);
    }

    @Test void usesUnsignedUtf8BytesRatherThanUtf16OrLocale() {
        String[] names = {"\uD800\uDC00", "\uE000", "é", "z", "A"};
        assertArrayEquals(new String[]{"A", "z", "é", "\uE000", "\uD800\uDC00"},
            RecordingLayout.orderedNames(names, RecordingLayout.nameOrder(names)));
    }
}
