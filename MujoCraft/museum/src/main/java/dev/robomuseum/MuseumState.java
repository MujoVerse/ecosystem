package dev.robomuseum;

import net.minecraft.nbt.NbtCompound;
import net.minecraft.registry.RegistryWrapper;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.world.PersistentState;
import java.util.UUID;

public final class MuseumState extends PersistentState {
    private static final Type<MuseumState> TYPE=new Type<>(MuseumState::new,MuseumState::read,null);
    public int version;
    public UUID live;
    public long walkUntil;
    public static MuseumState get(ServerWorld world){return world.getPersistentStateManager().getOrCreate(TYPE,"robomuseum");}
    private static MuseumState read(NbtCompound n,RegistryWrapper.WrapperLookup registries){var s=new MuseumState();s.version=n.getInt("version");if(n.containsUuid("live"))s.live=n.getUuid("live");s.walkUntil=n.getLong("walkUntil");return s;}
    @Override public NbtCompound writeNbt(NbtCompound n,RegistryWrapper.WrapperLookup registries){n.putInt("version",version);if(live!=null)n.putUuid("live",live);n.putLong("walkUntil",walkUntil);return n;}
}
