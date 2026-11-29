package dev.mujobots.drone;

import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import net.minecraft.command.argument.EntityArgumentType;
import net.minecraft.command.argument.Vec3ArgumentType;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.text.Text;
import net.minecraft.util.math.Vec3d;

import java.io.IOException;

import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;

public final class DroneCommands {
    private static final SimpleCommandExceptionType NOT_DRONE =
        new SimpleCommandExceptionType(Text.translatable("drone.mujobots.not_drone"));

    private DroneCommands() {}

    public static LiteralArgumentBuilder<ServerCommandSource> command() {
        return literal("drone")
            .then(literal("spawn").then(argument("surface", Vec3ArgumentType.vec3()).executes(c -> {
                var source = c.getSource();
                Vec3d surface = Vec3ArgumentType.getVec3(c, "surface");
                var drone = DroneEntity.deploy(source.getWorld(), surface, source.getRotation().y);
                if (drone == null) return error(c, "placement");
                source.sendFeedback(() -> Text.translatable("drone.mujobots.spawned", drone.getUuidAsString()), false);
                return 1;
            })))
            .then(literal("motors").then(argument("drone", EntityArgumentType.entity())
                .then(argument("fl", DoubleArgumentType.doubleArg(0, 1))
                    .then(argument("fr", DoubleArgumentType.doubleArg(0, 1))
                        .then(argument("rr", DoubleArgumentType.doubleArg(0, 1))
                            .then(argument("rl", DoubleArgumentType.doubleArg(0, 1))
                                .then(argument("ticks", IntegerArgumentType.integer(1, 200)).executes(DroneCommands::motors))))))))
            .then(literal("disarm").then(argument("drone", EntityArgumentType.entity()).executes(c -> {
                DroneEntity drone = target(c);
                if (drone.linked()) return error(c, "busy");
                drone.flight().off();
                return 1;
            })))
            .then(literal("record").then(argument("drone", EntityArgumentType.entity())
                .then(literal("start").executes(c -> {
                    if (!target(c).startTrace()) return error(c, "already_recording");
                    c.getSource().sendFeedback(() -> Text.translatable("drone.mujobots.recording"), false);
                    return 1;
                }))
                .then(literal("stop").executes(c -> {
                    try {
                        var output = target(c).stopTrace();
                        if (output == null) return error(c, "not_recording");
                        c.getSource().sendFeedback(() -> Text.translatable("drone.mujobots.saved", output), false);
                        return 1;
                    } catch (IOException failure) {
                        c.getSource().sendError(Text.literal(failure.toString()));
                        return 0;
                    }
                }))));
    }

    private static int motors(CommandContext<ServerCommandSource> context) throws CommandSyntaxException {
        DroneEntity drone = target(context);
        if (drone.linked() || drone.mode() == Quadrotor.Mode.LAND) return error(context, "busy");
        var fractions = new double[] { axis(context, "fl"), axis(context, "fr"), axis(context, "rr"), axis(context, "rl") };
        drone.flight().raw(fractions, 25 * IntegerArgumentType.getInteger(context, "ticks"));
        return 1;
    }

    private static double axis(CommandContext<ServerCommandSource> context, String name) {
        return DoubleArgumentType.getDouble(context, name);
    }

    private static DroneEntity target(CommandContext<ServerCommandSource> context) throws CommandSyntaxException {
        if (EntityArgumentType.getEntity(context, "drone") instanceof DroneEntity drone && !drone.isRemoved()
            && drone.getWorld() == context.getSource().getWorld()) return drone;
        throw NOT_DRONE.create();
    }

    private static int error(CommandContext<ServerCommandSource> context, String reason) {
        context.getSource().sendError(Text.translatable("drone.mujobots." + reason));
        return 0;
    }
}
