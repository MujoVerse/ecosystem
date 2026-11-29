package dev.mujocraft.client;

import dev.mujocraft.MujoCraft;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;

public final class MujoCraftClient implements ClientModInitializer {
    @Override public void onInitializeClient() {
        EntityRendererRegistry.register(MujoCraft.STRUCTURE, StructureRenderer::new);
        EntityRendererRegistry.register(MujoCraft.RAGDOLL, RagdollRenderer::new);
        ClientEntityCollisions.init();
        String smoke = System.getProperty("mujocraft.clientSmoke");
        if (smoke != null) ClientSmoke.install(smoke);
        String entityProof = System.getProperty("mujocraft.entityProof");
        if (entityProof != null) EntityCollisionProof.install(entityProof);
    }
}
