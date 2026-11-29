package dev.minepilot.client.drone;

import com.google.gson.JsonObject;
import dev.minepilot.client.DriveClient;
import dev.minepilot.control.DroneTakeoverPayload;
import dev.mujobots.api.client.ScriptedInput;
import dev.mujobots.drone.DroneEntity;
import dev.mujobots.drone.DronePackets;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.text.Text;
import net.minecraft.util.math.MathHelper;
import org.joml.Vector3f;
import org.lwjgl.glfw.GLFW;

import java.util.Locale;

public final class DroneClient {
    private enum View { GROUND, FPV, GIMBAL }
    private static final String PREFIX = "drone.minepilot.";
    private static final double FPV_FOV = 84;
    private static KeyBinding camera, land, acro, left, right, up, down;
    private static long token;
    private static int entityId, missingTicks;
    private static ClientWorld linkWorld;
    private static View view = View.GROUND;
    private static float fpvTilt = 23, gimbalTilt = -28, tilt, previousTilt, lastHeading;
    private static double referenceHeight;

    private DroneClient() {}

    public static void install() {
        camera = key("camera", GLFW.GLFW_KEY_V);
        land = key("land", GLFW.GLFW_KEY_K);
        acro = key("acro", GLFW.GLFW_KEY_B);
        left = key("left", GLFW.GLFW_KEY_LEFT);
        right = key("right", GLFW.GLFW_KEY_RIGHT);
        up = key("up", GLFW.GLFW_KEY_UP);
        down = key("down", GLFW.GLFW_KEY_DOWN);
        ClientPlayNetworking.registerGlobalReceiver(DronePackets.Link.ID, (packet, context) -> {
            if (packet.entityId() < 0) {
                if (token == packet.token()) reset();
            } else {
                reset();
                linkWorld = context.client().world;
                token = packet.token();
                entityId = packet.entityId();
                referenceHeight = Double.NaN;
                context.player().sendMessage(Text.translatable(PREFIX + "linked"), true);
            }
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> reset());
        ClientTickEvents.END_CLIENT_TICK.register(DroneClient::tick);
        HudRenderCallback.EVENT.register((context, counter) -> renderHud(context));
        ScriptedInput.registerObservation("droneView", DroneClient::observation);
    }

    private static KeyBinding key(String action, int code) {
        return KeyBindingHelper.registerKeyBinding(new KeyBinding("key.minepilot.drone." + action,
            InputUtil.Type.KEYSYM, code, PREFIX + "controls"));
    }

    private static void reset() {
        token = 0;
        linkWorld = null;
        missingTicks = 0;
        lastHeading = 0;
        view = View.GROUND;
    }

    public static boolean controlling() {
        return token != 0 && linkWorld != null && MinecraftClient.getInstance().world == linkWorld;
    }

    private static DroneEntity getDrone() {
        if (!controlling() || linkWorld == null) return null;
        return linkWorld.getEntityById(entityId) instanceof DroneEntity drone && !drone.isRemoved() ? drone : null;
    }

    public static boolean onboard() { return view != View.GROUND && getDrone() != null; }
    public static boolean hidesBody(net.minecraft.entity.Entity entity) {
        return view != View.GROUND && getDrone() == entity;
    }
    public static double cameraFov() { return view == View.FPV && onboard() ? FPV_FOV : 0; }

    public static void takeOver(DroneEntity drone) {
        if (ClientPlayNetworking.canSend(DroneTakeoverPayload.ID)) {
            ClientPlayNetworking.send(new DroneTakeoverPayload(drone.getId()));
        } else {
            var player = MinecraftClient.getInstance().player;
            if (player != null) player.sendMessage(Text.translatable(PREFIX + "unavailable"), true);
        }
    }

    public static void leave() {
        if (controlling() && ClientPlayNetworking.canSend(DronePackets.Input.ID)) send(DronePackets.Input.RELEASE);
        reset();
    }

    private static void tick(MinecraftClient client) {
        boolean switchCamera = pressed(camera), landing = pressed(land), switchAcro = pressed(acro);
        if (token == 0) return;
        if (!controlling() || client.player == null || !ClientPlayNetworking.canSend(DronePackets.Input.ID)) {
            reset();
            return;
        }
        DroneEntity drone = getDrone();
        if (!DriveClient.inputFocused(client) || (drone == null && ++missingTicks >= 10)) {
            leave();
            return;
        }
        if (drone != null) {
            missingTicks = 0;
            if (Double.isNaN(referenceHeight)) referenceHeight = drone.getY();
        }
        if (client.currentScreen != null || drone == null) {
            send(DronePackets.Input.HOLD);
            return;
        }
        if (switchCamera) {
            view = switch (view) {
                case GROUND -> View.FPV;
                case FPV -> View.GIMBAL;
                case GIMBAL -> View.GROUND;
            };
            tilt = previousTilt = view == View.FPV ? fpvTilt : gimbalTilt;
        }
        previousTilt = tilt;
        int tiltInput = axis(up, down);
        if (view == View.FPV) {
            fpvTilt = Math.clamp(fpvTilt + tiltInput * (1.8f / 127), -15, 65);
            tilt += (fpvTilt - tilt) * .27f;
        } else if (view == View.GIMBAL) {
            gimbalTilt = Math.clamp(gimbalTilt + tiltInput * (1.8f / 127), -88, 35);
            tilt += (gimbalTilt - tilt) * .27f;
        }
        if (landing) send(DronePackets.Input.LAND);
        else if (switchAcro) send(DronePackets.Input.ACRO);
        var options = client.options;
        ClientPlayNetworking.send(new DronePackets.Input(token, DronePackets.Input.FLY,
            axis(options.forwardKey, options.backKey), axis(options.rightKey, options.leftKey),
            axis(options.jumpKey, options.sneakKey), axis(right, left)));
    }

    private static boolean pressed(KeyBinding binding) {
        boolean pressed = false;
        while (binding.wasPressed()) pressed = true;
        return pressed;
    }

    private static byte axis(KeyBinding positive, KeyBinding negative) {
        return (byte) ((positive.isPressed() ? 127 : 0) - (negative.isPressed() ? 127 : 0));
    }

    private static void send(byte action) {
        ClientPlayNetworking.send(new DronePackets.Input(token, action, (byte) 0, (byte) 0, (byte) 0, (byte) 0));
    }

    /** Apply to vanilla Camera's quaternion and its cached axes as one render-frame update. */
    public static boolean applyCamera(net.minecraft.client.render.Camera camera, float delta,
                                      java.util.function.BiConsumer<Float, Float> angles,
                                      java.util.function.Consumer<net.minecraft.util.math.Vec3d> position) {
        DroneEntity drone = getDrone();
        if (drone == null || view == View.GROUND) return false;
        var sample = drone.renderSample(delta);
        if (sample == null) return false;
        var pose = DroneCamera.pose(sample, view == View.FPV, MathHelper.lerp(delta, previousTilt, tilt), lastHeading);
        lastHeading = pose.yaw();
        angles.accept(pose.yaw(), pose.pitch());
        position.accept(pose.position());
        var rotation = camera.getRotation().set(pose.rotation());
        rotation.transform(camera.getHorizontalPlane().set(0, 0, -1));
        rotation.transform(camera.getVerticalPlane().set(0, 1, 0));
        rotation.transform(camera.getDiagonalPlane().set(-1, 0, 0));
        return true;
    }

    private static void renderHud(DrawContext context) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.currentScreen != null || client.options.hudHidden) return;
        DroneEntity drone = getDrone();
        if (drone == null) return;
        var font = client.textRenderer;
        var mode = Text.translatable(PREFIX + "mode." + drone.mode().name().toLowerCase(Locale.ROOT));
        var name = Text.translatable(PREFIX + "view." + view.name().toLowerCase(Locale.ROOT));
        Text title = name.copy().append("  |  ").append(mode);
        double height = Double.isNaN(referenceHeight) ? 0 : drone.getY() - referenceHeight;
        Text stats = Text.literal(String.format(Locale.ROOT, "%+.1f m    %.1f m/s", height, drone.horizontalSpeed()));
        int width = Math.max(font.getWidth(title), font.getWidth(stats)) + 14;
        context.fill(10, 10, 10 + width, 39, 0xC5161E21);
        context.fill(10, 10, 12, 39, 0xFF57D6CA);
        context.drawTextWithShadow(font, title, 17, 15, 0xFFF1FAFA);
        context.drawTextWithShadow(font, stats, 17, 27, 0xFFC0DCDA);
    }

    /** Capture the actual rendered camera axes, not merely the selected mode. */
    private static JsonObject observation(MinecraftClient client) {
        if (!controlling() || client.player == null) return null;
        var result = new JsonObject();
        var cam = client.gameRenderer.getCamera();
        Vector3f rightAxis = cam.getRotation().transform(new Vector3f(1, 0, 0));
        result.addProperty("view", view.name());
        result.addProperty("cameraX", cam.getPos().x);
        result.addProperty("cameraY", cam.getPos().y);
        result.addProperty("cameraZ", cam.getPos().z);
        result.addProperty("cameraRightUp", rightAxis.y);
        result.addProperty("operatorX", client.player.getX());
        result.addProperty("operatorY", client.player.getY());
        result.addProperty("operatorZ", client.player.getZ());
        return result;
    }
}
