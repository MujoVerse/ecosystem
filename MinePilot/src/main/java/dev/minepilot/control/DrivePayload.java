package dev.minepilot.control;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/** Driver intent only; robot transforms never arrive from the client. */
public record DrivePayload(int robotId,long session,long sequence,int action,int keys,
                           double headYaw,double headPitch,double targetX,double targetY,double targetZ,
                           int ballId,double speed) implements CustomPayload {
    public static final int KEEP=0, MANUAL=1, WATCH=2, CHASE=3, SHOOT=4, LEAVE=5, RECOVER=6;
    public static final int FORWARD=1, BACK=2, LEFT=4, RIGHT=8, SPRINT=16, SNEAK=32;
    public static final Id<DrivePayload> ID=new Id<>(Identifier.of("minepilot","drive"));
    public static final PacketCodec<RegistryByteBuf,DrivePayload> CODEC=new PacketCodec<>() {
        @Override public DrivePayload decode(RegistryByteBuf b) {
            return new DrivePayload(b.readVarInt(),b.readLong(),b.readLong(),b.readVarInt(),b.readVarInt(),
                b.readDouble(),b.readDouble(),b.readDouble(),b.readDouble(),b.readDouble(),b.readVarInt(),b.readDouble());
        }
        @Override public void encode(RegistryByteBuf b,DrivePayload p) {
            b.writeVarInt(p.robotId);b.writeLong(p.session);b.writeLong(p.sequence);b.writeVarInt(p.action);b.writeVarInt(p.keys);
            b.writeDouble(p.headYaw);b.writeDouble(p.headPitch);b.writeDouble(p.targetX);b.writeDouble(p.targetY);b.writeDouble(p.targetZ);b.writeVarInt(p.ballId);b.writeDouble(p.speed);
        }
    };
    @Override public Id<? extends CustomPayload> getId() {return ID;}
}
