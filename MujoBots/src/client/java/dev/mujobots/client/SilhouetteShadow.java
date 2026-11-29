package dev.mujobots.client;

import dev.mujobots.render.PoseTimeline;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.Entity;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.LightType;
import net.minecraft.world.World;
import org.joml.Matrix3f;
import org.joml.Quaternionf;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Projected silhouette shadow for articulated robots in the vanilla renderer.
 *
 * <p>The current pose's triangles are projected along the sun (or straight down
 * indoors) onto the ground plane and rasterised on the CPU into a small soft-edged
 * mask texture, which is then laid over the actual block tops under the robot.
 * One mask per robot means overlapping parts never double-darken. Iris shader
 * packs and RTX Remix cast real shadows, so callers skip this in portable mode.
 */
public final class SilhouetteShadow {
    /** One posed part: body-frame triangle corners (x,y,z,nx,ny,nz per corner) and its body index. */
    public record Part(float[] corners, int body) {}

    private static final int SIZE = 96, PAD = 3;
    private static final float MIN_ELEVATION = (float) Math.toRadians(50);
    private static final int MAX_CACHED = 64;
    private static final long PROXY_TRIANGLES = 24000;
    private static final Map<Integer, Mask> MASKS = new HashMap<>();
    private static int nextId;

    private static final class Mask {
        final NativeImageBackedTexture texture = new NativeImageBackedTexture(SIZE, SIZE, true);
        final Identifier id = Identifier.of("mujobots", "dynamic/silhouette_" + nextId++);
        final float[] coverage = new float[SIZE * SIZE], blurred = new float[SIZE * SIZE];
        float[] projected = new float[0];
        /** World-space corner of the mask, so a mask computed at one tick stays put while the origin interpolates. */
        double wu0, wv0;
        float extent;
        long key = Long.MIN_VALUE;
        int lastUsedTick;
        Mask() {
            MinecraftClient.getInstance().getTextureManager().registerTexture(id, texture);
            texture.setFilter(true, false);
        }
        void close() { MinecraftClient.getInstance().getTextureManager().destroyTexture(id); }
    }

    private SilhouetteShadow() {}

    /**
     * Draws the shadow at the entity origin (matrices un-rotated, entity feet at 0).
     *
     * @param yawDegrees model yaw applied after {@code scale}; root/link poses follow
     * @param poseKey    changes whenever the pose changes (e.g. quantised clip frame)
     */
    /** Decimated copies (every k-th triangle) so one robot's shadow stays under a triangle budget. */
    public static List<Part> proxies(List<float[]> corners, int[] bodies) { return proxies(corners, bodies, PROXY_TRIANGLES); }

    public static List<Part> proxies(List<float[]> corners, int[] bodies, long budget) {
        long triangles = 0;
        for (float[] c : corners) triangles += c.length / 18;
        int stride = (int) Math.max(1, (triangles + budget - 1) / budget);
        java.util.ArrayList<Part> parts = new java.util.ArrayList<>();
        for (int i = 0; i < corners.size(); i++) {
            float[] c = corners.get(i);
            if (stride == 1) { parts.add(new Part(c, bodies[i])); continue; }
            int kept = (c.length / 18 + stride - 1) / stride;
            float[] proxy = new float[kept * 18];
            for (int t = 0, k = 0; t < c.length / 18; t += stride, k++) System.arraycopy(c, t * 18, proxy, k * 18, 18);
            parts.add(new Part(proxy, bodies[i]));
        }
        return List.copyOf(parts);
    }

    /**
     * @param origin    world position of the matrices' origin (lerped entity position)
     * @param rootShift added to the sample root before the yaw/scale transform:
     *                  zero for entity-relative poses, {@code -origin} for world-absolute poses
     */
    public static void draw(Entity entity, net.minecraft.util.math.Vec3d origin, PoseTimeline.Sample sample,
                            net.minecraft.util.math.Vec3d rootShift, List<Part> parts, float yawDegrees, float scale,
                            long poseKey, float delta, MatrixStack matrices, VertexConsumerProvider providers) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (entity.isInvisible() || !client.options.getEntityShadows().getValue()) return;
        World world = entity.getWorld();
        BlockPos feet = BlockPos.ofFloored(origin);
        double ground = groundTop(world, origin.x, origin.y, origin.z);
        if (Double.isNaN(ground)) return;
        float groundRel = (float) (ground - origin.y);

