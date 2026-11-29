package dev.minepilot.control;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/** A separate wire ID keeps the original drive codec compatible. Heading is native world yaw. */
public record DrivePosePayload(DrivePayload intent, double heading) implements CustomPayload {
    public static final Id<DrivePosePayload> ID = new Id<>(Identifier.of("minepilot", "drive_pose_v2"));
    public static final PacketCodec<RegistryByteBuf, DrivePosePayload> CODEC = new PacketCodec<>() {
        @Override public DrivePosePayload decode(RegistryByteBuf b) {
            return new DrivePosePayload(DrivePayload.CODEC.decode(b), b.readDouble());
        }
        @Override public void encode(RegistryByteBuf b, DrivePosePayload p) {
            DrivePayload.CODEC.encode(b, p.intent()); b.writeDouble(p.heading());
        }
    };
    @Override public Id<? extends CustomPayload> getId() { return ID; }
}
