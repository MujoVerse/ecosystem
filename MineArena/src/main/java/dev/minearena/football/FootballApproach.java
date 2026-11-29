package dev.minearena.football;

import com.google.gson.JsonObject;
import dev.mujobots.api.RobotControlContext;
import dev.mujobots.entity.RobotEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import java.util.UUID;

/** Scenario strategies issue semantic actions; only FootballTask owns a robot claim. */
interface FootballApproach {
    void attach(RobotEntity robot, FootballTask source);
    void beforeStep(RobotControlContext context);
    void released(String reason);
    void releaseTickets(ServerWorld world);
    void cancel();
    BlockPos center();
    UUID ballId();
    boolean goal();
    boolean finished();
    double elapsed();
    JsonObject receipt();
    NbtCompound save();
}
