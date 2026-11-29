package dev.mujobots.robot;

import dev.mujobots.api.*;
import dev.mujobots.controller.policy.*;
import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.util.*;
import static dev.mujobots.robot.T1FootballTest.*;
import static org.junit.jupiter.api.Assertions.*;

class T1FancyForwardFootballTest {
    static T1FootballPolicy policy()throws Exception {
        var root=evidence().resolve("complete-export/t1");var p=json(root.resolve("football.json"));
        return new T1FootballPolicy(p,PolicySpec.strings(p,"joints"),name->{
            try{return Files.readAllBytes(root.resolve(name));}catch(Exception e){throw new IllegalStateException(e);}
        });
    }
    @Test void independentForwardFancyActorMatchesSixtyFiveNativeFrames()throws Exception {
        var p=policy();var receipt=json(evidence().resolve("native-fancy_forward_kick.json"));
        var history=new T1FootballPolicy.History();
        assertEquals(291,p.fancyForward().referenceLength(0));
        for(int i=0;i<65;i++){
            var input=receipt.getAsJsonArray("cases").get(i).getAsJsonObject();
            var expected=receipt.getAsJsonArray("frames").get(i).getAsJsonObject();
            var actual=p.fancyForward().infer(values(input,"observation"),values(input,"extra"),history);
            assertArrayEquals(values(expected,"latent"),actual.latent(),3e-5);
            assertArrayEquals(values(expected,"action"),actual.action(),3e-5);
        }
        assertThrows(IllegalArgumentException.class,()->p.fancyForward().infer(new double[76],new double[64],history));
    }
    @Test void forwardFancyUsesItsOwnTrajectoryAndRoundTripsToCompletion()throws Exception {
        var p=policy();var a=new T1FootballSkill(p);
        assertTrue(a.select(FootballAction.FANCY_FORWARD_KICK));
        assertFalse(a.accepts(new FootballRequest(FootballAction.FANCY_FORWARD_KICK,UUID.randomUUID(),0,3,1)));
        a.begin(new BallSkill.Handoff(0,new double[23]));a.command(.30,.1,true,0,3,0);
        double[] q=new double[23],dq=new double[23],quat={1,0,0,0},gyro=new double[3];
        for(int i=0;i<737;i++)a.substep(q,dq,quat,gyro);
        var state=a.save();assertEquals(0,state.getInt("reference"));assertEquals(271,state.getInt("end"));
        var b=new T1FootballSkill(p);b.restore(state);assertEquals(state,b.save());
        for(int i=0;i<1400;i++)assertArrayEquals(a.substep(q,dq,quat,gyro),b.substep(q,dq,quat,gyro),0);
        assertTrue(a.finished());assertEquals(182,a.policySteps());
        assertEquals("adapted_t1_fancy_forward_kick",a.modeLabel());
    }
    @Test void forwardFancyWaitsOutsideItsOwnEntryGate()throws Exception {
        var a=new T1FootballSkill(policy());a.select(FootballAction.FANCY_FORWARD_KICK);
        a.begin(new BallSkill.Handoff(0,new double[23]));
        for(double[] c:new double[][]{{.6,.1,0},{.3,-.1,0},{.3,.1,.2}}){
            a.command(c[0],c[1],true,c[2],3,0);
            for(int i=0;i<20;i++)a.substep(new double[23],new double[23],new double[]{1,0,0,0},new double[3]);
        }
        assertEquals(0,a.policySteps());
    }
}
