package dev.mujobots.drone;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

public final class DronePackets {
    private DronePackets() {}

    static void register() {
        PayloadTypeRegistry.playC2S().register(Input.ID, Input.CODEC);
        PayloadTypeRegistry.playS2C().register(Link.ID, Link.CODEC);
    }

    public record Input(long token, byte action, byte forward, byte right, byte vertical, byte yaw) implements CustomPayload {
        public static final byte FLY = 0, LAND = 1, RELEASE = 2, ACRO = 3, HOLD = 4;
        public static final Id<Input> ID = new Id<>(Identifier.of("mujobots", "drone_input"));
        public static final PacketCodec<RegistryByteBuf, Input> CODEC = CustomPayload.codecOf(Input::write, Input::new);

        private Input(RegistryByteBuf buf) {
            this(buf.readLong(), buf.readByte(), buf.readByte(), buf.readByte(), buf.readByte(), buf.readByte());
        }
        private void write(RegistryByteBuf buf) {
            buf.writeLong(token).writeByte(action).writeByte(forward).writeByte(right).writeByte(vertical).writeByte(yaw);
        }
        Quadrotor.Stick stick() { return new Quadrotor.Stick(forward / 127.0, right / 127.0, vertical / 127.0, yaw / 127.0); }
        boolean valid() {
            return action >= FLY && action <= HOLD && forward != -128 && right != -128 && vertical != -128 && yaw != -128;
        }
        @Override public Id<Input> getId() { return ID; }
    }

    public record Link(int entityId, long token) implements CustomPayload {
        public static final Id<Link> ID = new Id<>(Identifier.of("mujobots", "drone_link"));
        public static final PacketCodec<RegistryByteBuf, Link> CODEC = CustomPayload.codecOf(Link::write, Link::new);
        private Link(RegistryByteBuf buf) { this(buf.readVarInt(), buf.readLong()); }
        private void write(RegistryByteBuf buf) { buf.writeVarInt(entityId).writeLong(token); }
        @Override public Id<Link> getId() { return ID; }
    }
}
