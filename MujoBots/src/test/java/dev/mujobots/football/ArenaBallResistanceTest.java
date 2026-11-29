package dev.mujobots.football;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ArenaBallResistanceTest {
    @Test void matchesActualArenaNumpyFloat32Fixtures() {
        assertArrayEquals(new double[6],ArenaBallResistance.force(0,0),0);
        assertArrayEquals(new double[6],ArenaBallResistance.force(.00005,0),0);
        assertArrayEquals(new double[6],ArenaBallResistance.force(.0001,0),0);
        assertEquals(-.22474321722984314,ArenaBallResistance.force(1,0)[0],0);
        assertEquals(-.14370888471603394,ArenaBallResistance.force(3,0)[0],0);
        assertEquals(-.10817395895719528,ArenaBallResistance.force(6,0)[0],0);
        assertArrayEquals(new double[]{-.07249046862125397,-.14498093724250793,0,0,0,0},ArenaBallResistance.force(1,2),0);
        assertEquals(.22474321722984314,ArenaBallResistance.force(-1,0)[0],0);
    }
}
