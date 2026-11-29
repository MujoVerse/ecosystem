package dev.minepilot.control;

import io.netty.buffer.Unpooled;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.registry.DynamicRegistryManager;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class DrivePosePayloadTest {
    private final DrivePayload intent=new DrivePayload(7,30,42,DrivePayload.CHASE,0,.2,.3,1,2,3,-1,.8);
    @Test void newPoseCodecRoundTripsWithoutChangingLegacyIntent() {
        var b=new RegistryByteBuf(Unpooled.buffer(),DynamicRegistryManager.EMPTY);
        try {
            var pose=new DrivePosePayload(intent,1.25);
            DrivePosePayload.CODEC.encode(b,pose);
            assertEquals(pose,DrivePosePayload.CODEC.decode(b));assertEquals(0,b.readableBytes());
        }finally{b.release();}
    }
    @Test void legacyCodecAndPayloadIdRemainIndependent() {
        var b=new RegistryByteBuf(Unpooled.buffer(),DynamicRegistryManager.EMPTY);
        try {
            DrivePayload.CODEC.encode(b,intent);
            assertEquals(intent,DrivePayload.CODEC.decode(b));assertEquals(0,b.readableBytes());
            assertNotEquals(DrivePayload.ID.id(),DrivePosePayload.ID.id());
        }finally{b.release();}
    }
}
