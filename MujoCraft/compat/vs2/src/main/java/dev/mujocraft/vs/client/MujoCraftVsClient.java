package dev.mujocraft.vs.client;

import dev.mujocraft.vs.MujoCraftVs;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.resource.DataConfiguration;
import net.minecraft.world.Difficulty;
import net.minecraft.world.GameMode;
import net.minecraft.world.GameRules;
import net.minecraft.world.gen.GeneratorOptions;
import net.minecraft.world.gen.WorldPresets;
import net.minecraft.world.level.LevelInfo;

/**
 * Development launcher support, active only when scripts/launch-client.py passes
 * {@code -Dmujocraft.vs.demoWorld}: opens (or creates) that isolated flat creative save,
 * optionally builds the demo and optionally runs the scripted screenshot capture.
 */
public final class MujoCraftVsClient implements ClientModInitializer {
    private static final long DEMO_SEED = 20261109L;
    private String world;
    private boolean opened, demoSent;
    private int ticksInWorld;
    private ClientCapture capture;

    @Override public void onInitializeClient() {
        world = System.getProperty("mujocraft.vs.demoWorld");
        if (world == null || world.isBlank()) return;
        if (Boolean.getBoolean("mujocraft.vs.clientCapture")) capture = new ClientCapture();
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void tick(MinecraftClient client) {
        if (capture != null) capture.beforeWorld(client);
        if (!opened) {
            // The title screen already exists behind the resource-reload overlay; opening a world before the
            // reload finishes renders with unloaded shaders (NPE in WorldRenderer). Wait for the overlay.
            if (!(client.currentScreen instanceof TitleScreen title) || client.getOverlay() != null) return;
            opened = true;
            if (client.getLevelStorage().levelExists(world)) {
                MujoCraftVs.LOGGER.info("Opening isolated demo save '{}'", world);
                client.createIntegratedServerLoader().start(title, world);
            } else {
                MujoCraftVs.LOGGER.info("Creating isolated flat demo save '{}'", world);
                LevelInfo info = new LevelInfo(world, GameMode.CREATIVE, false, Difficulty.PEACEFUL, true,
                    new GameRules(), DataConfiguration.SAFE_MODE);
                client.createIntegratedServerLoader().createAndStart(world, info, new GeneratorOptions(DEMO_SEED, false, false),
                    registries -> registries.get(RegistryKeys.WORLD_PRESET).entryOf(WorldPresets.FLAT).value()
                        .createDimensionsRegistryHolder());
            }
            return;
        }
        if (client.world == null || client.player == null || client.getServer() == null) return;
        ticksInWorld++;
        if (!demoSent && Boolean.getBoolean("mujocraft.vs.autoDemo")) {
            if (ticksInWorld == 40) {
                for (String command : new String[] {"gamerule doDaylightCycle false", "gamerule doWeatherCycle false",
                    "gamerule doMobSpawning false", "time set 6000", "weather clear", "tp @s 0.5 -60 0.5 180 0"}) {
                    client.player.networkHandler.sendChatCommand(command);
                }
            }
            if (ticksInWorld == 60) {
                client.player.networkHandler.sendChatCommand("mujocraft_vs demo all");
                demoSent = true;
            }
        }
        if (capture != null && demoSent) capture.tick(client);
    }
}
