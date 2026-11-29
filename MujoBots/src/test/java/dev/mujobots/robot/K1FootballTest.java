package dev.mujobots.robot;

import com.google.gson.*;
import dev.mujobots.api.*;
import dev.mujobots.controller.policy.*;
import org.junit.jupiter.api.*;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class K1FootballTest {
    static Path evidence() {
        String path=System.getenv("MUJOBOTS_FOOTBALL_EVIDENCE");
        Assumptions.assumeTrue(path!=null,"Set MUJOBOTS_FOOTBALL_EVIDENCE for local firmware parity");
        return Path.of(path);
    }
    static JsonObject json(Path path)throws Exception{return JsonParser.parseString(Files.readString(path)).getAsJsonObject();}
    static double[] values(JsonObject o,String key){return PolicySpec.numbers(o.get(key),o.getAsJsonArray(key).size());}
    static K1FootballPolicy policy()throws Exception {
        Path root=evidence().resolve("exported/k1");var profile=json(root.resolve("football.json"));
        return new K1FootballPolicy(profile,PolicySpec.strings(profile,"joints"),name->{
            try{return Files.readAllBytes(root.resolve(name));}catch(Exception e){throw new IllegalStateException(e);}
        });
    }
    @Test void allEightActorsMatchOriginalFirmwareLoaderAndInference()throws Exception {
        var policy=policy();
        var models=JsonParser.parseString(Files.readString(evidence().resolve("exported/k1/original-network-parity.json"))).getAsJsonArray();
        for(var model:models) {
            var m=model.getAsJsonObject();String name=m.get("network").getAsString();
            String action=name.substring(0,name.indexOf('-'));int index=Integer.parseInt(name.substring(name.indexOf('-')+1,name.indexOf('.')));
            for(var sample:m.getAsJsonArray("cases")) {
                var s=sample.getAsJsonObject();float[] actual=policy.actor(action,index).network().predict(values(s,"observation"));
                double[] expected=values(s,"action");assertEquals(20,actual.length);
                for(int i=0;i<20;i++)assertEquals(expected[i],actual[i],3e-4,name+" action "+i);
            }
        }
    }
    @Test void fortyEightOriginalObservationCallsMatchIncludingHistoryAndVisibility()throws Exception {
        var sequences=json(evidence().resolve("observation-parity.json")).getAsJsonArray("sequences");
        for(var sequence:sequences) {
            var seq=sequence.getAsJsonObject();var inputs=seq.getAsJsonArray("input");var outputs=seq.getAsJsonArray("output");
            double[] history=new double[710];
            for(int frame=0;frame<inputs.size();frame++) {
                var c=inputs.get(frame).getAsJsonObject();
                var row=K1FootballPolicy.frame(values(c,"q"),values(c,"dq"),values(c,"quaternion"),values(c,"gyro"),values(c,"action"),
                    values(c,"ball")[0],values(c,"ball")[1],c.get("visible").getAsBoolean(),c.get("heading").getAsDouble(),c.get("power").getAsDouble());
                if(frame==0)for(int i=0;i<10;i++)System.arraycopy(row,0,history,i*71,71);
                else{System.arraycopy(history,71,history,0,639);System.arraycopy(row,0,history,639,71);}
                assertArrayEquals(values(outputs.get(frame).getAsJsonObject(),"observation"),history,2e-12,"firmware frame "+frame);
            }
        }
    }
    @Test void restoreIsDeterministicAndInvalidOptionsCannotMutateSkill()throws Exception {
        var policy=policy();var skill=new K1FootballSkill(policy);
        assertFalse(skill.select(FootballAction.GOALKEEP));assertTrue(skill.select(FootballAction.PASS));
        assertFalse(skill.accepts(new FootballRequest(FootballAction.PASS,java.util.UUID.randomUUID(),0,.8,2)));
        skill.begin(new BallSkill.Handoff(0,K1FootballPolicy.home()));skill.command(.24,0,true,0,.8,0);
        double[] q=K1FootballPolicy.home(),dq=new double[22],quat={1,0,0,0},gyro=new double[3];
        for(int i=0;i<17;i++)skill.substep(q,dq,quat,gyro);
        var saved=skill.save();var restored=new K1FootballSkill(policy);restored.restore(saved);assertEquals(saved,restored.save());
        for(int i=0;i<33;i++)assertArrayEquals(skill.substep(q,dq,quat,gyro),restored.substep(q,dq,quat,gyro),0);
        long before=skill.policySteps();var handoff=new BallSkill.Handoff(skill.countdown(),skill.targets());
        skill.stop();skill.begin(handoff);skill.substep(q,dq,quat,gyro);assertTrue(skill.policySteps()>=before);
        var bad=saved.copy();bad.putInt("countdown",-1);assertThrows(IllegalArgumentException.class,()->restored.restore(bad));
        assertThrows(IllegalArgumentException.class,()->K1FootballPolicy.frame(q,dq,new double[4],gyro,new double[20],0,0,true,0,1));
    }
    @Test void changedWeightsFailClosed()throws Exception {
        Path root=evidence().resolve("exported/k1");var profile=json(root.resolve("football.json"));
        assertThrows(IllegalArgumentException.class,()->new K1FootballPolicy(profile,PolicySpec.strings(profile,"joints"),name->{
            try{byte[] b=Files.readAllBytes(root.resolve(name));b[b.length-1]^=1;return b;}catch(Exception e){throw new IllegalStateException(e);}
        }));
    }
}
