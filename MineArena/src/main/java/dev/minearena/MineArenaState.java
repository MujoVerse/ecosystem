package dev.minearena;

import dev.minearena.football.FootballMatch;
import dev.minearena.football.FootballTask;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtList;
import net.minecraft.registry.RegistryWrapper;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.world.PersistentState;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** A saved-world activity container. Robots remain independent persistent entities. */
public final class MineArenaState extends PersistentState implements AutoCloseable {
    public static final Type<MineArenaState> TYPE=new Type<>(MineArenaState::new,MineArenaState::read,null);
    private static final Map<ServerWorld,MineArenaState> ACTIVE=new java.util.WeakHashMap<>();
    private final Map<UUID,NbtCompound> savedTasks=new LinkedHashMap<>();
    private ServerWorld world;
    public FootballMatch match;
    public static MineArenaState get(ServerWorld world){return ACTIVE.computeIfAbsent(world,w->{MineArenaState s=w.getPersistentStateManager().getOrCreate(TYPE,"minearena");s.world=w;for(var e:s.savedTasks.entrySet())FootballTask.tasks(w).put(e.getKey(),FootballTask.restore(e.getValue()));return s;});}
    public static Iterable<MineArenaState> active(){return java.util.List.copyOf(ACTIVE.values());}
    /** Read-only lookup; world load owns creation/restoration of saved state. */
    public static MineArenaState ifPresent(ServerWorld world){return ACTIVE.get(world);}
    public static void unload(ServerWorld world){MineArenaState state=ACTIVE.remove(world);if(state!=null)state.close();FootballTask.unload(world);}
    private static MineArenaState read(NbtCompound n,RegistryWrapper.WrapperLookup registries){
        MineArenaState state=new MineArenaState();if(n.contains("match"))state.match=FootballMatch.restore(n.getCompound("match"));
        NbtList tasks=n.getList("tasks",10);for(int i=0;i<tasks.size();i++){NbtCompound t=tasks.getCompound(i);state.savedTasks.put(t.getUuid("robot"),t.getCompound("activity"));}
        return state;
    }
    @Override public NbtCompound writeNbt(NbtCompound n,RegistryWrapper.WrapperLookup registries){
        if(match!=null)n.put("match",match.save());NbtList list=new NbtList();Map<UUID,NbtCompound> tasks=world==null?new LinkedHashMap<>(savedTasks):new LinkedHashMap<>();
        if(world!=null)for(var e:FootballTask.tasks(world).entrySet())tasks.put(e.getKey(),e.getValue().save());
        for(var e:tasks.entrySet()){NbtCompound t=new NbtCompound();t.putUuid("robot",e.getKey());t.put("activity",e.getValue());list.add(t);}n.put("tasks",list);
        return n;
    }
    public void tick(){
        for(var e:FootballTask.tasks(world).entrySet()){var robot=world.getEntity(e.getKey());if(robot!=null && dev.mujobots.MujoBots.packAvailable(robot))e.getValue().attach(robot);}
        if(match!=null)match.tick(world);markDirty();
    }
    @Override public void close(){if(match!=null)match.close();}
}
