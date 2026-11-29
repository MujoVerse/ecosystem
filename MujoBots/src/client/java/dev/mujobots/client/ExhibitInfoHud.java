package dev.mujobots.client;

import dev.mujobots.exhibit.ExhibitEntity;
import dev.mujobots.exhibit.ExhibitLibrary;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** Info card for the exhibit under the crosshair (up to 12 blocks), in any world. */
public final class ExhibitInfoHud {
    private static final double RANGE = 12;
    private static final int PANEL = 0xD0101418, ACCENT = 0xFF20B2AA;

    private ExhibitInfoHud() {}

    public static void install() {
        HudRenderCallback.EVENT.register((context, tickCounter) -> render(context));
    }

    private static Optional<ExhibitEntity> target(MinecraftClient client) {
        if (client.player == null || client.world == null || client.options.hudHidden) return Optional.empty();
        Vec3d eye = client.player.getCameraPosVec(1f), end = eye.add(client.player.getRotationVec(1f).multiply(RANGE));
        ExhibitEntity best = null;
        double bestDistance = Double.MAX_VALUE;
        Box search = new Box(eye, end).expand(1);
        for (ExhibitEntity exhibit : client.world.getEntitiesByClass(ExhibitEntity.class, search, e -> e.robot() != null)) {
            Optional<Vec3d> hit = exhibit.getBoundingBox().raycast(eye, end);
            if (hit.isPresent() && hit.get().squaredDistanceTo(eye) < bestDistance) {
                bestDistance = hit.get().squaredDistanceTo(eye);
                best = exhibit;
            }
        }
        if (best == null) return Optional.empty();
        // Respect walls: a block between the eye and the exhibit hides the card.
        var blockHit = client.world.raycast(new net.minecraft.world.RaycastContext(eye, end,
            net.minecraft.world.RaycastContext.ShapeType.VISUAL, net.minecraft.world.RaycastContext.FluidHandling.NONE, client.player));
        if (blockHit.getPos().squaredDistanceTo(eye) + 1e-3 < bestDistance) return Optional.empty();
        return Optional.of(best);
    }

    public static Text clipName(ExhibitLibrary.Clip clip) {
        return Text.translatableWithFallback("exhibit.mujobots.clip." + clip.key(), clip.label());
    }

    private static void render(DrawContext context) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.currentScreen != null) return;
        Optional<ExhibitEntity> found = target(client);
        if (found.isEmpty()) return;
        ExhibitEntity exhibit = found.get();
        ExhibitLibrary.Robot robot = exhibit.robot();
        ExhibitLibrary.Clip clip = exhibit.clip();
        var text = client.textRenderer;
        Text title = Text.translatable("exhibit.mujobots." + robot.id()).formatted(Formatting.BOLD);
        Text maker = Text.literal(robot.maker() + (robot.year() == null ? "" : " · " + robot.year())).formatted(Formatting.GRAY);
        Text specs = Text.translatable("exhibit.mujobots.card.specs",
            Text.translatable("exhibit.mujobots.category." + robot.category()), robot.dof(),
            String.format(Locale.ROOT, "%.2f", robot.height() * exhibit.scale()));
        Text motion = Text.literal("▶ ").append(clip == null ? Text.literal("-") : clipName(clip)).append(exhibit.paused() ? "  ⏸" : "")
            .formatted(Formatting.AQUA);
        Text license = Text.translatable("exhibit.mujobots.card.license", robot.license()).formatted(Formatting.GRAY);
        Text hint = Text.translatable("exhibit.mujobots.hint").formatted(Formatting.GRAY);
        List<Text> lines = List.of(maker, specs, motion, license, hint);
        int width = text.getWidth(title);
        for (Text line : lines) width = Math.max(width, text.getWidth(line));
        int x = context.getScaledWindowWidth() - width - 16, y = 12, height = 18 + lines.size() * 11;
        context.fill(x - 6, y - 6, x + width + 6, y + height, PANEL);
        context.fill(x - 6, y - 6, x - 4, y + height, ACCENT);
        context.drawTextWithShadow(text, title, x, y, 0xFFFFFFFF);
        int line = y + 14;
        for (Text value : lines) {
            context.drawTextWithShadow(text, value, x, line, 0xFFDDE3EA);
            line += 11;
        }
    }
}
