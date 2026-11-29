package dev.mujobots.client;

import dev.mujobots.MujoBots;
import dev.mujobots.render.PoseSynchronizer;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientEntityEvents;
import net.fabricmc.fabric.api.client.rendering.v1.CoreShaderRegistrationCallback;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.util.Identifier;

public final class MujoBotsClient implements ClientModInitializer {
    @Override public void onInitializeClient() {
        CoreShaderRegistrationCallback.EVENT.register(context -> context.register(Identifier.of("mujobots", "robot"),
            VertexFormats.POSITION_TEXTURE_COLOR_NORMAL, program -> {
                RobotRenderer.clearMeshes(); RobotRenderer.shader = program;
                ExhibitRenderer.clearMeshes(); ExhibitRenderer.shader = program;
            }));
        EntityRendererRegistry.register(MujoBots.ROBOT, RobotRenderer::new);
        EntityRendererRegistry.register(MujoBots.BALL, FootballBallRenderer::new);
        EntityRendererRegistry.register(dev.mujobots.exhibit.ExhibitContent.EXHIBIT, ExhibitRenderer::new);
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> { RobotRenderer.clearMeshes(); ExhibitRenderer.clearMeshes(); SilhouetteShadow.clear(); });
        ExhibitInfoHud.install();
        RobotCatalogueScreen.install();
        RobotRemoteClient.install();
        EntityRendererRegistry.register(dev.mujobots.drone.DroneControl.TYPE, dev.mujobots.client.drone.DroneRenderer::new);
        RobotCapsuleRenderer.install();
        ClientEntityEvents.ENTITY_UNLOAD.register((entity, world) -> {
            PoseSynchronizer.remove(world,entity.getUuid());
            SilhouetteShadow.remove(entity.getId());
        });
        String script = System.getProperty("mujobots.clientScript");
        if (script != null) ClientScript.install(script);
        String smoke = System.getProperty("mujobots.clientSmoke");
        if (smoke != null) ClientSmoke.install(smoke);
        if (Boolean.getBoolean("mujobots.g1ClientSmoke")) G1ClientSmoke.install();
        if (Boolean.getBoolean("mujobots.g1FootballClientSmoke")) G1FootballClientSmoke.install();
    }
}
