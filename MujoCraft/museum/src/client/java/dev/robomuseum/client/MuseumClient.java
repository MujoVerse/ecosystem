package dev.robomuseum.client;

import dev.robomuseum.RoboMuseum;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;

public final class MuseumClient implements ClientModInitializer {
    @Override public void onInitializeClient(){
        EntityRendererRegistry.register(RoboMuseum.REPLAY,ReplayRenderer::new);
        String check=System.getProperty("museum.check");
        if(check!=null)MuseumCheck.install(check);
    }
}
