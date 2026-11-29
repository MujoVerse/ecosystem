package dev.mujobots.robot;

import com.google.gson.*;
import dev.mujobots.api.*;
import dev.mujobots.controller.policy.*;
import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.util.*;
import static dev.mujobots.robot.T1FootballTest.*;
import static org.junit.jupiter.api.Assertions.*;

class T1FancyFootballTest {
    static T1FootballPolicy fancyPolicy()throws Exception {
        var root=evidence().resolve("special-export/t1");var p=json(root.resolve("football.json"));
        return new T1FootballPolicy(p,PolicySpec.strings(p,"joints"),name->{
            try{return Files.readAllBytes(root.resolve(name));}catch(Exception e){throw new IllegalStateException(e);}
        });
    }
    @Test void ankleOffsetHasNativeRampPlateauAndReleaseBoundaries() {
        int[] frames={0,179,180,181,184,185,200,215,216,219,220,330};
        double[] expected={0,0,0,.1,.4,.5,.5,.5,.4,.1,0,0};
        for(int i=0;i<frames.length;i++)assertEquals(expected[i],T1FootballPolicy.fancyAnkleOffset(frames[i]),1e-15);
    }
    @Test void independent128LatentActorMatchesSixtyFiveNativeFrames()throws Exception {
        var p=fancyPolicy();var receipt=json(evidence().resolve("native-fancy_kick.json"));
        var h=new T1FootballPolicy.History(true);
        for(int i=0;i<65;i++) {
            var input=receipt.getAsJsonArray("cases").get(i).getAsJsonObject();
            var expected=receipt.getAsJsonArray("frames").get(i).getAsJsonObject();
            var actual=p.fancy().infer(values(input,"observation"),values(input,"extra"),h);
            assertArrayEquals(values(expected,"latent"),actual.latent(),3e-5);
            assertArrayEquals(values(expected,"action"),actual.action(),3e-5);
        }
        assertThrows(IllegalArgumentException.class,()->p.fancy().infer(new double[76],new double[68],h));
        assertThrows(IllegalArgumentException.class,()->p.fancy().infer(new double[76],new double[64],new T1FootballPolicy.History()));
    }
    @Test void sensorAndCompensationMatchNativeAcrossThirteenBoundaryFrames()throws Exception {
        var receipt=json(evidence().resolve("native-fancy-sensors.json"));
        for(int i=0;i<receipt.getAsJsonArray("cases").size();i++) {
            var c=receipt.getAsJsonArray("cases").get(i).getAsJsonObject();
            var expected=receipt.getAsJsonArray("outputs").get(i).getAsJsonObject();
            int frame=c.get("frame").getAsInt();double[] q=values(c,"q");
            var action=frame==0?Arrays.copyOfRange(q,2,23):values(c,"action");
            q[21]-=T1FootballPolicy.fancyAnkleOffset(frame);
            double yaw=frame==0?expected.get("yaw").getAsDouble():c.get("yaw").getAsDouble();
            var actual=T1FootballPolicy.frame(q,values(c,"dq"),values(c,"quaternion"),values(c,"gyro"),action,yaw,0,0,false);
            assertArrayEquals(values(expected,"obs"),actual,3e-12,"frame "+frame);
            var target=values(expected,"target");
            for(int j=2;j<23;j++)assertEquals(action[j-2]+(j==21?T1FootballPolicy.fancyAnkleOffset(frame):0),target[j],3e-12);
        }
    }
    @Test void fancyStateRestoresWithoutReusingOrdinaryTemporalHistory()throws Exception {
        var p=fancyPolicy();var a=new T1FootballSkill(p);
        assertTrue(a.select(FootballAction.KICK));
        assertFalse(a.accepts(new FootballRequest(FootballAction.KICK,UUID.randomUUID(),0,3,1)));
        assertTrue(a.accepts(new FootballRequest(FootballAction.KICK,UUID.randomUUID(),0,3,2)));
        assertFalse(a.select(FootballAction.PASS));assertFalse(a.select(FootballAction.GOALKEEP));
        a.begin(new BallSkill.Handoff(0,new double[23]));a.command(.5,.1,true,0,3,2);
        double[] q=new double[23],dq=new double[23],quat={1,0,0,0},gyro=new double[3];
        for(int i=0;i<1907;i++)a.substep(q,dq,quat,gyro);
        var saved=a.save();var b=new T1FootballSkill(p);b.restore(saved);assertEquals(saved,b.save());
        assertEquals("official_t1_fancy_kick",b.modeLabel());
        for(int i=0;i<1700;i++)assertArrayEquals(a.substep(q,dq,quat,gyro),b.substep(q,dq,quat,gyro),0);
        assertTrue(a.finished());assertEquals(312,a.policySteps());
        var wrong=saved.copy();wrong.putString("mode","SHOOT");
        assertThrows(IllegalArgumentException.class,()->b.restore(wrong));
    }
    @Test void fixedTrajectoryWaitsForSafeBallPositionAndEntryHeading()throws Exception {
        var p=fancyPolicy();var a=new T1FootballSkill(p);assertTrue(a.select(FootballAction.KICK));
        a.begin(new BallSkill.Handoff(0,new double[23]));
        double[] q=new double[23],dq=new double[23],quat={1,0,0,0},gyro=new double[3];
        for(double[] command:new double[][]{{.24,0,0},{1,0,0},{.5,.2,0},{.5,0,.3}}) {
            a.command(command[0],command[1],true,command[2],3,0);
            for(int i=0;i<20;i++)a.substep(q,dq,quat,gyro);
            assertEquals(0,a.policySteps());
        }
        a.command(.5,0,true,0,3,0);
        for(int i=0;i<20;i++)a.substep(q,dq,quat,gyro);
        assertEquals(2,a.policySteps());
    }
}
