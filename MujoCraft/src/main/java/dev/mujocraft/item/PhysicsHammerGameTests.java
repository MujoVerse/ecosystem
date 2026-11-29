package dev.mujocraft.item;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mujocraft.MujoCraft;
import dev.mujocraft.entity.StructureEntity;
import dev.mujocraft.physics.Frames;
import dev.mujocraft.world.AssemblyService;
import dev.mujocraft.world.PhysicsWorld;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Blocks;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.NbtComponent;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.test.GameTest;
import net.minecraft.test.TestContext;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.GameMode;
import org.joml.Vector3f;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Real creative attacks on assembled oak towers; no direct or extra impulses. */
public final class PhysicsHammerGameTests implements FabricGameTest {
    private static PlayerEntity player(TestContext c) {
        // The server mock's ordinary PlayerEntity tick does not run without client movement
        // packets. This local mock runs that tick explicitly, including real attack cooldown.
        var player=c.createMockPlayer(GameMode.CREATIVE);
        player.getAbilities().creativeMode=true;player.getAbilities().allowFlying=true;player.getAbilities().flying=true;
        return player;
    }
    private static ItemStack hammer(int level) {
        var stack=new ItemStack(PhysicsTools.HAMMER);
        NbtComponent.set(DataComponentTypes.CUSTOM_DATA,stack,nbt->nbt.putInt("strength",level));
        return stack;
    }
    private static void aim(PlayerEntity player,StructureEntity body) {
        var box=body.getBoundingBox();
        Vec3d eye=new Vec3d(box.minX-2.5,box.maxY+.25,box.getCenter().z);
        Vec3d target=new Vec3d(box.minX,box.maxY-.25,box.getCenter().z);
        Vec3d look=target.subtract(eye);
        float yaw=(float)Math.toDegrees(Math.atan2(-look.x,look.z));
        float pitch=(float)-Math.toDegrees(Math.atan2(look.y,Math.hypot(look.x,look.z)));
        player.refreshPositionAndAngles(eye.x,eye.y-player.getStandingEyeHeight(),eye.z,yaw,pitch);
        player.setHeadYaw(yaw);player.setBodyYaw(yaw);
    }
    private static StructureEntity tower(TestContext c,BlockPos base,int width,int height) {
        var world=c.getWorld();
        for(int x=-8;x<width+14;x++)for(int z=-6;z<width+7;z++)world.setBlockState(base.add(x,-1,z),Blocks.STONE.getDefaultState());
        for(int x=0;x<width;x++)for(int z=0;z<width;z++)for(int y=0;y<height;y++)world.setBlockState(base.add(x,y,z),Blocks.OAK_PLANKS.getDefaultState());
        return AssemblyService.assemble(world,base,base.add(width-1,height-1,width-1));
    }
    private static JsonArray vector(Vec3d value) {
        var out=new JsonArray();out.add(value.x);out.add(value.y);out.add(value.z);return out;
    }
    private static JsonObject hit(TestContext c,PlayerEntity player,StructureEntity body,Hand hand) {
        aim(player,body);
        int level=PhysicsTools.level(player.getStackInHand(hand));
        float charge=player.getAttackCooldownProgress(.5f);
        c.assertTrue(charge>.99,"Diagnostic swings must be fully charged; charge="+charge);
        Vec3d direction=player.getRotationVec(1),eye=player.getEyePos();
        Vec3d point=body.getBoundingBox().raycast(eye,eye.add(direction.multiply(6))).orElseThrow(()->
            new IllegalStateException("Missed tower: eye="+eye+" direction="+direction+" bounds="+body.getBoundingBox()+" yaw="+player.getYaw()+" pitch="+player.getPitch()));
        double mass=body.impulseMass();
        double speed=(.3+.7*charge*charge)*Math.pow(40/Math.max(40,mass),.25)*PhysicsTools.STRENGTH[level];
        Vec3d expected=direction.multiply(mass*speed),before=body.physicalVelocity();
        double[] stateBefore=body.nativeState(PhysicsWorld.get(c.getWorld()).anchor());
        c.assertTrue(AttackEntityCallback.EVENT.invoker().interact(player,c.getWorld(),hand,body,new EntityHitResult(body,point))==ActionResult.SUCCESS,"Real hammer attack callback handles the hit");
        Vec3d actual=body.physicalVelocity().subtract(before).multiply(mass);
        c.assertTrue(actual.distanceTo(expected)<1e-5,"Native linear momentum agrees with the held hammer: "+actual+" expected "+expected);
        var out=new JsonObject();out.addProperty("level_index",level);out.addProperty("multiplier",PhysicsTools.STRENGTH[level]);
        out.addProperty("charge",charge);out.addProperty("mass_kg",mass);out.addProperty("impulse_norm_Ns",actual.length());
        out.add("impulse_Ns",vector(actual));out.add("direction",vector(direction));out.add("point_world",vector(point));
        out.add("point_relative_COM",vector(point.subtract(body.getPos())));
        double[] after=body.nativeState(PhysicsWorld.get(c.getWorld()).anchor());
        double[] angular=Frames.toMinecraft(after[10]-stateBefore[10],after[11]-stateBefore[11],after[12]-stateBefore[12]);
        out.add("delta_local_omega_rad_s",vector(new Vec3d(angular[0],angular[1],angular[2])));
        MujoCraft.LOGGER.info("Hammer diagnostic hit: {}",out);
        return out;
    }
    private static BlockPos isolatedOrigin(TestContext c,int offset,List<ChunkPos> forced) {
        BlockPos base=c.getAbsolutePos(new BlockPos(8192+offset,4,0));
        var world=c.getWorld();
        for(int x=-1;x<=14;x++)for(int z=-1;z<=1;z++) {
            var chunk=new ChunkPos((base.getX()>>4)+x,(base.getZ()>>4)+z);
            if(!world.getForcedChunks().contains(chunk.toLong())){world.setChunkForced(chunk.x,chunk.z,true);forced.add(chunk);}
        }
        world.getServer().runTasks(()->{
            world.getChunkManager().executeQueuedTasks();
            // Every trial is assembled in a different chunk. Waiting only at base
            // can spawn untracked entities and leave the contact listener without
            // a native body for a distant trial.
            for(int x=-1;x<=14;x++)for(int z=-1;z<=1;z++) {
                BlockPos center=new BlockPos(((base.getX()>>4)+x)*16+8,base.getY(),((base.getZ()>>4)+z)*16+8);
                if(!world.shouldTickEntity(center))return false;
            }
            return true;
        });
        return base;
    }

