package dev.mujobots.remote;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/** Bounded semantic intents. No entity position, policy filename or command string is accepted. */
public record RemoteInputPayload(long session,long sequence,int action,double forward,double lateral,double turn,
                                 double headYaw,double headPitch,String skill,int ball,double heading,double speed) implements CustomPayload {
    public static final int KEEP=0,CONNECT=1,DISCONNECT=2,STOP=3,RECOVER=4,FOOTBALL=5,CLOSE=6;
    public static final int SHOW_JOINTS=7,HIDE_JOINTS=8;
    public static final Id<RemoteInputPayload> ID=new Id<>(Identifier.of("mujobots","remote_input"));
    public static final PacketCodec<RegistryByteBuf,RemoteInputPayload> CODEC=new PacketCodec<>() {
        @Override public RemoteInputPayload decode(RegistryByteBuf b) {
            return new RemoteInputPayload(b.readLong(),b.readLong(),b.readVarInt(),b.readDouble(),b.readDouble(),b.readDouble(),
                b.readDouble(),b.readDouble(),b.readString(32),b.readVarInt(),b.readDouble(),b.readDouble());
        }
        @Override public void encode(RegistryByteBuf b,RemoteInputPayload p) {
            b.writeLong(p.session);b.writeLong(p.sequence);b.writeVarInt(p.action);b.writeDouble(p.forward);b.writeDouble(p.lateral);b.writeDouble(p.turn);
            b.writeDouble(p.headYaw);b.writeDouble(p.headPitch);b.writeString(p.skill,32);b.writeVarInt(p.ball);b.writeDouble(p.heading);b.writeDouble(p.speed);
        }
    };
    @Override public Id<? extends CustomPayload> getId(){return ID;}
}
