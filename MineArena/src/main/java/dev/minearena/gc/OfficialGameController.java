package dev.minearena.gc;

import com.sun.jna.Function;
import com.sun.jna.Memory;
import com.sun.jna.NativeLibrary;
import com.sun.jna.NativeLong;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtList;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Owns the upstream HSL 7.0.0 state machine. Minecraft supplies geometry events, never GC rules. */
public final class OfficialGameController implements AutoCloseable {
    public static final String SOURCE_COMMIT="64ce6bb2129893aa2eb9c14c278f93b987eab3ac";
    @Structure.FieldOrder({"noDelay","penaltyShootout"})
    public static final class TestParams extends Structure implements Structure.ByValue {public byte noDelay,penaltyShootout;}
    public record Event(long milliseconds,String action,int side,int value,int other) {}
    private static NativeLibrary library;
    private final int players,home,away;
    private final boolean noDelay;
    private final int division;
    private final List<Event> journal=new ArrayList<>();
    private Pointer params,controller;
    private long milliseconds;
    private int packetNumber;
    private static synchronized NativeLibrary library() {
        if(library!=null)return library;
        String override=System.getProperty("minearena.gameControllerLibrary");
        if(override==null) {
            String name=System.mapLibraryName("game_controller_api");
            // Multi-platform jars use /natives/<os>-<arch>/; the flat path is kept for older single-platform builds.
            var qualified=OfficialGameController.class.getResourceAsStream("/natives/"+platform()+"/"+name);
            try(var in=qualified!=null?qualified:OfficialGameController.class.getResourceAsStream("/natives/"+name)) {
                if(in==null)throw new IllegalStateException("Official GameController library missing for "+platform()+"; run buildGameController on this platform");
                Path dir=Files.createTempDirectory("minearena-gc-");Path out=dir.resolve(name);Files.copy(in,out);out.toFile().deleteOnExit();dir.toFile().deleteOnExit();override=out.toString();
            }catch(IOException e){throw new IllegalStateException("Cannot extract official GameController",e);}
        }
        library=NativeLibrary.getInstance(override);return library;
    }
    /** Same os-arch naming as MujoCraft's natives directory, e.g. macos-arm64, linux-x86_64, windows-x86_64. */
    static String platform() {
        String os=System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT);
        String arch=switch(System.getProperty("os.arch")){case "aarch64","arm64"->"arm64";case "amd64","x86_64"->"x86_64";default->System.getProperty("os.arch");};
        return (os.contains("mac")?"macos":os.contains("win")?"windows":"linux")+"-"+arch;
    }
    private static Function fn(String name){return library().getFunction(name);}
    public OfficialGameController(int players,int home,int away,boolean noDelay) {this(players,home,away,noDelay,2);}
    public OfficialGameController(int players,int home,int away,boolean noDelay,int division) {
        if(division<0||division>2)throw new IllegalArgumentException("Division must be small, middle or large");
        this.division=division;
        if(players<1||players>20||home<1||home>255||away<1||away>255||home==away)throw new IllegalArgumentException("Invalid roster");
        this.players=players;this.home=home;this.away=away;this.noDelay=noDelay;
        String yaml;
        try(var in=getClass().getResourceAsStream("/gamecontroller/large_advanced.yaml")) {
            if(in==null)throw new IOException("Missing official competition parameters");
            yaml=new String(in.readAllBytes(),StandardCharsets.UTF_8).replace("playersPerTeam: 5","playersPerTeam: "+players).replace("division: large","division: "+new String[]{"small","middle","large"}[division]);
        }catch(IOException e){throw new IllegalStateException(e);}
        byte[] bytes=yaml.getBytes(StandardCharsets.UTF_8);Memory text=new Memory(bytes.length);text.write(0,bytes,0,bytes.length);
        // repr(C) TeamParams: uint8 team number, padding, Color field, Color goalkeeper.
        Memory teams=new Memory(24);teams.clear();teams.setByte(0,(byte)home);teams.setInt(4,0);teams.setInt(8,2);
        teams.setByte(12,(byte)away);teams.setInt(16,1);teams.setInt(20,5);
        TestParams test=new TestParams();test.noDelay=(byte)(noDelay?1:0);test.write();
        params=fn("gc_params_new").invokePointer(new Object[]{text,new NativeLong(bytes.length),teams,0,0,test});
        controller=fn("gc_new").invokePointer(new Object[]{params});
        if(params==null||controller==null)throw new IllegalStateException("Official GC did not initialize");
    }
    public long milliseconds(){return milliseconds;}
    /** Delta time, driven by the Minecraft simulation clock; GC timers stop with a paused world. */
    public void advance(long delta){requireOpen();if(delta<0)throw new IllegalArgumentException("Negative time");if(delta==0)return;fn("gc_seek").invokeVoid(new Object[]{controller,delta});milliseconds+=delta;}
    public boolean action(String action,int side,int value,int other) {
        requireOpen();
        if(side<0||side>1)throw new IllegalArgumentException("side must be home/away");
        Pointer command;
        Object[] args;
        String function;
        Memory optionalSide=null;
        switch(action) {
            case "ready" -> {function="start_set_play";optionalSide=new Memory(4);optionalSide.setInt(0,side);args=new Object[]{optionalSide,1};}
            case "setplay" -> {if(value<2||value>7)throw new IllegalArgumentException("Set play range 2..7");function="start_set_play";optionalSide=new Memory(4);optionalSide.setInt(0,side);args=new Object[]{optionalSide,value};}
            case "set" -> {function="wait_for_set_play";args=new Object[]{};}
            case "play" -> {function="free_set_play";args=new Object[]{};}
            case "finishplay" -> {function="finish_set_play";args=new Object[]{};}
            case "goal" -> {function="goal";args=new Object[]{side};}
            case "stop","resume" -> {function="stop_play";args=new Object[]{(byte)(action.equals("resume")?1:0)};}
            case "finish" -> {function="finish_half";args=new Object[]{};}
            case "half" -> {function="switch_half";args=new Object[]{};}
            case "extra" -> {function="start_extra_time";args=new Object[]{};}
            case "shootout" -> {function="start_penalty_shootout";args=new Object[]{side};}
            case "waitshot" -> {function="wait_for_penalty_shot";args=new Object[]{};}
            case "freeshot" -> {function="free_penalty_shot";args=new Object[]{};}
            case "finishshot" -> {function="finish_penalty_shot";args=new Object[]{};}
            case "selectshot" -> {checkPlayer(value);function="select_penalty_shot_player";args=new Object[]{side,(byte)value,(byte)(other!=0?1:0)};}
            case "penalty" -> {checkPlayer(value);if(other<0||other>11)throw new IllegalArgumentException("Penalty call range 0..11");function="penalize";args=new Object[]{side,(byte)value,other};}
            case "unpenalty" -> {checkPlayer(value);function="unpenalize";args=new Object[]{side,(byte)value,(byte)0};}
            case "keeper" -> {checkPlayer(value);function="select_goalkeeper";args=new Object[]{side,(byte)value};}
            case "substitute" -> {checkPlayer(value);checkPlayer(other);function="substitute";args=new Object[]{side,(byte)value,(byte)other};}
            case "timeout" -> {function="timeout";optionalSide=new Memory(4);optionalSide.setInt(0,side);args=new Object[]{optionalSide};}
            case "refereetimeout" -> {function="timeout";args=new Object[]{null};}
            case "additional" -> {function="add_additional_time";args=new Object[]{};}
            case "stuck" -> {function="global_game_stuck";args=new Object[]{};}
            default -> throw new IllegalArgumentException("Unknown official action "+action);
        }
        command=fn("gc_action_"+function).invokePointer(args);
        byte accepted=(Byte)fn("gc_apply").invoke(Byte.class,new Object[]{controller,command,2});
        if(accepted!=0)journal.add(new Event(milliseconds,action,side,value,other));return accepted!=0;
    }
    private static void checkPlayer(int value){if(value<1||value>20)throw new IllegalArgumentException("Player number range 1..20");}
    private void requireOpen(){if(controller==null)throw new IllegalStateException("Official GameController has been closed");}
    public byte[] packet(boolean truth) {
        requireOpen();
        Memory packet=new Memory(158);fn("gc_read").invokeVoid(new Object[]{controller,(byte)(packetNumber++),(byte)(truth?1:0),packet});return packet.getByteArray(0,158);
    }
    public GameControlPacket state(boolean truth){return GameControlPacket.decode(packet(truth),truth);}
    public NbtCompound save(){
        NbtCompound out=new NbtCompound();out.putInt("players",players);out.putInt("home",home);out.putInt("away",away);out.putBoolean("noDelay",noDelay);out.putInt("division",division);out.putLong("milliseconds",milliseconds);
        out.putString("sourceCommit",SOURCE_COMMIT);NbtList list=new NbtList();for(Event e:journal){NbtCompound n=new NbtCompound();n.putLong("time",e.milliseconds);n.putString("action",e.action);n.putInt("side",e.side);n.putInt("value",e.value);n.putInt("other",e.other);list.add(n);}out.put("journal",list);return out;
    }
    /** Replays accepted actions against the same pinned official rules, including automatic timers. */
    public static OfficialGameController restore(NbtCompound n){
        if(!SOURCE_COMMIT.equals(n.getString("sourceCommit")))throw new IllegalArgumentException("Saved match uses another GC rules release");
        OfficialGameController gc=new OfficialGameController(n.getInt("players"),n.getInt("home"),n.getInt("away"),n.getBoolean("noDelay"),n.contains("division")?n.getInt("division"):2);
        try{NbtList list=n.getList("journal",10);for(int i=0;i<list.size();i++){NbtCompound e=list.getCompound(i);gc.advance(e.getLong("time")-gc.milliseconds);if(!gc.action(e.getString("action"),e.getInt("side"),e.getInt("value"),e.getInt("other")))throw new IllegalStateException("Saved official action replay diverged");}gc.advance(n.getLong("milliseconds")-gc.milliseconds);return gc;}catch(RuntimeException failure){gc.close();throw failure;}
    }
    @Override public void close(){if(controller!=null){fn("gc_destroy").invokeVoid(new Object[]{controller});controller=null;}if(params!=null){fn("gc_params_destroy").invokeVoid(new Object[]{params});params=null;}}
}
