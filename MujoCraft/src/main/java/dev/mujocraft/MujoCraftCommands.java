package dev.mujocraft;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import dev.mujocraft.entity.RagdollEntity;
import dev.mujocraft.entity.StructureEntity;
import dev.mujocraft.world.AssemblyService;
import dev.mujocraft.world.PhysicsWorld;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.command.argument.BlockPosArgumentType;
import net.minecraft.command.argument.EntityArgumentType;
import net.minecraft.command.argument.Vec3ArgumentType;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.text.Text;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.HoverEvent;
import net.minecraft.util.Formatting;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

final class MujoCraftCommands {
    private MujoCraftCommands() {}

    static void register(CommandDispatcher<ServerCommandSource> dispatcher) {
        dispatcher.register(CommandManager.literal("mujocraft").requires(source -> source.hasPermissionLevel(2))
            .executes(context -> {
                context.getSource().sendFeedback(() -> Text.literal("MujoCraft：\n/mujocraft demo — 创建一个活动结构\n/mujocraft ragdoll [位置] — 生成临时布娃娃\n/mujocraft list — 查看结构与可点击的冲量命令\n/mujocraft impulse 1000 2000 0 — 对最近结构施加冲量（N·s）\n/mujocraft assemble <起点> <终点> — 把选区方块装配成刚体"), false);
                return 1;
            })
            .then(CommandManager.literal("list").executes(context -> {
                var source = context.getSource();
                source.sendFeedback(() -> Text.literal(PhysicsWorld.get(source.getWorld()).status()), false);
                for (StructureEntity body : PhysicsWorld.get(source.getWorld()).structures()) {
                    source.sendFeedback(() -> bodyFeedback(body), false);
                }
                return 1;
            }))
            .then(CommandManager.literal("assemble")
                .then(CommandManager.argument("from", BlockPosArgumentType.blockPos())
                    .then(CommandManager.argument("to", BlockPosArgumentType.blockPos()).executes(context -> {
                        try {
                            StructureEntity body = AssemblyService.assemble(context.getSource().getWorld(),
                                BlockPosArgumentType.getLoadedBlockPos(context, "from"), BlockPosArgumentType.getLoadedBlockPos(context, "to"));
                            context.getSource().sendFeedback(() -> Text.literal("Assembled " + body.definition().cells().size()
                                + " blocks; UUID " + body.getUuidAsString()), false);
                            return 1;
                        } catch (IllegalArgumentException | IllegalStateException e) {
                            throw new SimpleCommandExceptionType(Text.literal(e.getMessage())).create();
                        }
                    }))))
            .then(CommandManager.literal("impulse")
                .then(CommandManager.argument("x", DoubleArgumentType.doubleArg())
                    .then(CommandManager.argument("y", DoubleArgumentType.doubleArg())
                        .then(CommandManager.argument("z", DoubleArgumentType.doubleArg()).executes(context -> {
                            var source = context.getSource();
                            StructureEntity nearest = PhysicsWorld.get(source.getWorld()).structures().stream()
                                .min(java.util.Comparator.comparingDouble(body -> body.getPos().squaredDistanceTo(source.getPosition())))
                                .orElseThrow(() -> new SimpleCommandExceptionType(Text.literal("没有已加载的活动结构。先使用 /mujocraft demo")).create());
                            return applyImpulse(context, nearest);
                        }))))
                .then(CommandManager.argument("body", EntityArgumentType.entity())
                    .then(CommandManager.argument("x", DoubleArgumentType.doubleArg())
                        .then(CommandManager.argument("y", DoubleArgumentType.doubleArg())
                            .then(CommandManager.argument("z", DoubleArgumentType.doubleArg()).executes(context -> {
                                var entity = EntityArgumentType.getEntity(context, "body");
                                if (!(entity instanceof StructureEntity body)) {
                                    throw new SimpleCommandExceptionType(Text.literal("Select a MujoCraft structure entity")).create();
                                }
                                return applyImpulse(context, body);
                            }))))))
            .then(CommandManager.literal("ragdoll").executes(context -> {
                var source = context.getSource();
                Vec3d forward = Vec3d.fromPolar(0, source.getRotation().y);
                return spawnRagdoll(source, source.getPosition().add(forward.multiply(2.5)));
            }).then(CommandManager.argument("position", Vec3ArgumentType.vec3())
                .executes(context -> spawnRagdoll(context.getSource(), Vec3ArgumentType.getVec3(context, "position")))))
            .then(CommandManager.literal("demo").executes(context -> {
                var source = context.getSource();
                var world = source.getWorld();
                BlockPos start = BlockPos.ofFloored(source.getPosition()).add(3, 4, 0);
                BlockPos end = start.add(2, 0, 0);
                for (BlockPos pos : BlockPos.iterate(start, end)) {
                    if (!world.isAir(pos)) throw new SimpleCommandExceptionType(Text.literal("Demo needs three empty blocks beside and above you")).create();
                }
                for (BlockPos pos : BlockPos.iterate(start, end)) {
                    world.setBlockState(pos, Blocks.OAK_PLANKS.getDefaultState(), Block.NOTIFY_LISTENERS | Block.FORCE_STATE);
                }
                StructureEntity body = AssemblyService.assemble(world, start, end);
                source.sendFeedback(() -> Text.literal("MuJoCo 活动结构已创建：").append(bodyFeedback(body)), false);
                return 1;
            })));
    }

    private static int spawnRagdoll(ServerCommandSource source, Vec3d feet) throws CommandSyntaxException {
        var world = source.getWorld();
        RagdollEntity doll = new RagdollEntity(MujoCraft.RAGDOLL, world);
        doll.place(feet, source.getRotation().y + 180);
        if (!world.isChunkLoaded(BlockPos.ofFloored(feet)) || !world.isSpaceEmpty(doll, doll.physicsBounds())
            || !world.spawnEntity(doll)) {
            throw new SimpleCommandExceptionType(Text.translatable("message.mujocraft.ragdoll.blocked")).create();
        }
        source.sendFeedback(() -> Text.translatable("message.mujocraft.ragdoll.spawned"), false);
        return 1;
    }

    private static int applyImpulse(CommandContext<ServerCommandSource> context, StructureEntity body) {
        Vec3d impulse = new Vec3d(DoubleArgumentType.getDouble(context, "x"),
            DoubleArgumentType.getDouble(context, "y"), DoubleArgumentType.getDouble(context, "z"));
        PhysicsWorld.get((net.minecraft.server.world.ServerWorld) body.getWorld()).impulse(body, impulse);
        context.getSource().sendFeedback(() -> Text.literal("已对 " + body.getUuidAsString() + " 施加 " + impulse + " N·s"), false);
        return 1;
    }

    private static Text bodyFeedback(StructureEntity body) {
        String command = "/mujocraft impulse " + body.getUuidAsString() + " 1000 2000 0";
        return Text.literal(body.getUuidAsString() + " — " + body.definition().cells().size()
            + " blocks at " + body.getBlockPos().toShortString() + " ")
            .append(Text.literal("[施加冲量]").styled(style -> style.withColor(Formatting.AQUA)
                .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, command))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Text.literal("填入命令后按 Enter；三个分量使用游戏世界的 X、Y、Z 方向，单位 N·s")))));
    }
}
