package dev.minepilot.testing;

import dev.minepilot.bridge.LocalBridge;
import dev.mujobots.MujoBots;
import net.fabricmc.fabric.api.event.lifecycle.v1.*;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.Blocks;
import net.minecraft.entity.Entity;
import dev.mujobots.api.RobotRegistry;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.WorldSavePath;
import dev.mujobots.api.ControllableRobot;
import net.minecraft.util.math.*;
import java.nio.file.*;

/** Explicit development-only headless fixture; normal server startup never enables the bridge. */
public final class BridgeE2eFixture {
    private BridgeE2eFixture() {}
    public static void install() {
        if(ChampionE2eFixture.install())return;
        if(!FabricLoader.getInstance().isDevelopmentEnvironment()||!Boolean.getBoolean("minepilot.bridgeFixture"))return;
        Path stop=FabricLoader.getInstance().getGameDir().resolve("minepilot/fixture.stop");
        int[] readyTicks={-1};
        ServerLifecycleEvents.SERVER_STARTED.register(server->{
            var world=server.getOverworld();
            for(int x=0;x<48;x++)for(int z=0;z<24;z++)world.setBlockState(new BlockPos(x,-60,z),Blocks.STONE.getDefaultState());
            world.setTimeOfDay(6000);
            try {Files.deleteIfExists(stop);Files.deleteIfExists(LocalBridge.get(server).discoveryFile());}
            catch(java.io.IOException e){throw new IllegalStateException("Bridge fixture startup",e);}
            // Allow initial entity loading before migrating an older fixture without a marker.
            readyTicks[0]=0;
        });
        ServerTickEvents.END_SERVER_TICK.register(server->{
            if(readyTicks[0]>=0&&++readyTicks[0]==20) {
                var world=server.getOverworld();
                var saved=world.getEntitiesByClass(Entity.class,new Box(0,-64,0,48,64,24),e->e instanceof ControllableRobot);
                Path initialized=server.getSavePath(WorldSavePath.ROOT).resolve("minepilot/fixture.initialized");
                try {
                    if(!Files.exists(initialized)) {
                        initializeRobots(world,new Box(0,-64,0,48,64,24),new Vec3d(8.5,-59,8.5),new Vec3d(28.5,-59,8.5));
                        Files.createDirectories(initialized.getParent());
                        Files.writeString(initialized,"MinePilot T2/G1 fixture initialized; reuse saved robots on restart.\n");
                    }
                    LocalBridge.get(server).start(0);
                }
                catch(java.io.IOException e){throw new IllegalStateException("Bridge fixture startup",e);}
                MujoBots.LOGGER.info("MinePilot E2E fixture: reused {} saved robots; discovery {}; touch {} to stop",saved.size(),LocalBridge.get(server).discoveryFile(),stop);
            }
            if(Files.exists(stop))server.stop(false);
        });
    }
    static int initializeRobots(ServerWorld world,Box bounds,Vec3d first,Vec3d second) {
        var saved=world.getEntitiesByClass(Entity.class,bounds,e->e instanceof ControllableRobot);
        int spawned=0;
        if(saved.stream().noneMatch(e->RobotRegistry.id(e).equals("t2"))) {
            RobotRegistry.spawnLive(world,"t2",first,-90);spawned++;
        }
        if(saved.stream().noneMatch(e->RobotRegistry.id(e).equals("g1"))) {
            RobotRegistry.spawnLive(world,"g1",second,-90);spawned++;
        }
        return spawned;
    }
}
