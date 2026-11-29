package dev.mujobots.controller;

import dev.mujobots.api.*;
import dev.mujobots.entity.RobotEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import java.util.UUID;

/** Host operations only; all native stepping and policy state belong to the kind. */
public abstract class AbstractRobotController implements RobotController {
    protected final RobotEntity entity;
    protected final RobotDefinition definition;
    protected AbstractRobotController(RobotEntity entity, RobotDefinition definition) {
        this.entity = entity;
        this.definition = definition;
    }
    @Override public final RobotEntity entity() { return entity; }
    protected World getWorld() { return entity.getWorld(); }
    protected UUID getUuid() { return entity.getUuid(); }
    protected String getUuidAsString() { return entity.getUuidAsString(); }
    protected double getX() { return entity.getX(); }
    protected double getY() { return entity.getY(); }
    protected double getZ() { return entity.getZ(); }
    protected Vec3d getPos() { return entity.getPos(); }
    protected void setPosition(Vec3d pos) { entity.setPosition(pos); }
    protected void setPosition(double x, double y, double z) { entity.setPosition(x, y, z); }
    protected void setBoundingBox(Box bounds) { entity.setBoundingBox(bounds); }
    protected String poseData() { return entity.poseData(); }
    protected void publishPoses(String poses) { entity.publishPoses(poses); }
    @Override public void acceptPoses(NbtCompound poses) {}
}
