package dev.minepilot.testing;

import dev.minearena.MineArenaState;
import dev.minearena.arena.ArenaLayout;
import dev.minearena.football.ChampionMatchView;
import dev.minearena.football.FootballMatch;
import dev.minepilot.bridge.LocalBridge;
import dev.mujobots.MujoBots;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.util.math.BlockPos;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Opt-in real-server fixture. It does not change rules, policies, half duration or ball physics. */
public final class ChampionE2eFixture {
    private static final java.lang.management.ThreadMXBean TICK_CPU=java.lang.management.ManagementFactory.getThreadMXBean();
    private static long cpuTime() {
        return TICK_CPU.isCurrentThreadCpuTimeSupported()&&TICK_CPU.isThreadCpuTimeEnabled()?TICK_CPU.getCurrentThreadCpuTime():0;
    }
    private ChampionE2eFixture() {}
    private static void writeTiming(Path directory,long[] timing)throws java.io.IOException {
        if(timing[1]==0)return;
        var metrics=new com.google.gson.JsonObject();metrics.addProperty("ticks",timing[1]);
        metrics.addProperty("average_ms",timing[2]/(timing[1]*1e6));metrics.addProperty("maximum_ms",timing[3]/1e6);
        metrics.addProperty("physics_average_ms",timing[4]/(timing[1]*1e6));metrics.addProperty("prepare_average_ms",timing[5]/(timing[1]*1e6));
        String[] phases={"native_step","control_callbacks","entity_sync","contact_sampling","policy_inference","observation_building"};
        for(int i=0;i<phases.length;i++)metrics.addProperty(phases[i]+"_average_ms",timing[6+i]/(timing[1]*1e6));
        metrics.addProperty("caught_native_errors",timing[12]);metrics.addProperty("native_retry_recoveries",timing[13]);metrics.addProperty("native_recovery_rebuilds",timing[14]);
        metrics.addProperty("convex_collision_fallbacks",timing[15]);
        var peak=new com.google.gson.JsonObject();
        String[] peakPhases={"prepare","native_step","control_callbacks","entity_sync"};
        for(int i=0;i<peakPhases.length;i++)peak.addProperty(peakPhases[i],timing[16+i]/1e6);
        metrics.add("maximum_tick_phases_ms",peak);
        metrics.addProperty("maximum_tick_end_epoch_ms",timing[20]);
        metrics.addProperty("maximum_tick_index",timing[21]);
        metrics.addProperty("maximum_tick_cpu_ms",timing[24]/1e6);
        metrics.addProperty("server_thread_cpu_average_ms",timing[23]/(timing[1]*1e6));
        metrics.addProperty("thread_cpu_time_enabled",TICK_CPU.isCurrentThreadCpuTimeSupported()&&TICK_CPU.isThreadCpuTimeEnabled());
        Files.writeString(directory.resolve("champion-ticks.json"),metrics.toString());
    }
    static boolean install() {
        String opponent=System.getProperty("minepilot.championFixture");
        if(opponent==null||!FabricLoader.getInstance().isDevelopmentEnvironment())return false;
        if(!List.of("builtin","champion").contains(opponent))throw new IllegalArgumentException("Champion fixture opponent must be builtin or champion");
        int benchmarkTicks=Integer.getInteger("minepilot.championBenchmarkTicks",0);
        String roster=System.getProperty("minepilot.championRoster","k1");
        if(!List.of("mixed","k1","t1-k1").contains(roster))throw new IllegalArgumentException("Champion roster must be mixed, k1 or t1-k1");
        Path directory=FabricLoader.getInstance().getGameDir().resolve("minepilot");
        int[] ticks={0};long[] readyAt={Long.MAX_VALUE};boolean[] created={false},initialized={false};
        long[] timing=new long[25]; // tick, phases, recoveries, peak phases/time/index, CPU timing
        ServerTickEvents.START_SERVER_TICK.register(server->{if(initialized[0]) {
            timing[0]=System.nanoTime();timing[22]=cpuTime();
        }});
        ServerLifecycleEvents.SERVER_STOPPED.register(server->{
            try{writeTiming(directory,timing);}catch(java.io.IOException e){throw new IllegalStateException(e);}
        });
        ServerLifecycleEvents.SERVER_STARTED.register(server->{
            var world=server.getOverworld();world.setTimeOfDay(6000);
            for(int x=-2;x<=2;x++)for(int z=-2;z<=2;z++)world.setChunkForced(x,z,true);
            try{Files.createDirectories(directory);Files.deleteIfExists(directory.resolve("fixture.stop"));}
            catch(java.io.IOException e){throw new IllegalStateException(e);}
        });
        ServerTickEvents.END_SERVER_TICK.register(server->{
            try {
                var world=server.getOverworld();var state=MineArenaState.get(world);
                if(!created[0]&&++ticks[0]>=30) {
                    if(state.match!=null)throw new IllegalStateException("Champion fixture requires a fresh isolated world");
                    var b=opponent.equals("builtin")?FootballMatch.Slot.BUILTIN:FootballMatch.Slot.CHAMPION;
                    List<String> ids=roster.equals("t1-k1")?List.of("booster_t1","booster_k1","booster_t1","booster_k1","booster_t1","booster_k1"):
                        roster.equals("mixed")?List.of("booster_t1","booster_k1","booster_t1","booster_k1","t2","g1"):java.util.Collections.nCopies(6,"booster_k1");
                    state.match=FootballMatch.create(world,new BlockPos(8,-59,8),ids,
                        benchmarkTicks>0?java.util.Collections.nCopies(6,FootballMatch.Slot.BUILTIN):List.of(FootballMatch.Slot.CHAMPION,FootballMatch.Slot.CHAMPION,FootballMatch.Slot.CHAMPION,b,b,b),ArenaLayout.ADULT,true);
                    state.markDirty();created[0]=true;readyAt[0]=world.getTime()+20;
                }
                // First native steps lazily initialize six ONNX controllers. Publish the
                // bridge only after that startup work, preserving its normal 5s hello limit.
                if(created[0]&&!initialized[0]&&world.getTime()>=readyAt[0]) {
                    LocalBridge.get(server).start(0);initialized[0]=true;
                    Path ready=directory.resolve("champion-ready.json"),temporary=directory.resolve("champion-ready.json.tmp");
                    Files.writeString(temporary,ChampionMatchView.snapshot(state.match,world).toString());
                    Files.move(temporary,ready,java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    MujoBots.LOGGER.info("Champion fixture ready: opponent={}, roster={}, full 600s official half",opponent,roster);
                }
                if(initialized[0]&&world.getTime()%20==0) {
                    var snapshot=ChampionMatchView.snapshot(state.match,world);
                    snapshot.addProperty("monitor_state",state.match.state().stateName());
                    snapshot.addProperty("monitor_seconds_remaining",state.match.state().secondsRemaining());
                    snapshot.addProperty("monitor_home_goals",state.match.state().team(1).score());
                    snapshot.addProperty("monitor_away_goals",state.match.state().team(2).score());
                    snapshot.addProperty("notice",state.match.notice());
                    Files.writeString(directory.resolve("champion-live.json"),snapshot.toString());
                    Files.writeString(directory.resolve("champion-trace.jsonl"),snapshot+"\n",java.nio.file.StandardOpenOption.CREATE,java.nio.file.StandardOpenOption.APPEND);
                }
                if(timing[0]!=0) {
                    long elapsed=System.nanoTime()-timing[0];timing[0]=0;timing[1]++;timing[2]+=elapsed;
                    long cpuElapsed=Math.max(0,cpuTime()-timing[22]);timing[23]+=cpuElapsed;
                    var physics=dev.mujocraft.world.PhysicsWorld.get(world);
                    if(elapsed>timing[3]) {
                        timing[3]=elapsed;
                        timing[16]=(long)(physics.lastPrepareMillis()*1e6);timing[17]=(long)(physics.lastStepMillis()*1e6);
                        timing[18]=(long)(physics.lastControlMillis()*1e6);timing[19]=(long)(physics.lastSyncMillis()*1e6);
                        timing[20]=System.currentTimeMillis();timing[21]=timing[1];timing[24]=cpuElapsed;
                    }
                    timing[4]+=(long)(physics.lastTickMillis()*1e6);timing[5]+=(long)(physics.lastPrepareMillis()*1e6);
                    timing[6]+=(long)(physics.lastStepMillis()*1e6);timing[7]+=(long)(physics.lastControlMillis()*1e6);
                    timing[8]+=(long)(physics.lastSyncMillis()*1e6);
                    long[] phases=physics.lastPhaseNanos();for(int i=0;i<3;i++)timing[9+i]+=phases[i];
                    timing[12]=physics.nativeErrors();timing[13]=physics.recoveries();timing[14]=physics.recoveryRebuilds();
                    timing[15]=physics.collisionFallbacks();
                    if(timing[1]%20==0||benchmarkTicks>0&&timing[1]>=benchmarkTicks) {
                        writeTiming(directory,timing);
                    }
                    if(benchmarkTicks>0&&timing[1]>=benchmarkTicks)server.stop(false);
                }
                if(Files.exists(directory.resolve("fixture.stop")))server.stop(false);
            }catch(java.io.IOException e){throw new IllegalStateException(e);}
        });
        return true;
    }
}
