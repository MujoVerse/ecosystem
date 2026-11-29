package dev.minepilot.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

final class DriveHudOptionsTest {
    @TempDir Path directory;

    @Test void defaultsAreCompactWithDiagnosticsOff() throws Exception {
        var options=new DriveHudOptions();
        options.load(directory.resolve("absent.properties"));
        assertEquals(DriveHudOptions.Position.BOTTOM_CENTER,options.position);
        assertFalse(options.debug);
        assertTrue(options.markers);
        assertFalse(options.toggleCommand);
    }
    @Test void preferencesSurviveReload() throws Exception {
        var path=directory.resolve("config/hud.properties");
        var options=new DriveHudOptions();
        options.position=DriveHudOptions.Position.TOP_RIGHT;options.debug=true;options.markers=false;options.toggleCommand=true;
        options.save(path);
        var loaded=new DriveHudOptions();loaded.load(path);
        assertEquals(options.position,loaded.position);
        assertTrue(loaded.debug);
        assertFalse(loaded.markers);
        assertTrue(loaded.toggleCommand);
    }
    @Test void unknownPositionFallsBackWithoutDiscardingOtherPreferences() throws Exception {
        var path=directory.resolve("hud.properties");
        Files.writeString(path,"position=UNKNOWN\nmarkers=false\ndebug=true\n");
        var options=new DriveHudOptions();options.load(path);
        assertEquals(DriveHudOptions.Position.BOTTOM_CENTER,options.position);
        assertFalse(options.markers);
        assertTrue(options.debug);
    }
    @Test void everyAnchorStaysInsideSmallAndLargeGuiViewports() {
        for(int[] size:new int[][]{{320,240},{480,270},{960,540},{1920,1080},{80,60}}) {
            for(var position:DriveHudOptions.Position.values()) {
                var box=DriveHudLayout.place(size[0],size[1],336,73,position);
                assertTrue(box.x()>=0&&box.y()>=0);
                assertTrue(box.x()+box.width()<=size[0]);
                assertTrue(box.y()+box.height()<=size[1]);
            }
        }
    }
    @Test void equivalent1080pAnd4kGuiScalesHaveIdenticalLayout() {
        var hd=DriveHudLayout.place(1920/2,1080/2,336,73,DriveHudOptions.Position.BOTTOM_CENTER);
        var uhd=DriveHudLayout.place(3840/4,2160/4,336,73,DriveHudOptions.Position.BOTTOM_CENTER);
        assertEquals(hd,uhd);
        assertTrue(hd.x()>140);
    }
}
