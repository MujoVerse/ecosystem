package dev.mujobots.render;

import net.minecraft.nbt.NbtElement;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class PoseSynchronizerTest {
    @Test void aBatchKeepsTheLatestAbsoluteRootAndNativeTimeWithoutPackingEverySubstep() {
        PoseSynchronizer sync = new PoseSynchronizer();
        double x=10_000_000.123456789;
        for(long step=0;step<=25;step+=5) sync.capture(new PhysicsPoseFrame(step,x+step*.001,-60,.5,
            new float[]{.125f,-.979f,.25f,1,0,0,0}));
        var batch=sync.batch(25,1234);
        assertEquals(25,batch.getLong("endStep"));
        assertEquals(1234,batch.getLong("serverTick"));
        var frames=batch.getList("frames",NbtElement.COMPOUND_TYPE);
        assertEquals(1,frames.size());
        assertEquals(x+25*.001,frames.getCompound(0).getDouble("x"),0);
        assertEquals(25,frames.getCompound(0).getLong("step"));
        assertEquals(.125f,Float.intBitsToFloat(frames.getCompound(0).getIntArray("links")[0]));
        assertTrue(sync.batch(50,1235).getList("frames",NbtElement.COMPOUND_TYPE).isEmpty());
    }

    @Test void encodedBatchRoundTripsThroughTheTrackerSafeStringForm() {
        PoseSynchronizer sync = new PoseSynchronizer();
        sync.capture(new PhysicsPoseFrame(25,10_000_000.125,-60,.5,
            new float[]{.125f,-.979f,.25f,1,0,0,0}));
        var original=sync.batch(25,1234);
        String encoded=PoseSynchronizer.encode(original);
        assertFalse(encoded.isEmpty());
        var decoded=PoseSynchronizer.decode(encoded);
        assertNotNull(decoded);
        assertEquals(original,decoded);
        assertNull(PoseSynchronizer.decode("not-a-pose"));
    }
}
