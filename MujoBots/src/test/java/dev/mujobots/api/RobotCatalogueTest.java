package dev.mujobots.api;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RobotCatalogueTest {
    private final RobotCatalogue.Entry live=new RobotCatalogue.Entry("t2","Booster T2","加速进化 T2","humanoid 人形",true,true,false,true);
    private final RobotCatalogue.Entry exhibit=new RobotCatalogue.Entry("arm","Robot Arm","机械臂","arm",false,false,false,false);
    @Test void searchesBothLanguagesAndIdWithoutCaseSensitivity(){
        assertTrue(live.matches("BOOSTER t2",RobotCatalogue.Kind.ALL,RobotCatalogue.Ability.ALL));
        assertTrue(live.matches("加速进化",RobotCatalogue.Kind.ALL,RobotCatalogue.Ability.ALL));
        assertTrue(live.matches("人形",RobotCatalogue.Kind.ALL,RobotCatalogue.Ability.ALL));
        assertFalse(live.matches("t2 missing",RobotCatalogue.Kind.ALL,RobotCatalogue.Ability.ALL));
    }
    @Test void filtersRealCapabilitiesAndExhibits(){
        assertFalse(exhibit.matches("",RobotCatalogue.Kind.LIVE,RobotCatalogue.Ability.ALL));
        assertFalse(exhibit.matches("",RobotCatalogue.Kind.ALL,RobotCatalogue.Ability.WALKING));
        assertFalse(live.matches("",RobotCatalogue.Kind.ALL,RobotCatalogue.Ability.SHOOTING));
        assertTrue(live.matches(" ",RobotCatalogue.Kind.LIVE,RobotCatalogue.Ability.RECOVERY));
    }
    @Test void mapsCreativeInventoryWithoutTouchingArmorOrOffhand(){
        for(int i=0;i<9;i++)assertEquals(i+36,RobotCatalogue.creativeSlot(i));
        for(int i=9;i<36;i++)assertEquals(i,RobotCatalogue.creativeSlot(i));
        assertThrows(IllegalArgumentException.class,()->RobotCatalogue.creativeSlot(36));
        assertThrows(IllegalArgumentException.class,()->RobotCatalogue.creativeSlot(-1));
    }
}
