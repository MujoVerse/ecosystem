package dev.minearena;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.util.Identifier;
public record MatchStatusPayload(NbtCompound status) implements CustomPayload {
    public static final Id<MatchStatusPayload> ID=new Id<>(Identifier.of("minearena","match_status"));
    public static final PacketCodec<RegistryByteBuf,MatchStatusPayload> CODEC=new PacketCodec<>() {
        public MatchStatusPayload decode(RegistryByteBuf b){return new MatchStatusPayload(b.readNbt());}
        public void encode(RegistryByteBuf b,MatchStatusPayload p){b.writeNbt(p.status);}
    };
    @Override public Id<? extends CustomPayload> getId(){return ID;}
}
