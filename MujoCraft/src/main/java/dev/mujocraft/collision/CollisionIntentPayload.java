package dev.mujocraft.collision;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;

/** Intent only. The server selects geometry, contact normal, mass, and impulse. */
public record CollisionIntentPayload(long generation, Vec3d movement) implements CustomPayload {
    public CollisionIntentPayload {
        if (generation < 0 || movement == null || !Double.isFinite(movement.lengthSquared()) || movement.lengthSquared() > 256)
            throw new IllegalArgumentException("Invalid character contact intent");
    }
    public static final Id<CollisionIntentPayload> ID = new Id<>(Identifier.of("mujocraft","entity_contact_intent"));
    public static final PacketCodec<RegistryByteBuf,CollisionIntentPayload> CODEC = new PacketCodec<>() {
        @Override public CollisionIntentPayload decode(RegistryByteBuf in) {
            long generation = in.readLong();
            Vec3d movement = new Vec3d(in.readDouble(),in.readDouble(),in.readDouble());
            return new CollisionIntentPayload(generation,movement);
        }
        @Override public void encode(RegistryByteBuf out, CollisionIntentPayload value) {
            out.writeLong(value.generation); out.writeDouble(value.movement.x); out.writeDouble(value.movement.y); out.writeDouble(value.movement.z);
        }
    };
    @Override public Id<? extends CustomPayload> getId() { return ID; }
}
