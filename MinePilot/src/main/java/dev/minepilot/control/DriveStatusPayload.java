package dev.minepilot.control;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
public record DriveStatusPayload(int robotId,NbtCompound status) implements CustomPayload {
    public static final Id<DriveStatusPayload> ID=new Id<>(Identifier.of("minepilot","drive_status"));
    public static final PacketCodec<RegistryByteBuf,DriveStatusPayload> CODEC=new PacketCodec<>() {
        @Override public DriveStatusPayload decode(RegistryByteBuf b) {return new DriveStatusPayload(b.readVarInt(),b.readNbt());}
        @Override public void encode(RegistryByteBuf b,DriveStatusPayload p) {b.writeVarInt(p.robotId);b.writeNbt(p.status);}
    };
    @Override public Id<? extends CustomPayload> getId() {return ID;}
}
