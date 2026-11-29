package dev.mujobots.robot;

import com.google.gson.*;
import dev.mujobots.api.*;
import dev.mujobots.controller.policy.*;
import org.junit.jupiter.api.*;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class T1FootballTest {
    static Path evidence() {
        String path=System.getenv("MUJOBOTS_T1_FOOTBALL_EVIDENCE");
        Assumptions.assumeTrue(path!=null,"Set MUJOBOTS_T1_FOOTBALL_EVIDENCE for source parity");
        return Path.of(path);
    }
    static JsonObject json(Path p)throws Exception{return JsonParser.parseString(Files.readString(p)).getAsJsonObject();}
    static double[] values(JsonObject o,String key){return PolicySpec.numbers(o.get(key),o.getAsJsonArray(key).size());}
    static T1FootballPolicy policy()throws Exception {
        Path root=evidence().resolve("exported/t1");var profile=json(root.resolve("football.json"));
        return new T1FootballPolicy(profile,PolicySpec.strings(profile,"joints"),name->{
            try{return Files.readAllBytes(root.resolve(name));}catch(Exception e){throw new IllegalStateException(e);}
        });
    }
    @Test void temporalActorMatchesOriginalFirmwareAcrossSixtyFiveFrames()throws Exception {
        var p=policy();
        for(boolean forward:new boolean[]{true,false}) {
        var receipt=json(evidence().resolve(forward?"native-network.json":"native-side-network.json"));
        var inputs=receipt.getAsJsonArray("inputs");var outputs=receipt.getAsJsonArray("frames");
        var h=new T1FootballPolicy.History();
        for(int i=0;i<inputs.size();i++) {
            var c=inputs.get(i).getAsJsonObject();var expected=outputs.get(i).getAsJsonObject();
            var actual=p.actor(forward).infer(values(c,"obs"),values(c,"extra"),h);
            assertArrayEquals(values(expected,"latent"),actual.latent(),3e-5,"latent "+i);
            assertArrayEquals(values(expected,"action"),actual.action(),3e-5,"action "+i);
        }
        }
    }
    @Test void bothConvertedActorsRetainExportParity()throws Exception {
        var p=policy();
        var models=JsonParser.parseString(Files.readString(evidence().resolve("exported/t1/network-parity.json"))).getAsJsonArray();
        for(var model:models) {
            var m=model.getAsJsonObject();var h=new T1FootballPolicy.History();
            for(var sample:m.getAsJsonArray("cases")) {
                var c=sample.getAsJsonObject();
                var out=p.actor(m.get("kind").getAsString().equals("forward")).infer(values(c,"observation"),values(c,"extra"),h);
                assertArrayEquals(values(c,"latent"),out.latent(),3e-5);
                assertArrayEquals(values(c,"action"),out.action(),3e-5);
            }
        }
    }
    @Test void sourceObservationAndMirroringMatchThirtyOriginalCalls()throws Exception {
        var receipt=json(evidence().resolve("native-sensors.json"));
        var inputs=receipt.getAsJsonArray("cases");var outputs=receipt.getAsJsonArray("outputs");
        for(int i=0;i<inputs.size();i++) {
            var c=inputs.get(i).getAsJsonObject();var o=outputs.get(i).getAsJsonObject();
            double[] action=c.get("update").getAsInt()==0?java.util.Arrays.copyOfRange(values(c,"q"),2,23):values(c,"action");
            double yaw=o.get("yaw").getAsDouble();
            for(boolean mirrored:new boolean[]{false,true}) {
                var actual=T1FootballPolicy.frame(values(c,"q"),values(c,"dq"),values(c,"quaternion"),values(c,"gyro"),
                    action,yaw,c.get("gx").getAsDouble(),c.get("gy").getAsDouble(),mirrored);
                assertArrayEquals(values(o,mirrored?"mirrored":"obs"),actual,3e-12,"observation "+i);
            }
        }
    }
    @Test void finiteKickRestoreCompletionAndRejectionAreDeterministic()throws Exception {
        var p=policy();var a=new T1FootballSkill(p);
        assertFalse(a.select(FootballAction.KICK));assertFalse(a.select(FootballAction.PASS));assertFalse(a.select(FootballAction.GOALKEEP));
        assertTrue(a.accepts(new FootballRequest(FootballAction.SHOOT,java.util.UUID.randomUUID(),0,3,2)));
        a.begin(new BallSkill.Handoff(0,new double[23]));a.command(.3,.1,true,0,3,0);
        double[] q=new double[23],dq=new double[23],quat={1,0,0,0},gyro=new double[3];
        for(int i=0;i<17;i++)a.substep(q,dq,quat,gyro);
        var b=new T1FootballSkill(p);var saved=a.save();b.restore(saved);assertEquals(saved,b.save());
        for(int i=0;i<1600;i++)assertArrayEquals(a.substep(q,dq,quat,gyro),b.substep(q,dq,quat,gyro),0);
        assertTrue(a.finished());assertTrue(b.finished());
        long before=a.policySteps();for(int i=0;i<100;i++)a.substep(q,dq,quat,gyro);assertEquals(before,a.policySteps());
        var bad=saved.copy();bad.putInt("index",10000);assertThrows(IllegalArgumentException.class,()->b.restore(bad));
        assertThrows(IllegalArgumentException.class,()->T1FootballPolicy.frame(q,dq,new double[4],gyro,new double[21],0,0,0,false));
    }
    @Test void changedNetworkFailsClosed()throws Exception {
        var root=evidence().resolve("exported/t1");var profile=json(root.resolve("football.json"));
        assertThrows(IllegalArgumentException.class,()->new T1FootballPolicy(profile,PolicySpec.strings(profile,"joints"),name->{
            try{byte[] b=Files.readAllBytes(root.resolve(name));b[b.length-1]^=1;return b;}catch(Exception e){throw new IllegalStateException(e);}
        }));
    }
}
