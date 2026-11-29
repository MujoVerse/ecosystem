package dev.mujobots.pack;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class PackAssetsTest {
    @TempDir Path root;
    private Path pack(String id,String contents)throws Exception {
        Path p=root.resolve(id),asset=p.resolve("assets/mujobots/robots/t2/policy.dat");Files.createDirectories(asset.getParent());Files.writeString(asset,contents);return p;
    }
    @Test void conflictingLaterPackCannotShadowAcceptedAsset()throws Exception {
        PackAssets assets=new PackAssets();assets.add(pack("first","accepted"));
        assertThrows(IllegalArgumentException.class,()->assets.add(pack("later","rejected")));
        try(var input=assets.open("assets/mujobots/robots/t2/policy.dat")){assertEquals("accepted",new String(input.readAllBytes()));}
        assertNull(assets.open("assets/mujobots/robots/g1/missing"));
    }
    @Test void identicalSharedNoticesCanCoexist()throws Exception {
        PackAssets assets=new PackAssets();assets.add(pack("first","same"));assets.add(pack("later","same"));
        assertTrue(assets.contains("assets/mujobots/robots/t2/policy.dat"));
    }
}
