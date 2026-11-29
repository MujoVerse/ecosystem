package dev.minepilot.control;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/** V3 distinguishes reaching a goal from explicitly settling there. Earlier codecs stay unchanged. */
public record DriveGoalPayload(DrivePayload intent, boolean hasHeading, double heading, boolean precise)
    implements CustomPayload {
    public static final Id<DriveGoalPayload> ID = new Id<>(Identifier.of("minepilot", "drive_goal_v3"));
    public static final PacketCodec<RegistryByteBuf, DriveGoalPayload> CODEC = new PacketCodec<>() {
        @Override public DriveGoalPayload decode(RegistryByteBuf b) {
            return new DriveGoalPayload(DrivePayload.CODEC.decode(b), b.readBoolean(), b.readDouble(), b.readBoolean());
        }
        @Override public void encode(RegistryByteBuf b, DriveGoalPayload p) {
            DrivePayload.CODEC.encode(b, p.intent()); b.writeBoolean(p.hasHeading());
            b.writeDouble(p.heading()); b.writeBoolean(p.precise());
        }
    };
    @Override public Id<? extends CustomPayload> getId() { return ID; }
}