    @GameTest(templateName="mujocraft:test_room",tickLimit=80,batchId="mujocraft_hammer_contract")
    public void strengthAndOffCentreImpulseUseTheAttackingHand(TestContext c) {
        var forced=new ArrayList<ChunkPos>();BlockPos base=isolatedOrigin(c,512,forced);
        var player=player(c);
        var bodies=new ArrayList<StructureEntity>();
        player.getAbilities().flying=true;
        // The native bodies are still at identity and airborne when struck, before their first step.
        c.waitAndRun(20,()->{
            try { for(Hand hand:Hand.values()) {
                StructureEntity body=tower(c,base.add(hand==Hand.MAIN_HAND?0:40,12,0),2,6);
                bodies.add(body);
                player.setStackInHand(Hand.MAIN_HAND,hammer(hand==Hand.MAIN_HAND?4:0));
                player.setStackInHand(Hand.OFF_HAND,hammer(4));
                for(int tick=0;tick<8;tick++)player.tick();
                JsonObject measured=hit(c,player,body,hand);
                Vec3d impulse=new Vec3d(measured.getAsJsonArray("impulse_Ns").get(0).getAsDouble(),measured.getAsJsonArray("impulse_Ns").get(1).getAsDouble(),0);
                Vec3d arm=new Vec3d(measured.getAsJsonArray("point_relative_COM").get(0).getAsDouble(),measured.getAsJsonArray("point_relative_COM").get(1).getAsDouble(),0);
                double expected=arm.crossProduct(impulse).z/(body.impulseMass()*(4+36)/12);
                c.assertTrue(Math.abs(measured.getAsJsonArray("delta_local_omega_rad_s").get(2).getAsDouble()-expected)<1e-6,"Off-centre angular momentum equals r cross J / inertia");
                body.discard();
            }
            c.complete();
            } finally {bodies.forEach(StructureEntity::discard);player.discard();forced.forEach(chunk->c.getWorld().setChunkForced(chunk.x,chunk.z,false));}
        });
    }

