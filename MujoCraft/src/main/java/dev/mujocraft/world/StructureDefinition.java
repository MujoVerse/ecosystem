package dev.mujocraft.world;

import dev.mujocraft.physics.BoxMerger;
import dev.mujocraft.physics.CollisionBox;
import net.minecraft.block.BlockState;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtHelper;
import net.minecraft.nbt.NbtList;
import net.minecraft.network.PacketByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import net.minecraft.world.GameRules;

import java.util.ArrayList;
import java.util.List;

/** Immutable static block contents and collision geometry in a body's local frame. */
public final class StructureDefinition {
    public record Cell(int x, int y, int z, BlockState state) {}
    private final List<Cell> cells;
    private final List<CollisionBox> boxes;
    private final Vec3d pivot;

    public StructureDefinition(List<Cell> cells, List<CollisionBox> boxes, Vec3d pivot) {
        this.cells = List.copyOf(cells);
        this.boxes = List.copyOf(boxes);
        this.pivot = pivot;
    }

    public List<Cell> cells() { return cells; }
    public List<CollisionBox> boxes() { return boxes; }
    public Vec3d pivot() { return pivot; }

    public static StructureDefinition capture(World world, BlockPos min, BlockPos max) {
        long volume;
        try {
            volume = Math.multiplyExact(Math.multiplyExact((long) max.getX() - min.getX() + 1,
                (long) max.getY() - min.getY() + 1), (long) max.getZ() - min.getZ() + 1);
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("Selection volume overflows; choose a smaller region");
        }
        int modificationLimit = world.getGameRules().getInt(GameRules.COMMAND_MODIFICATION_BLOCK_LIMIT);
        if (volume > modificationLimit) {
            throw new IllegalArgumentException("Selection exceeds Minecraft's commandModificationBlockLimit (" + modificationLimit + ")");
        }
        List<Cell> cells = new ArrayList<>();
        List<CollisionBox> boxes = new ArrayList<>();
        Vec3d pivot = new Vec3d((max.getX() - min.getX() + 1) / 2.0,
            (max.getY() - min.getY() + 1) / 2.0, (max.getZ() - min.getZ() + 1) / 2.0);
        // Validate the complete selection before removing any source block.
        for (BlockPos pos : BlockPos.iterate(min, max)) {
            if (!world.isChunkLoaded(pos)) throw new IllegalArgumentException("Selection includes an unloaded chunk");
            BlockState state = world.getBlockState(pos);
            if (state.isAir()) continue;
            if (world.getBlockEntity(pos) != null || state.hasBlockEntity()) {
                throw new IllegalArgumentException("Block entities cannot be assembled in this milestone: " + pos.toShortString());
            }
            if (!state.getFluidState().isEmpty()) {
                throw new IllegalArgumentException("Fluid-containing blocks cannot be assembled in this milestone");
            }
            int x = pos.getX() - min.getX(), y = pos.getY() - min.getY(), z = pos.getZ() - min.getZ();
            cells.add(new Cell(x, y, z, state));
            for (Box box : state.getCollisionShape(world, pos).getBoundingBoxes()) {
                boxes.add(new CollisionBox(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ)
                    .offset(x - pivot.x, y - pivot.y, z - pivot.z));
            }
        }
        if (boxes.isEmpty()) throw new IllegalArgumentException("Selection has no solid collision geometry");
        return new StructureDefinition(cells, BoxMerger.merge(boxes), pivot);
    }

    public NbtCompound toNbt() {
        NbtCompound out = new NbtCompound();
        out.putDouble("pivotX", pivot.x); out.putDouble("pivotY", pivot.y); out.putDouble("pivotZ", pivot.z);
        NbtList palette = new NbtList();
        java.util.Map<BlockState, Integer> stateIds = new java.util.LinkedHashMap<>();
        int[] packed = new int[cells.size() * 4];
        int index = 0;
        for (Cell cell : cells) {
            int stateId = stateIds.computeIfAbsent(cell.state, state -> {
                palette.add(NbtHelper.fromBlockState(state));
                return palette.size() - 1;
            });
            packed[index++] = cell.x; packed[index++] = cell.y; packed[index++] = cell.z; packed[index++] = stateId;
        }
        out.put("palette", palette);
        out.putIntArray("cells", packed);
        NbtList collisionList = new NbtList();
        for (CollisionBox box : boxes) {
            NbtCompound item = new NbtCompound();
            item.putDouble("x0", box.minX()); item.putDouble("y0", box.minY()); item.putDouble("z0", box.minZ());
            item.putDouble("x1", box.maxX()); item.putDouble("y1", box.maxY()); item.putDouble("z1", box.maxZ());
            collisionList.add(item);
        }
        out.put("collision", collisionList);
        return out;
    }

    /** Use Minecraft's actual network decoder quota before a selection can leave the world. */
    public NbtCompound trackingNbt() {
        NbtCompound encoded = toNbt();
        PacketByteBuf buffer = new PacketByteBuf(Unpooled.buffer());
        try {
            buffer.writeNbt(encoded);
            buffer.readNbt();
            return encoded;
        } catch (net.minecraft.nbt.NbtSizeValidationException tooLarge) {
            throw new IllegalArgumentException("Structure exceeds Minecraft's 2 MiB tracked NBT limit", tooLarge);
        } finally {
            buffer.release();
        }
    }

    public static StructureDefinition fromNbt(World world, NbtCompound in) {
        List<Cell> cells = new ArrayList<>();
        List<BlockState> palette = new ArrayList<>();
        NbtList states = in.getList("palette", NbtElement.COMPOUND_TYPE);
        for (int i = 0; i < states.size(); i++) {
            palette.add(NbtHelper.toBlockState(world.getRegistryManager().getWrapperOrThrow(RegistryKeys.BLOCK), states.getCompound(i)));
        }
        int[] packed = in.getIntArray("cells");
        for (int i = 0; i < packed.length; i += 4) {
            cells.add(new Cell(packed[i], packed[i + 1], packed[i + 2], palette.get(packed[i + 3])));
        }
        List<CollisionBox> boxes = new ArrayList<>();
        NbtList geometry = in.getList("collision", NbtElement.COMPOUND_TYPE);
        for (int i = 0; i < geometry.size(); i++) {
            NbtCompound b = geometry.getCompound(i);
            boxes.add(new CollisionBox(b.getDouble("x0"), b.getDouble("y0"), b.getDouble("z0"),
                b.getDouble("x1"), b.getDouble("y1"), b.getDouble("z1")));
        }
        return new StructureDefinition(cells, boxes, new Vec3d(in.getDouble("pivotX"), in.getDouble("pivotY"), in.getDouble("pivotZ")));
    }
}
