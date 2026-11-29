package dev.mujobots.client.drone;

import dev.mujobots.api.client.RobotViewHooks;
import dev.mujobots.drone.DroneEntity;
import dev.mujobots.drone.DroneModel;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.client.render.entity.EntityRendererFactory;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.RotationAxis;

/** Small source-built airframe model, drawn in the physical body frame. */
public final class DroneRenderer extends EntityRenderer<DroneEntity> {
    private static final Identifier ATLAS = Identifier.ofVanilla("textures/atlas/blocks.png");
    private static final BlockState FRAME = Blocks.POLISHED_DEEPSLATE.getDefaultState();
    private static final BlockState SHELL = Blocks.SMOOTH_QUARTZ.getDefaultState();
    private static final BlockState LENS = Blocks.BLACK_CONCRETE.getDefaultState();
    private static final BlockState FRONT = Blocks.CYAN_CONCRETE.getDefaultState();
    private static final BlockState REAR = Blocks.ORANGE_CONCRETE.getDefaultState();

    public DroneRenderer(EntityRendererFactory.Context context) { super(context); }

    @Override public void render(DroneEntity drone, float yaw, float delta, MatrixStack matrices,
                                 VertexConsumerProvider vertices, int light) {
        var sample = drone.renderSample(delta);
        if (sample == null || RobotViewHooks.hideBody(drone)) return;
        matrices.push();
        matrices.translate(sample.rootX() - MathHelper.lerp(delta, drone.lastRenderX, drone.getX()),
            sample.rootY() - MathHelper.lerp(delta, drone.lastRenderY, drone.getY()),
            sample.rootZ() - MathHelper.lerp(delta, drone.lastRenderZ, drone.getZ()));
        matrices.multiply(sample.rotation(0));
        part(matrices, vertices, light, FRAME, 0, 0, 0, .172, .066, .24);
        part(matrices, vertices, light, SHELL, 0, .043, -.008, .145, .025, .185);
        part(matrices, vertices, light, FRONT, 0, -.011, -.12, .095, .05, .028);
        var lens = DroneModel.CAMERA_OFFSET;
        part(matrices, vertices, light, LENS, lens.x, lens.y, lens.z + .01, .038, .038, .018);
        for (int sign : new int[]{-1, 1}) {
            part(matrices, vertices, light, FRAME, sign * .075, -.101, 0, .04, .028, .27);
            part(matrices, vertices, light, FRAME, sign * .075, -.064, .075, .022, .068, .022);
            part(matrices, vertices, light, FRAME, sign * .075, -.064, -.075, .022, .068, .022);
        }
        for (int i = 0; i < 4; i++) {
            double x = DroneModel.ARM * DroneModel.xSign(i), z = -DroneModel.ARM * DroneModel.forwardSign(i);
            matrices.push();
            matrices.translate(x / 2, .002, z / 2);
            matrices.multiply(RotationAxis.POSITIVE_Y.rotation((float) Math.atan2(x, z)));
            part(matrices, vertices, light, FRAME, 0, 0, 0, .032, .032, Math.hypot(x, z));
            matrices.pop();
            part(matrices, vertices, light, i < 2 ? FRONT : REAR, x, .013, z, .059, .045, .059);
            matrices.push();
            matrices.translate(x, .044, z);
            float phase = (float) (((drone.getWorld().getTime() + delta) * 29 * DroneModel.reactionSign(i)) % 360);
            matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(30 * i + (drone.rotorFraction(i) > .04 ? phase : 0)));
            part(matrices, vertices, light, LENS, 0, 0, 0, .166, .008, .024);
            part(matrices, vertices, light, SHELL, .073, 0, 0, .019, .009, .024);
            part(matrices, vertices, light, SHELL, -.073, 0, 0, .019, .009, .024);
            matrices.pop();
        }
        matrices.pop();
        super.render(drone, yaw, delta, matrices, vertices, light);
    }

    private static void part(MatrixStack matrices, VertexConsumerProvider vertices, int light, BlockState block,
                             double x, double y, double z, double w, double h, double d) {
        matrices.push();
        matrices.translate(x - w / 2, y - h / 2, z - d / 2);
        matrices.scale((float) w, (float) h, (float) d);
        MinecraftClient.getInstance().getBlockRenderManager().renderBlockAsEntity(
            block, matrices, vertices, light, OverlayTexture.DEFAULT_UV);
        matrices.pop();
    }

    @Override public Identifier getTexture(DroneEntity drone) { return ATLAS; }
}
