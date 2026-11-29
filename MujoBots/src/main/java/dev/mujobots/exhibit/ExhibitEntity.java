package dev.mujobots.exhibit;

import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityDimensions;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.data.DataTracker;
import net.minecraft.entity.data.TrackedData;
import net.minecraft.entity.data.TrackedDataHandlerRegistry;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.List;

/**
 * A display-only robot: baked poses from {@link ExhibitLibrary}, no physics and
 * no controller. Playback time is derived from world time, so every client
 * computes the same frame without per-tick synchronisation.
 */
public final class ExhibitEntity extends Entity {
    private NbtCompound missingPackNbt;
    private static final TrackedData<String> ROBOT = DataTracker.registerData(ExhibitEntity.class, TrackedDataHandlerRegistry.STRING);
    private static final TrackedData<String> CLIP = DataTracker.registerData(ExhibitEntity.class, TrackedDataHandlerRegistry.STRING);
    private static final TrackedData<Float> SPEED = DataTracker.registerData(ExhibitEntity.class, TrackedDataHandlerRegistry.FLOAT);
    private static final TrackedData<Float> SCALE = DataTracker.registerData(ExhibitEntity.class, TrackedDataHandlerRegistry.FLOAT);
    /** World time (ticks) at which playback frame 0 was shown. */
    private static final TrackedData<Long> START = DataTracker.registerData(ExhibitEntity.class, TrackedDataHandlerRegistry.LONG);
    /** Frozen frame while paused, or -1 while playing. */
    private static final TrackedData<Float> PAUSED = DataTracker.registerData(ExhibitEntity.class, TrackedDataHandlerRegistry.FLOAT);

    public ExhibitEntity(EntityType<?> type, World world) {
        super(type, world);
        noClip = true;
    }

    @Override protected void initDataTracker(DataTracker.Builder builder) {
        builder.add(ROBOT, "").add(CLIP, "").add(SPEED, 1f).add(SCALE, 1f).add(START, 0L).add(PAUSED, -1f);
    }

    public void configure(String robot, String clip, float scale) {
        dataTracker.set(ROBOT, robot);
        dataTracker.set(CLIP, clip == null ? "" : clip);
        dataTracker.set(SCALE, scale);
        restart();
        calculateDimensions();
    }

    public ExhibitLibrary.Robot robot() { return ExhibitLibrary.robot(dataTracker.get(ROBOT)); }
    public String robotId() { return dataTracker.get(ROBOT); }
    public ExhibitLibrary.Clip clip() {
        ExhibitLibrary.Robot robot = robot();
        return robot == null ? null : robot.clip(dataTracker.get(CLIP));
    }
    public float scale() { return dataTracker.get(SCALE); }
    public float speed() { return dataTracker.get(SPEED); }
    public boolean paused() { return dataTracker.get(PAUSED) >= 0; }

    /** Clip frame at this tick plus render partial tick. */
    public double frame(float delta) {
        float paused = dataTracker.get(PAUSED);
        ExhibitLibrary.Clip clip = clip();
        if (clip == null) return 0;
        if (paused >= 0) return paused;
        double ticks = getWorld().getTime() - dataTracker.get(START) + delta;
        return ticks / 20.0 * clip.fps() * speed();
    }

    public void restart() { dataTracker.set(START, getWorld().getTime()); dataTracker.set(PAUSED, -1f); }
    public void setSpeed(float speed) {
        double frame = frame(0);
        dataTracker.set(SPEED, Math.max(0.05f, speed));
        resumeAt(frame);
    }
    public void setPaused(boolean pause) {
        if (pause == paused()) return;
        double frame = frame(0);
        if (pause) dataTracker.set(PAUSED, (float) frame);
        else resumeAt(frame);
    }
    private void resumeAt(double frame) {
        ExhibitLibrary.Clip clip = clip();
        double fps = clip == null ? 20 : clip.fps();
        dataTracker.set(START, getWorld().getTime() - Math.round(frame / fps / speed() * 20.0));
        dataTracker.set(PAUSED, -1f);
    }
    public void selectClip(String clip) { dataTracker.set(CLIP, clip); restart(); }

