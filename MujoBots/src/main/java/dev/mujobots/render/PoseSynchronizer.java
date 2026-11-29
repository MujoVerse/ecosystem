package dev.mujobots.render;

import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtSizeTracker;
import net.minecraft.nbt.NbtList;
import net.minecraft.world.World;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

/** Atomic physics frames; the world clock is shared by every rendered participant. */
public final class PoseSynchronizer {
    /** Maximum compressed payload accepted from a tracked pose string. */
    private static final int MAX_ENCODED_BYTES = 1_048_576;
    private static final Map<World, RenderTimelineClock> CLOCKS = new WeakHashMap<>();
    private final List<PhysicsPoseFrame> pending = new ArrayList<>(6);
    private final PoseTimeline timeline = new PoseTimeline();

    public void capture(PhysicsPoseFrame frame) {
        if (!pending.isEmpty() && pending.getLast().step() == frame.step()) pending.removeLast();
        pending.add(frame);
    }

    public NbtCompound batch(long endStep, long serverTick) {
        NbtCompound result = new NbtCompound();
        result.putLong("endStep", endStep);
        result.putLong("serverTick", serverTick);
        NbtList frames = new NbtList();
        // The server publishes this batch once per Minecraft tick.  Before
        // this bound, a 5v5 scene could enqueue one frame every native
        // substep (25+ frames per robot) and then put all of them in a single
        // EntityTrackerUpdate packet.  Ten T2s made that packet large enough
        // for Replay Mod's packet stream to lose its framing and report bogus
        // NBT/teleport packet sizes during offline reconstruction.  The
        // renderer already interpolates between tick samples, so the final
        // sample is the only one needed on the wire; native substep history
        // remains available on the server for physics and diagnostics.
        if (!pending.isEmpty()) {
            PhysicsPoseFrame frame = pending.getLast();
            NbtCompound item = new NbtCompound();
            item.putLong("step", frame.step());
            item.putDouble("x", frame.rootX()); item.putDouble("y", frame.rootY()); item.putDouble("z", frame.rootZ());
            float[] values = frame.links();
            int[] encoded = new int[values.length];
            for (int i = 0; i < values.length; i++) encoded[i] = Float.floatToIntBits(values[i]);
            item.putIntArray("links", encoded);
            frames.add(item);
        }
        result.put("frames", frames);
        pending.clear();
        return result;
    }

    /**
     * Serializes one pose batch for Minecraft's STRING tracker serializer.
     *
     * NBT_COMPOUND is convenient locally, but Replay Mod records tracked data
     * as a packet stream and a large compound can make its packet framing
     * ambiguous when ten articulated robots update together.  A compressed,
     * textual value keeps the tracker payload one scalar and bounds the
     * uncompressed decode before it reaches the pose parser.
     */
    public static String encode(NbtCompound payload) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(4096);
            NbtIo.writeCompressed(payload, bytes);
            String encoded = Base64.getEncoder().encodeToString(bytes.toByteArray());
            // Minecraft's STRING tracker uses a VarInt length with the
            // vanilla 32 KiB string bound.  Reject an oversized generic
            // robot batch before DataTracker attempts to write a packet that
            // the client cannot decode.
            if (encoded.length() > 32767) {
                throw new IllegalArgumentException("Tracked pose batch exceeds STRING tracker limit");
            }
            return encoded;
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot encode tracked pose batch", failure);
        }
    }

    /** Returns null for an absent, malformed, or over-sized client payload. */
    public static NbtCompound decode(String encoded) {
        if (encoded == null || encoded.isEmpty()) return null;
        try {
            byte[] bytes = Base64.getDecoder().decode(encoded);
            if (bytes.length == 0 || bytes.length > MAX_ENCODED_BYTES) return null;
            return NbtIo.readCompressed(new ByteArrayInputStream(bytes), NbtSizeTracker.of(MAX_ENCODED_BYTES));
        } catch (IOException | RuntimeException failure) {
            return null;
        }
    }

    public void accept(World world, UUID id, NbtCompound payload) {
        if (!world.isClient || payload == null) return;
        NbtList frames = payload.getList("frames", NbtElement.COMPOUND_TYPE);
        if (frames.isEmpty()) return; // A legacy save publishes its first new frame after native restoration.
        for (int i = 0; i < frames.size(); i++) {
            NbtCompound item = frames.getCompound(i);
            int[] encoded = item.getIntArray("links");
            if(encoded.length==0||encoded.length%7!=0||encoded.length>4096)continue;
            if(!finite(item.getDouble("x"))||!finite(item.getDouble("y"))||!finite(item.getDouble("z")))continue;
            float[] values = new float[encoded.length];
            boolean valid=true;
            for (int j = 0; j < values.length; j++) {
                values[j] = Float.intBitsToFloat(encoded[j]);
                if(!Float.isFinite(values[j])){valid=false;break;}
            }
            if(!valid)continue;
            timeline.add(new PhysicsPoseFrame(item.getLong("step"),item.getDouble("x"),item.getDouble("y"),item.getDouble("z"),values));
        }
        RenderTimelineClock clock = CLOCKS.computeIfAbsent(world, ignored -> new RenderTimelineClock());
        clock.register(id, timeline);
        clock.acceptClock(payload.getLong("endStep"), payload.getLong("serverTick"));
    }

    public PoseTimeline.Sample sample(World world, UUID id, float delta) {
        RenderTimelineClock clock = CLOCKS.get(world);
        return clock == null ? null : clock.sample(id, world.getTime() + (double)delta);
    }

    public List<PhysicsPoseFrame> frames() { return timeline.frames(); }

    public static void remove(World world, UUID id) {
        RenderTimelineClock clock = CLOCKS.get(world);
        if (clock != null) clock.remove(id);
    }
    private static boolean finite(double value){return Double.isFinite(value);}
}
