package dev.minepilot.control;

import io.netty.buffer.Unpooled;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.registry.DynamicRegistryManager;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class DriveGoalPayloadTest {
    @Test void eachHeadingAndArrivalIntentRoundTripsExplicitly() {
        var intent=new DrivePayload(7,30,42,DrivePayload.CHASE,0,.2,.3,1,2,3,-1,.8);
        for(boolean heading:new boolean[]{false,true})for(boolean precise:new boolean[]{false,true}){
            var b=new RegistryByteBuf(Unpooled.buffer(),DynamicRegistryManager.EMPTY);
            try {
                var goal=new DriveGoalPayload(intent,heading,heading?1.25:0,precise);
                DriveGoalPayload.CODEC.encode(b,goal);
                assertEquals(goal,DriveGoalPayload.CODEC.decode(b));assertEquals(0,b.readableBytes());
            }finally{b.release();}
        }
    }
    @Test void v3CannotBeMisreadAsEitherEarlierPayload() {
        assertNotEquals(DriveGoalPayload.ID.id(),DrivePayload.ID.id());
        assertNotEquals(DriveGoalPayload.ID.id(),DrivePosePayload.ID.id());
    }
}