    /** Next clip in catalogue order; returns its label. */
    public String cycleClip() {
        ExhibitLibrary.Robot robot = robot();
        if (robot == null) return "";
        List<String> keys = new ArrayList<>(robot.clips().keySet());
        int next = (keys.indexOf(clip().key()) + 1) % keys.size();
        selectClip(keys.get(next));
        return robot.clips().get(keys.get(next)).label();
    }

    @Override public EntityDimensions getDimensions(EntityPose pose) {
        ExhibitLibrary.Robot robot = robot();
        float height = robot == null ? 1f : (float) Math.max(.2, robot.height() * scale());
        return EntityDimensions.fixed(Math.min(2.5f, Math.max(.4f, height * .55f)), height);
    }
    @Override public void onTrackedDataSet(TrackedData<?> data) {
        super.onTrackedDataSet(data);
        if (ROBOT.equals(data) || SCALE.equals(data)) calculateDimensions();
    }

    @Override public boolean canHit() { return true; }
    @Override public boolean isCollidable() { return false; }
    @Override public boolean isPushable() { return false; }
    @Override public boolean hasNoGravity() { return true; }

    /** Right-click: next motion. Sneak right-click: pause/resume. */
    @Override public ActionResult interact(PlayerEntity player, Hand hand) {
        if (getWorld().isClient) return ActionResult.SUCCESS;
        ExhibitLibrary.Robot robot = robot();
        if (robot == null) return ActionResult.PASS;
        if (player.isSneaking()) {
            setPaused(!paused());
            player.sendMessage(Text.translatable(paused() ? "message.mujobots.exhibit.paused" : "message.mujobots.exhibit.playing",
                Text.translatable("exhibit.mujobots." + robot.id())), true);
        } else {
            cycleClip();
            player.sendMessage(Text.translatable("message.mujobots.exhibit.clip",
                Text.translatable("exhibit.mujobots." + robot.id()),
                Text.translatableWithFallback("exhibit.mujobots.clip." + clip().key(), clip().label())), true);
        }
        return ActionResult.SUCCESS;
    }

    /** Only creative players (or commands) remove exhibits; survival hits are ignored. */
    @Override public boolean damage(DamageSource source, float amount) {
        if (getWorld().isClient || isRemoved()) return false;
        if (source.getAttacker() instanceof PlayerEntity player && player.getAbilities().creativeMode) {
            discard();
            return true;
        }
        return false;
    }

    @Override protected void readCustomDataFromNbt(NbtCompound nbt) {
        dataTracker.set(ROBOT, nbt.getString("robot"));
        dataTracker.set(CLIP, nbt.getString("clip"));
        dataTracker.set(SPEED, nbt.contains("speed") ? nbt.getFloat("speed") : 1f);
        dataTracker.set(SCALE, nbt.contains("scale") ? nbt.getFloat("scale") : 1f);
        // Persist elapsed ticks, not absolute world time, so copied structures keep playing.
        dataTracker.set(START, getWorld().getTime() - nbt.getLong("elapsedTicks"));
        dataTracker.set(PAUSED, nbt.contains("pausedFrame") ? nbt.getFloat("pausedFrame") : -1f);
        if(robot()==null)missingPackNbt=nbt.copy();
        calculateDimensions();
    }

    @Override protected void writeCustomDataToNbt(NbtCompound nbt) {
        if(robot()==null && missingPackNbt!=null){nbt.copyFrom(missingPackNbt);return;}
        nbt.putString("robot", dataTracker.get(ROBOT));
        nbt.putString("clip", dataTracker.get(CLIP));
        nbt.putFloat("speed", speed());
        nbt.putFloat("scale", scale());
        nbt.putLong("elapsedTicks", getWorld().getTime() - dataTracker.get(START));
        if (paused()) nbt.putFloat("pausedFrame", dataTracker.get(PAUSED));
    }
}
