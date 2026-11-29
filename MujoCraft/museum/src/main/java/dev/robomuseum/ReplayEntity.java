package dev.robomuseum;

import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.data.DataTracker;
import net.minecraft.entity.data.TrackedData;
import net.minecraft.entity.data.TrackedDataHandlerRegistry;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.math.Box;
import net.minecraft.world.World;

/** A museum projection, deliberately not a PhysicsParticipant or a ControllableRobot. */
public final class ReplayEntity extends Entity {
    private static final TrackedData<String> CLIP=DataTracker.registerData(ReplayEntity.class,TrackedDataHandlerRegistry.STRING);
    private static final TrackedData<Integer> STAGE=DataTracker.registerData(ReplayEntity.class,TrackedDataHandlerRegistry.INTEGER);
    private static final TrackedData<Boolean> PLAYING=DataTracker.registerData(ReplayEntity.class,TrackedDataHandlerRegistry.BOOLEAN);
    private static final TrackedData<Float> FRAME=DataTracker.registerData(ReplayEntity.class,TrackedDataHandlerRegistry.FLOAT);
    private static final TrackedData<Float> SPEED=DataTracker.registerData(ReplayEntity.class,TrackedDataHandlerRegistry.FLOAT);
    private static final TrackedData<Long> START=DataTracker.registerData(ReplayEntity.class,TrackedDataHandlerRegistry.LONG);
    public ReplayEntity(EntityType<? extends ReplayEntity> type,World world){super(type,world);noClip=true;setNoGravity(true);}
    @Override protected void initDataTracker(DataTracker.Builder b){b.add(CLIP,"wave_executed");b.add(STAGE,1);b.add(PLAYING,false);b.add(FRAME,0f);b.add(SPEED,1f);b.add(START,0L);}
    public String clipKey(){return dataTracker.get(CLIP);}
    public int stage(){return dataTracker.get(STAGE);}
    public boolean playing(){return dataTracker.get(PLAYING);}
    public float speed(){return dataTracker.get(SPEED);}
    public void configure(String clip,int stage){ReplayLibrary.clip(clip);dataTracker.set(CLIP,clip);dataTracker.set(STAGE,stage);addCommandTag("robomuseum");}
    public double cursor(float partial){return ReplayLibrary.clip(clipKey()).wrap(dataTracker.get(FRAME)+(playing()?(getWorld().getTime()+partial-dataTracker.get(START))*ReplayLibrary.clip(clipKey()).fps()*speed()/20.:0));}
    private void retainCursor(){dataTracker.set(FRAME,(float)cursor(0));dataTracker.set(START,getWorld().getTime());}
    public void setPlaying(boolean value){retainCursor();dataTracker.set(PLAYING,value);}
    public void setSpeed(float value){retainCursor();dataTracker.set(SPEED,value);}
    public void restart(boolean play){dataTracker.set(FRAME,0f);dataTracker.set(START,getWorld().getTime());dataTracker.set(PLAYING,play);}
    @Override public void tick(){super.tick();setBoundingBox(new Box(getX()-11,getY(),getZ()-11,getX()+11,getY()+3,getZ()+11));}
    @Override public boolean isCollidable(){return false;}
    @Override public boolean canHit(){return false;}
    @Override protected void writeCustomDataToNbt(NbtCompound n){n.putString("clip",clipKey());n.putInt("stage",stage());n.putBoolean("playing",playing());n.putFloat("frame",(float)cursor(0));n.putFloat("speed",speed());}
    @Override protected void readCustomDataFromNbt(NbtCompound n){configure(n.getString("clip"),n.getInt("stage"));dataTracker.set(FRAME,n.getFloat("frame"));dataTracker.set(SPEED,n.getFloat("speed"));dataTracker.set(START,getWorld().getTime());dataTracker.set(PLAYING,n.getBoolean("playing"));}
}
