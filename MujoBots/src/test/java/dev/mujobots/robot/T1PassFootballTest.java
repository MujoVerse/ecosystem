package dev.mujobots.robot;

import dev.mujobots.api.*;
import dev.mujobots.controller.policy.*;
import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.util.*;
import static dev.mujobots.robot.T1FootballTest.*;
import static org.junit.jupiter.api.Assertions.*;

class T1PassFootballTest {
    static T1FootballPolicy policy()throws Exception {
        var root=evidence().resolve("pass-export/t1");var p=json(root.resolve("football.json"));
        return new T1FootballPolicy(p,PolicySpec.strings(p,"joints"),name->{
            try{return Files.readAllBytes(root.resolve(name));}catch(Exception e){throw new IllegalStateException(e);}
        });
    }
    @Test void passUsesItsOwnEntryPoseBlendAndRestoresDeterministically()throws Exception {
        var p=policy();var pass=new T1FootballSkill(p);var shoot=new T1FootballSkill(p);
        pass.select(FootballAction.PASS);shoot.select(FootballAction.SHOOT);
        double[] q=new double[23],dq=new double[23],quat={1,0,0,0},gyro=new double[3];
        Arrays.fill(q,.1);
        for(var s:List.of(pass,shoot)){s.begin(new BallSkill.Handoff(0,q));s.command(.28,.1,true,0,1.5,0);s.substep(q,dq,quat,gyro);}
        for(int i=2;i<23;i++)assertEquals(q[i]+.6*(shoot.lastAction()[i]-q[i]),pass.lastAction()[i],1e-14);
        for(int i=0;i<716;i++)pass.substep(q,dq,quat,gyro);
        var saved=pass.save();var restored=new T1FootballSkill(p);restored.restore(saved);assertEquals(saved,restored.save());
        for(int i=0;i<1800;i++)assertArrayEquals(pass.substep(q,dq,quat,gyro),restored.substep(q,dq,quat,gyro),0);
        assertEquals("mujoverse_t1_short_pass",pass.modeLabel());assertTrue(pass.finished());
        assertFalse(pass.accepts(new FootballRequest(FootballAction.PASS,UUID.randomUUID(),0,1.5,1)));
        var invalid=saved.copy();invalid.remove("passAnchor");assertThrows(IllegalArgumentException.class,()->restored.restore(invalid));
    }
    @Test void passWaitsOutsideTheCalibratedEntryWindow()throws Exception {
        var s=new T1FootballSkill(policy());s.select(FootballAction.PASS);s.begin(new BallSkill.Handoff(0,new double[23]));
        for(double[] c:new double[][]{{.5,.1,0},{.24,-.1,0},{.24,.1,.2}}){
            s.command(c[0],c[1],true,c[2],1.5,0);
            for(int i=0;i<20;i++)s.substep(new double[23],new double[23],new double[]{1,0,0,0},new double[3]);
        }
        assertEquals(0,s.policySteps());
    }
    @Test void switchingBetweenGoalieAndKicksKeepsAMonotonicInferenceCounter()throws Exception {
        var s=new T1FootballSkill(policy());
        for(FootballAction mode:List.of(FootballAction.SHOOT,FootballAction.GOALKEEP,FootballAction.PASS)){
            long before=s.policySteps();assertTrue(s.select(mode));s.begin(new BallSkill.Handoff(0,new double[23]));
            s.command(mode==FootballAction.GOALKEEP?1:.28,.1,true,0,1.5,0);
            for(int i=0;i<20;i++)s.substep(new double[23],new double[23],new double[]{1,0,0,0},new double[3]);
            assertEquals(before+2,s.policySteps());var copy=new T1FootballSkill(policy());copy.restore(s.save());assertEquals(s.policySteps(),copy.policySteps());
            s.stop();
        }
    }
}
