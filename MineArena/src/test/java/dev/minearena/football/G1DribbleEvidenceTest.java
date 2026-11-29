package dev.minearena.football;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class DribbleEvidenceTest {
    @Test void repeatedNearbyContactsAndThreeMetresOfNetAdvanceQualify() {
        DribbleEvidence e=new DribbleEvidence(.9,1.5,1);
        double contact=-1;
        for(int i=0;i<=2000;i++) {
            double time=i*.002;
            if(i%250<15)contact=time;
            e.sample(time,4+.8*time,.4,.8,contact);
        }
        assertTrue(e.qualified());
        assertTrue(e.bestQualifiedAdvance()>=3);
        assertTrue(e.bestSegmentEpisodes()>=3);
    }

    @Test void oneKickFollowedByChasingDoesNotQualify() {
        DribbleEvidence e=new DribbleEvidence(.9,1.5,1);
        for(int i=0;i<=2500;i++)e.sample(i*.002,4+i*.002,.4,1,0);
        assertFalse(e.qualified());
        assertEquals(1,e.contactEpisodes());
        assertTrue(e.bestQualifiedAdvance()<3);
    }

    @Test void LostControlCannotJoinTwoShortDribblesIntoOneLongOne() {
        DribbleEvidence e=new DribbleEvidence(.9,1.5,1);
        double contact=-1;
        for(int i=0;i<=3000;i++) {
            double time=i*.002;
            if(i%250<15)contact=time;
            e.sample(time,4+time,time>=2&&time<=3?1.4:.4,1,contact);
        }
        assertFalse(e.qualified());
        assertTrue(e.brokenSegments()>0);
        assertTrue(e.bestQualifiedAdvance()<3);
    }

    @Test void repeatedBackAndForthIsNotForwardProgress() {
        DribbleEvidence e=new DribbleEvidence(.9,1.5,1);
        double contact=-1;
        for(int i=0;i<=6000;i++) {
            double time=i*.002;
            if(i%250<15)contact=time;
            e.sample(time,4+Math.sin(time),.4,Math.abs(Math.cos(time)),contact);
        }
        assertFalse(e.qualified());
        assertTrue(e.bestQualifiedAdvance()<1.01);
    }

    @Test void saveReloadPreservesAContinuingControlledSegment() {
        DribbleEvidence uninterrupted=new DribbleEvidence(.9,1.5,1),resumed=null;
        double contact=-1;
        for(int i=0;i<=2000;i++) {
            double time=i*.002;
            if(i%250<15)contact=time;
            uninterrupted.sample(time,4+.8*time,.4,.8,contact);
            if(i==1000)resumed=DribbleEvidence.restore(uninterrupted.save());
            else if(i>1000)resumed.sample(time,4+.8*time,.4,.8,contact);
        }
        assertEquals(uninterrupted.save(),resumed.save());
        assertTrue(resumed.qualified());
    }
}
