package dev.minearena.scenario;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
/** Extension point for competitions, applications and entertainment built on shared robots. */
public interface ScenarioType {
    Identifier id();
    String description();
    void create(ServerWorld world,BlockPos center);
}
