package dev.minearena.football;

import dev.minearena.arena.ArenaLayout;
import dev.minearena.gc.OfficialGameController;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtList;
import net.minecraft.text.TranslatableTextContent;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

final class FootballReviewTest {
    private static FootballMatch match(int count,boolean showcase,ArenaLayout.Dimensions dimensions,boolean playing) {
        var n=new NbtCompound();n.putUuid("ball",UUID.randomUUID());n.put("layout",new ArenaLayout(BlockPos.ORIGIN,dimensions).save());n.putBoolean("showcase",showcase);
        var roster=new NbtList();
        for(int team=1;team<=2;team++)for(int number=1;number<=count;number++) {
            var p=new NbtCompound();p.putUuid("robot",UUID.randomUUID());p.putInt("team",team);p.putInt("number",number);roster.add(p);
        }
        n.put("players",roster);
        try(var gc=new OfficialGameController(count,1,2,false)) {
            if(playing){gc.action("ready",0,0,0);gc.action("set",0,0,0);gc.action("play",0,0,0);gc.advance(10001);}
            n.put("gc",gc.save());
        }
        return FootballMatch.restore(n);
    }
    @Test void ordinaryThreePlayerAndFivePlayerLineupsKeepTheirOriginalRule() {
        for(var dimensions:new ArenaLayout.Dimensions[]{ArenaLayout.STANDARD,ArenaLayout.ADULT}) {
            try(var m=match(3,false,dimensions,false)){assertFalse(m.allPlayersPlay());}
            try(var m=match(5,false,dimensions,false)){assertTrue(m.allPlayersPlay());}
        }
        try(var m=match(3,true,ArenaLayout.ADULT,false)){assertTrue(m.allPlayersPlay());}
        try(var m=match(3,true,ArenaLayout.STANDARD,false)){assertFalse(m.allPlayersPlay());}
    }
    @Test void substepContactSamplingIsOnlyEnabledForShowcases() {
        try(var m=match(3,false,ArenaLayout.STANDARD,false)){assertFalse(m.samplesNativeContacts());}
        try(var m=match(3,true,ArenaLayout.ADULT,false)){assertTrue(m.samplesNativeContacts());}
    }
    @Test void recoveryGraceUsesInstalledCapabilityWhileGetUpIsBusy() {
        for(var state:dev.mujobots.api.RobotRecoveryStatus.State.values()) {
            assertEquals(state==dev.mujobots.api.RobotRecoveryStatus.State.FAILED?2500:7500,FootballMatch.pickupGrace(true,state));
            assertEquals(2500,FootballMatch.pickupGrace(false,state));
        }
    }
    @Test void adultWholeBallBoundaryUsesSourceLineAndDefaultKeepsBlockLine() {
        for(var dimensions:new ArenaLayout.Dimensions[]{ArenaLayout.ADULT,ArenaLayout.STANDARD}) {
            try(var m=match(3,true,dimensions,false)) {
                double line=dimensions.equals(ArenaLayout.ADULT)?.08:1;
                assertEquals(line,m.boundaryLineWidth());
                double r=dev.mujobots.entity.FootballBallEntity.RADIUS;
                for(int axis=0;axis<2;axis++)for(int sign:new int[]{-1,1}) {
                    double edge=(axis==0?dimensions.length():dimensions.width())/2+line/2+r;
                    var inside=m.field().fieldPosition(axis==0?sign*(edge-.001):0,axis==1?sign*(edge-.001):0);
                    var outside=m.field().fieldPosition(axis==0?sign*(edge+.001):0,axis==1?sign*(edge+.001):0);
                    assertFalse(m.outsideField(inside));assertTrue(m.outsideField(outside));
                }
                if(dimensions.equals(ArenaLayout.ADULT))assertTrue(m.outsideField(m.field().fieldPosition(7.3,0)));
            }
        }
    }
    @Test void spawnYawsFaceOppositeAdultGoalsWithoutChangingOrdinaryMatches() {
        assertEquals(-90,FootballMatch.spawnYaw(1,true,ArenaLayout.ADULT));
        assertEquals(-270,FootballMatch.spawnYaw(2,true,ArenaLayout.ADULT));
        for(int team:new int[]{1,2}) {
            assertEquals(0,FootballMatch.spawnYaw(team,false,ArenaLayout.ADULT));
            assertEquals(0,FootballMatch.spawnYaw(team,true,ArenaLayout.STANDARD));
        }
    }
    @Test void resumeAndStopDiscardAnyPreviousRestartSide() {
        try(var m=match(3,true,ArenaLayout.ADULT,true)) {
            var saved=m.save();saved.putInt("restartSide",1);
            try(var resumed=FootballMatch.restore(saved)){resumed.resume();assertEquals(-1,resumed.save().getInt("restartSide"));}
            try(var stopped=FootballMatch.restore(saved)){stopped.action("stop",0,0,0);assertEquals(-1,stopped.save().getInt("restartSide"));}
        }
    }
    @Test void pickupUsesOfficialPacketAndWaitsForOfficialUnpenalizeTimer() {
        try(var gc=new OfficialGameController(3,1,2,false,1)) {
            assertTrue(gc.action("ready",0,0,0));assertTrue(gc.action("set",0,0,0));assertTrue(gc.action("play",0,0,0));
            assertTrue(gc.action("penalty",0,1,5));assertEquals(6,gc.state(true).team(1).players().getFirst().penalty());
            assertTrue(gc.action("unpenalty",0,1,0));
            int seconds=gc.state(true).team(1).players().getFirst().secondsRemaining();assertTrue(seconds>0);
            assertEquals(6,gc.state(true).team(1).players().getFirst().penalty());
            for(int i=0;i<=(seconds+1)*50;i++)gc.advance(20);
            assertTrue(gc.action("unpenalty",0,1,0));assertEquals(0,gc.state(true).team(1).players().getFirst().penalty());
        }
    }
    @Test void rejectedOfficialSetplayCannotLeaveAnAutomaticResumeArmed() {
        try(var m=match(3,true,ArenaLayout.ADULT,true)) {
            m.action("finish",0,0,0);
            var n=m.save();n.putInt("restartSide",1);n.putBoolean("ballOut",true);
            try(var ended=FootballMatch.restore(n)) {
                ended.restartForOut(null,1,ended.field().fieldPosition(0,6));
                assertEquals(-1,ended.save().getInt("restartSide"));
                assertTrue(ended.notice().startsWith("Restart pending:"));
            }
        }
    }
    @Test void invalidControllerAndMissingSeatCarryTranslatedErrors() {
        assertEquals(FootballMatch.Slot.BUILTIN,FootballMatch.Slot.parse("builtin"));
        assertEquals(FootballMatch.Slot.CHAMPION,FootballMatch.Slot.parse("CHAMPION"));
        var invalid=assertThrows(FootballMatch.AdmissionException.class,()->FootballMatch.Slot.parse("nonsense"));
        assertEquals("message.minearena.match.invalid_slot",((TranslatableTextContent)invalid.feedback().getContent()).getKey());
        try(var m=match(3,true,ArenaLayout.ADULT,false)) {
            var missing=assertThrows(FootballMatch.AdmissionException.class,()->m.slot(null,2,5,FootballMatch.Slot.PLAYER));
            assertEquals("message.minearena.match.missing_slot",((TranslatableTextContent)missing.feedback().getContent()).getKey());
        }
    }
    @Test void showcaseBuiltinUsesSemanticSkillWhenAdvertisedAndWalkingOtherwise() {
        try(var m=match(3,true,ArenaLayout.ADULT,true)) {
            var player=m.players().getFirst();var at=new net.minecraft.util.math.Vec3d(0,1,0);
            var observation=new dev.mujobots.api.RobotObservation(player.robot,at,0,0,0,1,1,1,1,0,0,0,
                new dev.mujobots.api.RobotRecoveryStatus(dev.mujobots.api.RobotRecoveryStatus.State.READY,false,false,"",0,"fixture"));
            var shots=new java.util.ArrayList<double[]>();var walks=new java.util.ArrayList<double[]>();
            var context=new dev.mujobots.api.RobotControlContext(observation,id->new dev.mujobots.api.BallObservation(id,at.add(.4,0,0),net.minecraft.util.math.Vec3d.ZERO),walks::add,v->{},(id,heading,speed)->shots.add(new double[]{heading,speed}));
            new FootballPlayerSource(m,player,true).beforeStep(context);
            assertEquals(1,shots.size());assertArrayEquals(new double[]{0,6},shots.getFirst());assertTrue(walks.isEmpty());
            new FootballPlayerSource(m,player,false).beforeStep(context);
            assertEquals(1,shots.size());assertEquals(1,walks.size());assertTrue(walks.getFirst()[0]>0);
        }
    }
}
