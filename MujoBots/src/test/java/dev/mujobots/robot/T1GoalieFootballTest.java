package dev.mujobots.robot;

import dev.mujobots.api.*;
import dev.mujobots.controller.policy.*;
import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.util.*;
import static dev.mujobots.robot.T1FootballTest.*;
import static org.junit.jupiter.api.Assertions.*;

class T1GoalieFootballTest {
    static T1FootballPolicy policy()throws Exception {
        var root=evidence().resolve("goalie-export/t1");var p=json(root.resolve("football.json"));
        return new T1FootballPolicy(p,PolicySpec.strings(p,"joints"),name->{
            try{return Files.readAllBytes(root.resolve(name));}catch(Exception e){throw new IllegalStateException(e);}
        });
    }
    @Test void bothGoalkeepersMatchNativeObservationDenseHistoryAndTargets()throws Exception {
        var p=policy();var receipt=json(evidence().resolve("native-goalie.json"));
        var h=new T1GoaliePolicy.History();
        for(int i=0;i<receipt.getAsJsonArray("cases").size();i++){
            var c=receipt.getAsJsonArray("cases").get(i).getAsJsonObject();
            var f=receipt.getAsJsonArray("frames").get(i).getAsJsonObject();
            boolean left=c.get("side").getAsInt()==1;
            double phase=f.get("phase").getAsDouble(),stride=f.get("stride").getAsDouble();
            var obs=T1GoaliePolicy.frame(values(c,"q"),values(c,"dq"),values(c,"orientation"),values(c,"gyro"),
                values(c,"action"),phase,stride,left,f.get("direction").getAsDouble()<0);
            assertArrayEquals(values(f,"obs"),obs,2e-12);
            var output=p.goalie(left).infer(obs,h);
            assertArrayEquals(values(f,"latent"),output.latent(),2e-5);
            assertArrayEquals(values(f,"action"),output.action(),2e-5);
            assertArrayEquals(values(f,"target"),T1GoaliePolicy.target(output.action(),phase,stride,left,0),2e-5);
        }
    }
    @Test void goalieRestoresDuringCrouchHoldAndRecoveryAndCompletes()throws Exception {
        var p=policy();
        for(int when:new int[]{117,377,627}){
            var a=new T1FootballSkill(p);
            assertTrue(a.select(FootballAction.GOALKEEP));
            assertFalse(a.accepts(new FootballRequest(FootballAction.GOALKEEP,UUID.randomUUID(),0,0,1)));
            a.begin(new BallSkill.Handoff(0,new double[23]));a.command(1.2,.2,true,0,0,0);
            double[] q=new double[23],dq=new double[23],quat={1,0,0,0},gyro=new double[3];
            for(int i=0;i<when;i++)a.substep(q,dq,quat,gyro);
            var saved=a.save();var b=new T1FootballSkill(p);b.restore(saved);assertEquals(saved,b.save());
            for(int i=when;i<820;i++)assertArrayEquals(a.substep(q,dq,quat,gyro),b.substep(q,dq,quat,gyro),0);
            assertTrue(a.finished());assertEquals(80,a.policySteps());
            var invalid=saved.copy();invalid.putDouble("phase",Double.NaN);
            assertThrows(IllegalArgumentException.class,()->b.restore(invalid));
        }
    }
    @Test void goalieWaitsWithoutABallAndRejectsMalformedNetworkOrHistory()throws Exception {
        var p=policy();var a=new T1FootballSkill(p);a.select(FootballAction.GOALKEEP);
        a.begin(new BallSkill.Handoff(0,new double[23]));a.command(1,.2,false,0,0,0);
        for(int i=0;i<25;i++)a.substep(new double[23],new double[23],new double[]{1,0,0,0},new double[3]);
        assertEquals(0,a.policySteps());
        assertThrows(IllegalArgumentException.class,()->new T1GoaliePolicy(new byte[24]));
        assertThrows(IllegalArgumentException.class,()->new T1GoaliePolicy.History().restore(new double[3549]));
    }
}