        // Light: sun or moon, flattened to at least MIN_ELEVATION; vertical where the sky is not visible.
        int sky = world.getLightLevel(LightType.SKY, feet.up());
        float angle = world.getSkyAngleRadians(delta);
        float sunX = -MathHelper.sin(angle), sunY = MathHelper.cos(angle);
        boolean night = sunY < 0;
        if (night) { sunX = -sunX; sunY = -sunY; }
        float elevation = (float) Math.atan2(sunY, Math.abs(sunX));
        if (elevation < MIN_ELEVATION) elevation = MIN_ELEVATION;
        float skyWeight = MathHelper.clamp((sky - 6) / 8f, 0, 1);
        float slope = (float) (Math.signum(-sunX) / Math.tan(elevation)) * skyWeight; // ground offset per metre of height
        float strength = (night ? .35f : .62f) * (.45f + .55f * skyWeight);

        Mask mask = MASKS.computeIfAbsent(entity.getId(), id -> new Mask());
        mask.lastUsedTick = (int) world.getTime();
        long key = poseKey * 31 + Math.round(slope * 40) * 7919L + Math.round(groundRel * 100) + Float.floatToIntBits(yawDegrees);
        if (key != mask.key) {
            rasterise(mask, origin, sample, rootShift, parts, yawDegrees, scale, groundRel, slope);
            mask.key = key;
        }
        if (mask.extent <= 0) return;
        VertexConsumer out = providers.getBuffer(RenderLayer.getEntityShadow(mask.id));
        layOnBlocks(world, origin, mask, groundRel, strength, matrices, out);
        if (MASKS.size() > MAX_CACHED) evict((int) world.getTime());
    }

    /** Highest collision top at or below the feet, searching 3 blocks down. */
    private static double groundTop(World world, double x, double y, double z) {
        BlockPos.Mutable pos = new BlockPos.Mutable();
        for (int by = MathHelper.floor(y + .01); by >= MathHelper.floor(y) - 3; by--) {
            pos.set(MathHelper.floor(x), by, MathHelper.floor(z));
            var shape = world.getBlockState(pos).getCollisionShape(world, pos);
            if (shape.isEmpty()) continue;
            double top = by + shape.getMax(net.minecraft.util.math.Direction.Axis.Y);
            if (top <= y + .01) return top;
        }
        return Double.NaN;
    }

    private static void rasterise(Mask mask, net.minecraft.util.math.Vec3d origin, PoseTimeline.Sample sample, net.minecraft.util.math.Vec3d rootShift,
                                  List<Part> parts, float yaw, float scale, float groundRel, float slope) {
        int corners = 0;
        for (Part part : parts) corners += part.corners.length / 6;
        if (mask.projected.length < corners * 2) mask.projected = new float[corners * 2];
        float[] p = mask.projected;
        // Model space -> entity-relative world: R_yaw * scale * (root + link + Q v).
        float yawRad = (float) Math.toRadians(-(yaw + 90f));
        float cy = MathHelper.cos(yawRad), sy = MathHelper.sin(yawRad);
        float minU = Float.MAX_VALUE, minV = Float.MAX_VALUE, maxU = -Float.MAX_VALUE, maxV = -Float.MAX_VALUE;
        Matrix3f r = new Matrix3f();
        int w = 0;
        for (Part part : parts) {
            float[] link = sample.linkPosition(part.body);
            Quaternionf q = sample.rotation(part.body);
            r.set(q);
            float lx = (float) (sample.rootX() + rootShift.x) + link[0], ly = (float) (sample.rootY() + rootShift.y) + link[1],
                lz = (float) (sample.rootZ() + rootShift.z) + link[2];
            float[] c = part.corners;
            for (int i = 0; i < c.length; i += 6) {
                float x = r.m00 * c[i] + r.m10 * c[i + 1] + r.m20 * c[i + 2] + lx;
                float y = r.m01 * c[i] + r.m11 * c[i + 1] + r.m21 * c[i + 2] + ly;
                float z = r.m02 * c[i] + r.m12 * c[i + 1] + r.m22 * c[i + 2] + lz;
                float wx = scale * (cy * x + sy * z), wy = scale * y, wz = scale * (-sy * x + cy * z);
                float height = Math.max(0, wy - groundRel);
                float u = wx + slope * height, v = wz;
                p[w++] = u; p[w++] = v;
                if (u < minU) minU = u; if (u > maxU) maxU = u;
                if (v < minV) minV = v; if (v > maxV) maxV = v;
            }
        }
        if (w == 0) { mask.extent = 0; return; }
        float extent = Math.max(maxU - minU, maxV - minV);
        float texel = extent / (SIZE - 2 * PAD);
        extent = texel * SIZE;
        float u0 = (minU + maxU) / 2 - extent / 2, v0 = (minV + maxV) / 2 - extent / 2;
        mask.wu0 = origin.x + u0;
        mask.wv0 = origin.z + v0;
        mask.extent = extent;
        java.util.Arrays.fill(mask.coverage, 0);
        float inv = 1 / texel;
        for (int i = 0; i + 5 < w; i += 6) {
            fill(mask.coverage, (p[i] - u0) * inv, (p[i + 1] - v0) * inv, (p[i + 2] - u0) * inv,
                (p[i + 3] - v0) * inv, (p[i + 4] - u0) * inv, (p[i + 5] - v0) * inv);
        }
        blur(mask.coverage, mask.blurred);
        NativeImage image = mask.texture.getImage();
        for (int y = 0; y < SIZE; y++) for (int x = 0; x < SIZE; x++) {
            int alpha = Math.round(255 * Math.min(1, mask.blurred[y * SIZE + x]));
            image.setColor(x, y, alpha << 24);
        }
        mask.texture.upload();
    }

    /** Binary triangle fill by texel-centre barycentric test; sub-texel triangles mark their centroid. */
    private static void fill(float[] grid, float x0, float y0, float x1, float y1, float x2, float y2) {
        int minX = Math.max(0, (int) Math.floor(Math.min(x0, Math.min(x1, x2))));
        int maxX = Math.min(SIZE - 1, (int) Math.ceil(Math.max(x0, Math.max(x1, x2))));
        int minY = Math.max(0, (int) Math.floor(Math.min(y0, Math.min(y1, y2))));
        int maxY = Math.min(SIZE - 1, (int) Math.ceil(Math.max(y0, Math.max(y1, y2))));
        float area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0);
        if (Math.abs(area) < 1f || maxX - minX < 1 && maxY - minY < 1) {
            int cx = (int) ((x0 + x1 + x2) / 3), cy = (int) ((y0 + y1 + y2) / 3);
            if (cx >= 0 && cy >= 0 && cx < SIZE && cy < SIZE) grid[cy * SIZE + cx] = 1;
            if (Math.abs(area) < 1e-6f) return;
        }
        float inv = 1 / area;
        for (int y = minY; y <= maxY; y++) {
            float py = y + .5f;
            for (int x = minX; x <= maxX; x++) {
                float px = x + .5f;
                float a = ((x1 - px) * (y2 - py) - (x2 - px) * (y1 - py)) * inv;
                float b = ((x2 - px) * (y0 - py) - (x0 - px) * (y2 - py)) * inv;
                if (a >= 0 && b >= 0 && a + b <= 1) grid[y * SIZE + x] = 1;
            }
        }
    }

    /** Two-pass 5-tap box blur: soft penumbra at ~2 texels. */
    private static void blur(float[] source, float[] target) {
        float[] temp = new float[SIZE * SIZE];
        for (int y = 0; y < SIZE; y++) for (int x = 0; x < SIZE; x++) {
            float sum = 0;
            for (int k = -2; k <= 2; k++) sum += source[y * SIZE + MathHelper.clamp(x + k, 0, SIZE - 1)];
            temp[y * SIZE + x] = sum / 5;
        }
        for (int y = 0; y < SIZE; y++) for (int x = 0; x < SIZE; x++) {
            float sum = 0;
            for (int k = -2; k <= 2; k++) sum += temp[MathHelper.clamp(y + k, 0, SIZE - 1) * SIZE + x];
            target[y * SIZE + x] = sum / 5;
        }
    }

    /** Lays the mask on every block top inside its rectangle, like vanilla shadows (handles steps). */
    private static void layOnBlocks(World world, net.minecraft.util.math.Vec3d origin, Mask mask, float groundRel, float strength,
                                    MatrixStack matrices, VertexConsumer out) {
        double ex = origin.x, ey = origin.y, ez = origin.z;
        double ax = mask.wu0, az = mask.wv0, bx = ax + mask.extent, bz = az + mask.extent;
        BlockPos.Mutable pos = new BlockPos.Mutable();
        MatrixStack.Entry entry = matrices.peek();
        for (int x = MathHelper.floor(ax); x <= MathHelper.floor(bx); x++) {
            for (int z = MathHelper.floor(az); z <= MathHelper.floor(bz); z++) {
                for (int y = MathHelper.floor(ey + groundRel - 1.5); y <= MathHelper.floor(ey + groundRel + .01); y++) {
                    pos.set(x, y, z);
                    for (var box : world.getBlockState(pos).getCollisionShape(world, pos).getBoundingBoxes()) {
                        double top = y + box.maxY;
                        if (top > ey + groundRel + .01) continue;
                        if (!world.getBlockState(pos.up()).getCollisionShape(world, pos.up()).isEmpty() && box.maxY >= 1) continue;
                        double x0 = Math.max(ax, x + box.minX), x1 = Math.min(bx, x + box.maxX);
                        double z0 = Math.max(az, z + box.minZ), z1 = Math.min(bz, z + box.maxZ);
                        if (x0 >= x1 || z0 >= z1) continue;
                        float fade = (float) Math.max(0, 1 - (ey + groundRel - top) / 1.5);
                        float light = world.getLightLevel(pos.up()) / 15f;
                        float opacity = strength * fade * (.35f + .65f * light);
                        if (opacity <= .01f) continue;
                        float h = (float) (top - ey + .003);
                        quad(out, entry, mask, (float) (x0 - ex), (float) (x1 - ex), (float) (z0 - ez), (float) (z1 - ez), h, opacity,
                            (float) (ex - mask.wu0), (float) (ez - mask.wv0));
                    }
                }
            }
        }
    }

    /** {@code du, dv}: origin minus mask corner, converting origin-relative x/z to mask UVs. */
    private static void quad(VertexConsumer out, MatrixStack.Entry entry, Mask mask, float x0, float x1, float z0, float z1,
                             float y, float opacity, float du, float dv) {
        vertex(out, entry, mask, x0, y, z0, opacity, du, dv);
        vertex(out, entry, mask, x0, y, z1, opacity, du, dv);
        vertex(out, entry, mask, x1, y, z1, opacity, du, dv);
        vertex(out, entry, mask, x1, y, z0, opacity, du, dv);
    }

    private static void vertex(VertexConsumer out, MatrixStack.Entry entry, Mask mask, float x, float y, float z, float opacity,
                               float du, float dv) {
        float u = (x + du) / mask.extent, v = (z + dv) / mask.extent;
        out.vertex(entry, x, y, z).color(1f, 1f, 1f, opacity).texture(u, v)
            .overlay(OverlayTexture.DEFAULT_UV).light(15728880).normal(entry, 0, 1, 0);
    }

    /** Drop masks of entities not drawn recently (unloaded, out of view). */
    private static void evict(int now) {
        Iterator<Map.Entry<Integer, Mask>> it = MASKS.entrySet().iterator();
        while (it.hasNext()) {
            var e = it.next();
            if (now - e.getValue().lastUsedTick > 100) { e.getValue().close(); it.remove(); }
        }
    }

    public static void remove(int entityId) {
        Mask mask = MASKS.remove(entityId);
        if (mask != null) mask.close();
    }

    /** Pose key for physics robots: one update per tick nearby, every 4 ticks beyond 24 blocks. */
    public static long liveKey(Entity entity) {
        var camera = MinecraftClient.getInstance().gameRenderer.getCamera().getPos();
        long tick = entity.getWorld().getTime();
        return entity.squaredDistanceTo(camera) > 24 * 24 ? tick / 4 : tick;
    }

    public static void clear() {
        MASKS.values().forEach(Mask::close);
        MASKS.clear();
    }
}