    private static final class Trial {
        final String name;final int width,height,hits,gap;final StructureEntity body;final PlayerEntity player;
        final JsonObject data=new JsonObject();final JsonArray attacks=new JsonArray(),trace=new JsonArray();
        int fired;double minUpright=1;int firstFallen=-1;
        Trial(TestContext c,BlockPos base,String name,int width,int height,int hits,int gap) {
            this.name=name;this.width=width;this.height=height;this.hits=hits;this.gap=gap;
            body=tower(c,base,width,height);player=player(c);
            player.setStackInHand(Hand.MAIN_HAND,hammer(4));
            data.addProperty("name",name);data.addProperty("width_m",width);data.addProperty("height_m",height);
            data.addProperty("mass_kg",body.impulseMass());data.addProperty("attack_gap_ticks",gap);
            double b=width/2.,h=height/2.,mass=body.impulseMass();
            double barrier=mass*9.81*(Math.hypot(b,h)-h),inertia=mass*(width*width+height*height)/3.;
            data.addProperty("critical_angle_degrees",Math.toDegrees(Math.atan2(b,h)));
            data.addProperty("ideal_no_slip_energy_barrier_J",barrier);
            data.addProperty("ideal_horizontal_top_impulse_threshold_Ns",Math.sqrt(2*inertia*barrier)/height);
        }
        void tick(TestContext c,int tick) {
            player.tick();
            if(fired<hits&&tick==40+fired*gap) {
                var measured=hit(c,player,body,Hand.MAIN_HAND);measured.addProperty("tick",tick);attacks.add(measured);fired++;
            }
            double upright=body.rotation().transform(new Vector3f(0,1,0)).y;
            minUpright=Math.min(minUpright,upright);
            if(upright<.25&&firstFallen<0)firstFallen=tick;
            if(tick%5==0) {
                var frame=new JsonObject();frame.addProperty("tick",tick);frame.addProperty("upright_cosine",upright);
                frame.add("position_world",vector(body.getPos()));trace.add(frame);
            }
        }
        JsonObject finish() {
            data.addProperty("hits",fired);data.addProperty("min_upright_cosine",minUpright);data.addProperty("first_fallen_tick",firstFallen);
            data.addProperty("final_upright_cosine",body.rotation().transform(new Vector3f(0,1,0)).y);
            data.addProperty("final_speed_m_s",body.physicalVelocity().length());data.add("attacks",attacks);data.add("trace",trace);
            body.discard();player.discard();return data;
        }
    }
    @GameTest(templateName="mujocraft:test_room",tickLimit=350,batchId="mujocraft_hammer_towers")
    public void museumTowersAndConvincingTopplingRecipes(TestContext c) {
        var forced=new ArrayList<ChunkPos>();BlockPos base=isolatedOrigin(c,0,forced);
        List<Trial> trials=new ArrayList<>();
        AutoCloseable[] listener={null};
        Runnable cleanup=()->{
            trials.forEach(trial->{trial.body.discard();trial.player.discard();});
            forced.forEach(chunk->c.getWorld().setChunkForced(chunk.x,chunk.z,false));
            if(listener[0]!=null)try{listener[0].close();listener[0]=null;}catch(Exception error){throw new IllegalStateException(error);}
        };
        try { trials.add(new Trial(c,base,"museum_2x2x6_four_spaced",2,6,4,20));
        trials.add(new Trial(c,base.add(40,0,0),"museum_2x2x5_four_spaced",2,5,4,20));
        trials.add(new Trial(c,base.add(80,0,0),"museum_2x2x6_four_fast",2,6,4,5));
        trials.add(new Trial(c,base.add(120,0,0),"narrow_1x1x6_one",1,6,1,20));
        trials.add(new Trial(c,base.add(160,0,0),"tall_2x2x10_one",2,10,1,20));
        } catch(RuntimeException failure){cleanup.run();throw failure;}
        int[] tick={0};boolean[] finished={false};
        listener[0]=PhysicsWorld.addStepListener((world,backend,index,time)->{
            if(world!=c.getWorld()||tick[0]!=39)return;
            for(var trial:trials)if(!trial.data.has("settled_vertical_support_N")) {
                double[] wrench=backend.contactWrench(trial.body.bodyName());
                double[] force=Frames.toMinecraft(wrench[0],wrench[1],wrench[2]);
                trial.data.addProperty("settled_vertical_support_N",force[1]);
                trial.data.addProperty("settled_support_over_weight",force[1]/(trial.body.impulseMass()*9.81));
            }
        });
        c.runAtEveryTick(()->{
            if(finished[0])return;
            try {
            for(var trial:trials)trial.tick(c,tick[0]);
            if(tick[0]++<320)return;
            finished[0]=true;
            var report=new JsonObject();report.addProperty("timestep_s",.002);report.addProperty("gravity_m_s2",9.81);
            report.addProperty("density_kg_m3",700);report.addProperty("friction","0.8 0.005 0.0001");report.addProperty("integrator","implicitfast");
            var results=new JsonArray();trials.forEach(trial->results.add(trial.finish()));report.add("trials",results);
            try { Files.writeString(Path.of("hammer-diagnostics.json"),new GsonBuilder().setPrettyPrinting().create().toJson(report)+"\n"); }
            catch(IOException error){throw new IllegalStateException(error);}
            MujoCraft.LOGGER.info("Hammer tower diagnostics saved: {}",Path.of("hammer-diagnostics.json").toAbsolutePath());
            c.assertTrue(trials.get(3).firstFallen>0,"A narrow oak tower topples from a real hammer swing");
            c.assertTrue(trials.get(0).firstFallen<0&&trials.get(1).firstFallen<0,"Four spaced maximum swings reproduce stable museum towers");
            c.assertTrue(trials.get(2).firstFallen>0&&trials.get(2).body.rotation().transform(new Vector3f(0,1,0)).y<.25,
                "Four fully charged swings five ticks apart topple the six-high museum tower and leave it down");
            cleanup.run();c.complete();
            } catch(RuntimeException failure){finished[0]=true;cleanup.run();throw failure;}
        });
    }
}
