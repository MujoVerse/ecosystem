package dev.minepilot.bridge;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.registry.RegistryWrapper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.PersistentState;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** MinePilot-owned, world-saved discovery snapshots, including currently unloaded robots. */
final class BridgeRoster extends PersistentState {
    private static final Type<BridgeRoster> TYPE=new Type<>(BridgeRoster::new,BridgeRoster::read,null);
    final Map<UUID,JsonObject> entries=new LinkedHashMap<>();
    static BridgeRoster get(MinecraftServer server) {
        return server.getOverworld().getPersistentStateManager().getOrCreate(TYPE,"minepilot_bridge_roster");
    }
    private static BridgeRoster read(NbtCompound nbt, RegistryWrapper.WrapperLookup lookup) {
        BridgeRoster roster=new BridgeRoster();
        for(String key:nbt.getKeys()) roster.entries.put(UUID.fromString(key),JsonParser.parseString(nbt.getString(key)).getAsJsonObject());
        return roster;
    }
    void remember(UUID id,JsonObject value) {
        JsonObject saved=value.deepCopy();saved.addProperty("loaded",false);saved.addProperty("controlled_by","none");
        if(!saved.equals(entries.put(id,saved))) markDirty();
    }
    void remove(UUID id) {if(entries.remove(id)!=null) markDirty();}
    @Override public NbtCompound writeNbt(NbtCompound nbt, RegistryWrapper.WrapperLookup lookup) {
        entries.forEach((id,value)->nbt.putString(id.toString(),value.toString()));return nbt;
    }
}
