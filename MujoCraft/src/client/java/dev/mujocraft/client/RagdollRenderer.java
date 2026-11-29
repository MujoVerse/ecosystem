package dev.mujocraft.client;

import dev.mujocraft.entity.RagdollEntity;
import dev.mujocraft.entity.RagdollEntity.Link;
import net.minecraft.client.model.ModelData;
import net.minecraft.client.model.ModelPart;
import net.minecraft.client.model.ModelPartBuilder;
import net.minecraft.client.model.ModelTransform;
import net.minecraft.client.model.TexturedModelData;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.client.render.entity.EntityRendererFactory;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.Identifier;

final class RagdollRenderer extends EntityRenderer<RagdollEntity> {
    private static final Identifier TEXTURE = Identifier.ofVanilla("textures/entity/player/wide/steve.png");
    private static final Link[] LINKS = Link.values();
    private final ModelPart model;

    RagdollRenderer(EntityRendererFactory.Context context) {
        super(context);
        var data = new ModelData();
        for (Link link : LINKS) {
            data.getRoot().addChild(link.name(), ModelPartBuilder.create().uv(link.u, link.v)
                .cuboid(-link.width / 2f, link.top, -link.depth / 2f, link.width, link.height, link.depth),
                ModelTransform.NONE);
        }
        model = TexturedModelData.of(data, 64, 64).createModel();
        shadowRadius = .25f;
    }

    @Override public void render(RagdollEntity entity, float yaw, float delta, MatrixStack matrices,
                                 VertexConsumerProvider vertices, int light) {
        var consumer = vertices.getBuffer(RenderLayer.getEntityCutoutNoCull(TEXTURE));
        for (Link link : LINKS) {
            var pose = entity.pose(link, delta);
            if (pose == null) continue;
            matrices.push();
            matrices.translate(pose.offset().x, pose.offset().y, pose.offset().z);
            matrices.multiply(pose.rotation());
            matrices.scale(1, -1, 1);
            model.getChild(link.name()).render(matrices, consumer, light, OverlayTexture.DEFAULT_UV);
            matrices.pop();
        }
        super.render(entity, yaw, delta, matrices, vertices, light);
    }

    @Override public Identifier getTexture(RagdollEntity entity) { return TEXTURE; }
}
