package dev.minearena.football;

import com.google.gson.Gson;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.NbtString;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

final class DribbleApproachPersistenceTest {
    @Test void aShotKeepsItsOriginalWorldHeadingAcrossReload() {
        NbtCompound saved=new NbtCompound();
        saved.putLong("center",0);saved.putUuid("ballId",UUID.randomUUID());saved.putUuid("runId",UUID.randomUUID());
        saved.putString("parameters",new Gson().toJson(DribbleApproach.Parameters.defaults()));saved.putString("state","SHOOT");
        saved.put("dribble",new DribbleEvidence(.9,1.5,3.2).save());
        saved.putDouble("shootStarted",12.34);saved.putDouble("shotWorldHeading",-.567);
        DribbleApproach task=DribbleApproach.restore(saved);
        assertEquals(-.567,task.save().getDouble("shotWorldHeading"));
        assertEquals(task.save(),DribbleApproach.restore(task.save()).save());
        saved.remove("shotWorldHeading");
        DribbleApproach awaitingController=DribbleApproach.restore(saved);
        assertFalse(awaitingController.save().contains("shotWorldHeading"),"An old shot must wait for its controller heading instead of saving world zero");
    }
    @Test void fullLengthTraceAndDribbleEvidenceRoundTripWithoutOneOversizedString() throws Exception {
        NbtCompound saved=new NbtCompound();
        saved.putLong("center",0);saved.putUuid("ballId",UUID.randomUUID());saved.putUuid("runId",UUID.randomUUID());
        saved.putString("parameters",new Gson().toJson(DribbleApproach.Parameters.defaults()));saved.putString("state","DRIBBLE");
        saved.put("dribble",new DribbleEvidence(.9,1.5,1).save());
        NbtList trace=new NbtList();
        for(int i=0;i<4501;i++)trace.add(NbtString.of("{\"elapsedSeconds\":"+(i*.02)+",\"state\":\"DRIBBLE\",\"ballSpeed\":0.8,\"footImpulse\":0.1}"));
        saved.put("trace",trace);saved.put("changes",new NbtList());
        DribbleApproach restored=DribbleApproach.restore(saved);
        NbtCompound serialized=restored.save();
        assertEquals(trace,serialized.get("trace"));
        assertEquals(serialized,DribbleApproach.restore(serialized).save());
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();NbtIo.write(serialized,new DataOutputStream(bytes));
        assertTrue(bytes.size()>65535);
        assertFalse(restored.dribbleQualified());
    }
}
