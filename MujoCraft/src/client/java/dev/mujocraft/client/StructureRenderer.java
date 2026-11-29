package dev.mujocraft.client;

import dev.mujocraft.entity.StructureEntity;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.client.render.entity.EntityRendererFactory;
import net.minecraft.client.texture.SpriteAtlasTexture;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.Identifier;

final class StructureRenderer extends EntityRenderer<StructureEntity> {
    private final net.minecraft.client.render.block.BlockRenderManager blocks;

    StructureRenderer(EntityRendererFactory.Context context) {
        super(context);
        blocks = context.getBlockRenderManager();
    }

    @Override public void render(StructureEntity body, float yaw, float tickDelta, MatrixStack matrices,
                                 VertexConsumerProvider vertices, int light) {
        var structure = body.definition();
        if (structure == null) return;
        matrices.push();
        matrices.multiply(body.renderRotation(tickDelta));
        var pivot = structure.pivot();
        for (var cell : structure.cells()) {
            matrices.push();
            matrices.translate(cell.x() - pivot.x, cell.y() - pivot.y, cell.z() - pivot.z);
            blocks.renderBlockAsEntity(cell.state(), matrices, vertices, light, OverlayTexture.DEFAULT_UV);
            matrices.pop();
        }
        matrices.pop();
        super.render(body, yaw, tickDelta, matrices, vertices, light);
    }

    @Override public Identifier getTexture(StructureEntity entity) { return SpriteAtlasTexture.BLOCK_ATLAS_TEXTURE; }
}
