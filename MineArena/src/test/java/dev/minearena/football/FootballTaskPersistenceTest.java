package dev.minearena.football;

import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.NbtString;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class FootballTaskPersistenceTest {
    @Test void maximumMissionTraceUsesSmallNbtEntriesRatherThanOneUtfString() throws Exception {
        NbtCompound saved=new NbtCompound();
        saved.putLong("center",0); saved.putUuid("ballId",UUID.randomUUID()); saved.putUuid("runId",UUID.randomUUID());
        saved.putString("state","APPROACH");
        NbtList trace=new NbtList();
        for(int i=0;i<4501;i++) trace.add(NbtString.of("{\"elapsedSeconds\":"+(i*.02)
            +",\"state\":\"APPROACH\",\"robot\":{\"x\":1.0,\"y\":0.98,\"z\":2.0},\"ball\":{\"x\":0.5,\"y\":0.1,\"z\":0.5},\"ballSpeed\":0.0,\"footImpulse\":0.0}"));
        saved.put("trace",trace); saved.put("changes",new NbtList());
        FootballTask task=FootballTask.restore(saved);
        NbtCompound roundTrip=task.save();
        assertEquals(trace,roundTrip.get("trace"));
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        NbtIo.write(roundTrip,new DataOutputStream(bytes));
        assertTrue(bytes.size()>65535,"The fixture must exceed the NBT UTF string size to reproduce the original issue");
        assertEquals(roundTrip,FootballTask.restore(roundTrip).save());
    }
}
