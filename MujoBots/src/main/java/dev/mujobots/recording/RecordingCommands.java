package dev.mujobots.recording;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import dev.mujobots.api.ControllableRobot;
import dev.mujobots.api.PhysicalRobot;
import net.minecraft.command.argument.EntityArgumentType;
import net.minecraft.entity.Entity;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.text.Text;
import net.minecraft.util.math.Box;

import java.io.IOException;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

public final class RecordingCommands {
    private RecordingCommands() {}

    public static LiteralArgumentBuilder<ServerCommandSource> command() {
        var record = CommandManager.literal("record").requires(source -> source.hasPermissionLevel(2));
        for (String operation : List.of("start", "stop")) {
            record.then(CommandManager.literal(operation)
                .executes(c -> run(c.getSource(), operation, List.of(nearest(c.getSource()))))
                .then(CommandManager.argument("robots", EntityArgumentType.entities())
                    .executes(c -> run(c.getSource(), operation, EntityArgumentType.getEntities(c, "robots")))));
        }
        return record.then(CommandManager.literal("list").executes(c -> {
            List<String> recordings = RobotRecordings.list(c.getSource().getServer());
            c.getSource().sendFeedback(() -> Text.literal(recordings.isEmpty() ? "No active recordings" : String.join("\n", recordings)), false);
            return recordings.size();
        }));
    }

    private static Entity nearest(ServerCommandSource source) throws CommandSyntaxException {
        return source.getWorld().getOtherEntities(null, new Box(source.getPosition(), source.getPosition()).expand(64),
                entity -> entity instanceof ControllableRobot && entity instanceof PhysicalRobot && dev.mujobots.MujoBots.packAvailable(entity) && entity.squaredDistanceTo(source.getPosition()) <= 64 * 64)
            .stream().min(Comparator.comparingDouble(entity -> entity.squaredDistanceTo(source.getPosition())))
            .orElseThrow(() -> error("No physical controllable robot within 64 m"));
    }

    private static int run(ServerCommandSource source, String operation, Collection<? extends Entity> targets) {
        int success = 0;
        for (Entity entity : targets) {
            try {
                if (!(entity instanceof ControllableRobot) || !(entity instanceof PhysicalRobot) || !dev.mujobots.MujoBots.packAvailable(entity))
                    throw new IllegalArgumentException("Selected entity is not a physical controllable robot: " + entity.getUuid());
                String message;
                if (operation.equals("start")) message = "Recording " + entity.getUuid() + " → " + RobotRecordings.start(entity);
                else {
                    var result = RobotRecordings.stop(entity, "command");
                    message = "Saved " + result.frames() + " frames → " + result.path();
                }
                source.sendFeedback(() -> Text.literal(message), false); success++;
            } catch (IOException | IllegalArgumentException failure) {
                source.sendError(Text.literal(failure.getMessage()));
            }
        }
        return success;
    }

    private static CommandSyntaxException error(String message) {
        return new SimpleCommandExceptionType(Text.literal(message)).create();
    }
}
