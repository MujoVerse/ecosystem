package dev.minepilot.bridge;

import com.google.gson.*;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.serialization.Codec;
import dev.minepilot.control.RobotDrive;
import dev.mujobots.api.*;
import dev.mujocraft.world.PhysicsWorld;
import dev.mujocraft.physics.PhysicsBackend;
import dev.mujocraft.physics.Frames;
import net.fabricmc.fabric.api.attachment.v1.*;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.*;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.entity.Entity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.*;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.ChunkPos;
import org.java_websocket.WebSocket;
import org.java_websocket.WebSocketImpl;
import org.java_websocket.server.WebSocketServer;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.drafts.Draft_6455;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.*;
import java.nio.channels.ServerSocketChannel;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;

/** Opt-in loopback transport. Only immutable JSON crosses the network/server-thread boundary. */
public final class LocalBridge {
    static final Logger LOG=LoggerFactory.getLogger("minepilot.bridge");
    private static final Map<MinecraftServer,LocalBridge> INSTANCES=new IdentityHashMap<>();
    public static final AttachmentType<String> NAME=AttachmentRegistry.createPersistent(Identifier.of("minepilot","robot_name"),Codec.STRING);
    private static final ChunkTicketType<UUID> TICKET=ChunkTicketType.create("minepilot_agent",UUID::compareTo);
    private static final ChunkTicketType<UUID> VIEW_TICKET=ChunkTicketType.create("minepilot_body_viewer",UUID::compareTo);
    final MinecraftServer server;
    final Map<UUID,Entity> loaded=new LinkedHashMap<>();
    private final Map<WebSocket,Session> sessions=new LinkedHashMap<>();
    private final Map<UUID,Lease> tickets=new HashMap<>();
    private final Map<UUID,Lease> viewTickets=new HashMap<>();
    private final Map<UUID,BodyModel> bodyModels=new HashMap<>();
    private final Path discovery;
    private Transport transport;
    private String token;
    private long ticks;
    private record Lease(ServerWorld world,ChunkPos chunk,long expires) {}
    public static LocalBridge get(MinecraftServer server) {return INSTANCES.computeIfAbsent(server,LocalBridge::new);}
    private LocalBridge(MinecraftServer server) {
        this.server=server;discovery=FabricLoader.getInstance().getGameDir().resolve("minepilot/bridge.json");
    }
    public static void register() {
        AgentLabelPayload.register();
        PhysicsWorld.addStepListener(LocalBridge::beforePhysicsStep);
        ServerEntityEvents.ENTITY_LOAD.register((entity,world)-> {
            if(entity instanceof ControllableRobot && dev.mujobots.MujoBots.packAvailable(entity)) get(world.getServer()).loaded.put(entity.getUuid(),entity);
        });
        ServerEntityEvents.ENTITY_UNLOAD.register((entity,world)-> {
            if(!(entity instanceof ControllableRobot robot)) return;
            LocalBridge bridge=get(world.getServer());
            if(robot.controlSource() instanceof AgentDrive) robot.releaseControl("Robot unloaded");
            bridge.loaded.remove(entity.getUuid());
            bridge.bodyModels.remove(entity.getUuid());
            bridge.removeViewTicket(entity.getUuid());
            if(entity.getRemovalReason()!=null&&entity.getRemovalReason().shouldDestroy()) BridgeRoster.get(bridge.server).remove(entity.getUuid());
            else BridgeRoster.get(bridge.server).remember(entity.getUuid(),bridge.describe(entity));
        });
        ServerTickEvents.END_SERVER_TICK.register(server->get(server).tick());
        ServerLifecycleEvents.SERVER_STOPPING.register(server-> {
            LocalBridge bridge=INSTANCES.remove(server);if(bridge!=null) bridge.stop();
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(INSTANCES::remove);
        ServerMessageEvents.CHAT_MESSAGE.register((message,sender,params)->get(sender.getServer()).chat(sender,message.getContent().getString()));
        CommandRegistrationCallback.EVENT.register((dispatcher,access,environment)->dispatcher.register(
            CommandManager.literal("minepilot").then(CommandManager.literal("bridge").requires(source->source.hasPermissionLevel(2))
                .then(CommandManager.literal("start").executes(c->startCommand(c.getSource(),8765))
                    .then(CommandManager.argument("port",IntegerArgumentType.integer(0,65535)).executes(c->startCommand(c.getSource(),IntegerArgumentType.getInteger(c,"port")))))
                .then(CommandManager.literal("stop").executes(c->{get(c.getSource().getServer()).stop();c.getSource().sendFeedback(()->Text.literal("MinePilot bridge stopped"),false);return 1;}))
                .then(CommandManager.literal("status").executes(c->{
                    LocalBridge b=get(c.getSource().getServer());
                    c.getSource().sendFeedback(()->Text.literal(b.running()?"MinePilot bridge ws://127.0.0.1:"+b.port()+"; "+b.sessions.size()+" connections; token in "+b.discovery:"MinePilot bridge is off"),false);return 1;
                })))));
    }
    private static int startCommand(ServerCommandSource source,int port) {
        try {
            LocalBridge b=get(source.getServer());if(b.running()) {source.sendFeedback(()->Text.literal("Bridge already running on 127.0.0.1:"+b.port()),false);return 1;}
            b.start(port);
            source.sendFeedback(()->Text.literal("MinePilot bridge ws://127.0.0.1:"+b.port()+"; one-time token: "+b.token+"; discovery: "+b.discovery),false);return 1;
        } catch(IOException e) {source.sendError(Text.literal("Bridge could not start: "+e.getMessage()));return 0;}
    }
    public boolean running() {return transport!=null;}
    public int port() {return transport==null?0:transport.getPort();}
    /** Test clients may read the same local discovery file as Python. Never included in status/observations. */
    public Path discoveryFile() {return discovery;}
    public void start(int requestedPort) throws IOException {
        if(running()) return;
        ServerSocketChannel channel=ServerSocketChannel.open();
        try {channel.bind(new InetSocketAddress("127.0.0.1",requestedPort));}
        catch(BindException busy) {channel.close();channel=ServerSocketChannel.open();channel.bind(new InetSocketAddress("127.0.0.1",0));}
        catch(IOException failure) {channel.close();throw failure;}
        try {transport=new Transport(channel);rotateToken();transport.start();}
        catch(IOException|RuntimeException failure) {channel.close();transport=null;token=null;throw failure;}
    }
    private void rotateToken() throws IOException {
        byte[] bytes=new byte[32];new SecureRandom().nextBytes(bytes);token=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        Files.createDirectories(discovery.getParent());
        // Restrict permissions before writing the token, then atomically replace the discovery record.
        Path temporary;
        try {temporary=Files.createTempFile(discovery.getParent(),"bridge-",".tmp",PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));}
        catch(UnsupportedOperationException e) {temporary=Files.createTempFile(discovery.getParent(),"bridge-",".tmp");}
        try {
            Files.writeString(temporary,BridgeJson.object("v",1,"host","127.0.0.1","port",port(),"token",token).toString());
            try {Files.move(temporary,discovery,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);}
            catch(AtomicMoveNotSupportedException e) {Files.move(temporary,discovery,StandardCopyOption.REPLACE_EXISTING);}
        } finally {Files.deleteIfExists(temporary);}
    }
    public void stop() {
        Transport old=transport;transport=null;token=null;
        for(Session session:List.copyOf(sessions.values())) session.disconnect("Bridge stopped",false);
        sessions.clear();
        for(UUID id:List.copyOf(tickets.keySet())) removeTicket(id);
        for(UUID id:List.copyOf(viewTickets.keySet())) removeViewTicket(id);
        if(old!=null) try {old.stop(1000,"Bridge stopped");} catch(InterruptedException e) {Thread.currentThread().interrupt();}
        try {Files.deleteIfExists(discovery);} catch(IOException e) {LOG.warn("Could not remove bridge discovery file",e);}
    }
    private void tick() {
        ticks++;
        refreshViewTickets();
        long now=System.nanoTime();
        for(var entry:List.copyOf(tickets.entrySet())) {
            Lease lease=entry.getValue();
            if(lease.expires()!=Long.MAX_VALUE&&now>=lease.expires()) {removeTicket(entry.getKey());continue;}
            Entity body=loaded.get(entry.getKey());
            if(lease.expires()==Long.MAX_VALUE&&body!=null) keepTicket(body);
        }
        // Maintain saved discovery even when bridge is off. Ownership is never saved.
        if(ticks%20==0) for(Entity entity:loaded.values()) BridgeRoster.get(server).remember(entity.getUuid(),describe(entity));
        for(Session session:List.copyOf(sessions.values())) {
            if(!session.authenticated&&now-session.opened>TimeUnit.SECONDS.toNanos(5)) session.socket.close(1008,"hello timeout");
            for(var subscription:List.copyOf(session.subscriptions.entrySet())) {
                Entity entity=loaded.get(subscription.getKey());
                if(entity instanceof ControllableRobot robot && !(robot.controlSource() instanceof AgentDrive))
                    session.observe(robot.observation()); // Unclaimed/player sources publish at game-tick rate.
            }
        }
    }
    void keepTicket(Entity body) {
        UUID id=body.getUuid();ServerWorld world=(ServerWorld)body.getWorld();ChunkPos chunk=body.getChunkPos();Lease old=tickets.get(id);
        if(old!=null&&old.world()==world&&old.chunk().equals(chunk)) {tickets.put(id,new Lease(world,chunk,Long.MAX_VALUE));return;}
        // Level 31 (radius 2): centre entity-ticking, neighbours block-ticking for collision terrain.
        world.getChunkManager().addTicket(TICKET,chunk,2,id);
        if(old!=null) old.world().getChunkManager().removeTicket(TICKET,old.chunk(),2,id);
        tickets.put(id,new Lease(world,chunk,Long.MAX_VALUE));
    }
    void finishTicket(UUID id,boolean disconnected) {
        Lease lease=tickets.get(id);
        if(disconnected&&lease!=null) tickets.put(id,new Lease(lease.world(),lease.chunk(),System.nanoTime()+TimeUnit.MINUTES.toNanos(5)));
        else removeTicket(id);
    }
    private void removeTicket(UUID id) {Lease lease=tickets.remove(id);if(lease!=null) lease.world().getChunkManager().removeTicket(TICKET,lease.chunk(),2,id);}
    public boolean hasTicket(UUID id) {return tickets.containsKey(id);}
    public boolean hasViewTicket(UUID id) {return viewTickets.containsKey(id);}
    public long ticketRemainingMillis(UUID id) {Lease lease=tickets.get(id);return lease==null?0:lease.expires()==Long.MAX_VALUE?Long.MAX_VALUE:Math.max(0,TimeUnit.NANOSECONDS.toMillis(lease.expires()-System.nanoTime()));}
    private BodyModel bodyModel(Entity body) {
        if(!(body instanceof PhysicalRobot physical))throw new Fault("unsupported","Robot has no native model");
        var current=physical.model();BodyModel cached=bodyModels.get(body.getUuid());
        if(cached==null||!cached.matches(current)){cached=new BodyModel(current);bodyModels.put(body.getUuid(),cached);}
        return cached;
    }
    private void removeViewTicket(UUID id) {Lease old=viewTickets.remove(id);if(old!=null)old.world().getChunkManager().removeTicket(VIEW_TICKET,old.chunk(),2,id);}
    private void refreshViewTickets() {
        Set<UUID> wanted=new HashSet<>();
        for(Session s:sessions.values())for(var entry:s.subscriptions.entrySet())if(entry.getValue().bodyPoses)wanted.add(entry.getKey());
        for(UUID id:List.copyOf(viewTickets.keySet()))if(!wanted.contains(id))removeViewTicket(id);
        for(UUID id:wanted) {
            Entity body=loaded.get(id);if(body==null)continue;
            ServerWorld world=(ServerWorld)body.getWorld();var chunk=body.getChunkPos();Lease old=viewTickets.get(id);
            if(old!=null&&old.world()==world&&old.chunk().equals(chunk))continue;
            world.getChunkManager().addTicket(VIEW_TICKET,chunk,2,id);removeViewTicket(id);
            viewTickets.put(id,new Lease(world,chunk,Long.MAX_VALUE));
        }
    }
    /** Called on the server thread immediately before each native integration, with all control sources applied. */
    public static void beforePhysicsStep(ServerWorld world,PhysicsBackend physics,long stepIndex,double simulationTime) {
        LocalBridge bridge=INSTANCES.get(world.getServer());if(bridge==null||!bridge.running())return;
        Map<UUID,List<Session>> interested=new LinkedHashMap<>();
        for(Session session:bridge.sessions.values())for(var entry:session.subscriptions.entrySet())
            if(entry.getValue().bodyPoses&&session.socket.isOpen()) {
                Entity body=bridge.loaded.get(entry.getKey());
                if(body!=null&&body.getWorld()==world)interested.computeIfAbsent(entry.getKey(),id->new ArrayList<>()).add(session);
            }
        if(interested.isEmpty())return;
        PhysicsWorld scene=PhysicsWorld.get(world);var anchor=scene.anchor();double[] origin=Frames.toMujoco(anchor.x,anchor.y,anchor.z);
        for(var entry:interested.entrySet()) {
            Entity body=bridge.loaded.get(entry.getKey());BodyModel model=bridge.bodyModel(body);
            java.time.Instant sampled=java.time.Instant.now();long timestamp=sampled.getEpochSecond()*1_000_000_000L+sampled.getNano();
            double[] poses=physics.bodyPoses(model.qualifiedBodies());JsonArray bodies=new JsonArray();
            var names=model.bodyNames();
            for(int i=0;i<names.size();i++) {
                int at=7*i;
                bodies.add(BridgeJson.object("name",names.get(i),"position",new double[]{poses[at]+origin[0],poses[at+1]+origin[1],poses[at+2]+origin[2]},
                    "quaternion",new double[]{poses[at+3],poses[at+4],poses[at+5],poses[at+6]}));
            }
            JsonObject data=BridgeJson.object("robot",body.getUuidAsString(),"model_id",model.id(),"native_step",stepIndex,
                "dimension",world.getRegistryKey().getValue().toString(),
                "sim_time",simulationTime,"sampled_at_unix_ns",timestamp,"frame","mujoco_world_z_up","quaternion_order","wxyz",
                "phase","before_physics_step","scene_anchor_mc",BridgeJson.position(anchor),"bodies",bodies);
            for(Session session:entry.getValue()) {
                Subscription sub=session.subscriptions.get(entry.getKey());
                session.send(BridgeJson.object("v",1,"type","body_pose","robot",body.getUuidAsString(),"seq",++sub.bodySequence,"data",data));
            }
        }
    }
    JsonObject describe(Entity body) {
        ControllableRobot robot=(ControllableRobot)body;
        return BridgeJson.object("uuid",body.getUuidAsString(),"name",body.getAttachedOrElse(NAME,""),
            "type",dev.mujobots.api.RobotRegistry.id(body),"position",BridgeJson.position(body.getPos()),
            "dimension",body.getWorld().getRegistryKey().getValue().toString(),"capabilities",robot.capabilities(),"loaded",true,
            "football",robot.footballCapabilities(),
            "motion_profile",body instanceof dev.mujobots.entity.RobotEntity entity?entity.motionProfile():"default",
            "status",robot.recoveryStatus(),
            "controlled_by",robot.controlSource() instanceof AgentDrive?"agent":robot.controlSource() instanceof RobotDrive?"player":robot.controlSource()==null?"none":"other");
    }
    void observe(RobotObservation observation) {for(Session s:List.copyOf(sessions.values())) s.observe(observation);}
    void event(UUID robot,String event,JsonObject data) {
        for(Session s:List.copyOf(sessions.values())) {
            Subscription sub=s.subscriptions.get(robot);if(sub!=null&&sub.events.contains(event)) s.send(BridgeJson.object("v",1,"type","event","robot",robot.toString(),"event",event,"data",data));
        }
    }
    void released(Session owner,UUID robot,String reason) {
        JsonObject data=BridgeJson.object("reason",reason);
        event(robot,"released",data);
        Subscription subscription=owner.subscriptions.get(robot);
        if(subscription==null||!subscription.events.contains("released"))
            owner.send(BridgeJson.object("v",1,"type","event","robot",robot.toString(),"event","released","data",data));
    }
    /** Public for a same-server test harness; production calls originate in Fabric's player chat event. */
    public void chat(ServerPlayerEntity sender,String message) {
        for(Entity body:loaded.values()) {
            String name=body.getAttachedOrElse(NAME,"");String shortId=body.getUuidAsString().substring(0,8);
            if(mentions(message,shortId)||!name.isEmpty()&&mentions(message,name))
                event(body.getUuid(),"chat",BridgeJson.object("player",sender.getUuidAsString(),"name",sender.getName().getString(),"message",message));
        }
    }
    private static boolean mentions(String text,String alias) {return Pattern.compile("(?<![\\p{L}\\p{N}_-])@"+Pattern.quote(alias)+"(?![\\p{L}\\p{N}_-])",Pattern.CASE_INSENSITIVE|Pattern.UNICODE_CASE).matcher(text).find();}

    private final class Transport extends WebSocketServer {
        private final ConcurrentHashMap<WebSocket,java.util.concurrent.atomic.AtomicInteger> pending=new ConcurrentHashMap<>();
        Transport(ServerSocketChannel channel) {
            super(channel);
            setWebSocketFactory(new org.java_websocket.server.DefaultWebSocketServerFactory() {
                @Override public WebSocketImpl createWebSocket(org.java_websocket.WebSocketAdapter adapter,List<org.java_websocket.drafts.Draft> drafts) {
                    return new WebSocketImpl(adapter,List.of(new Draft_6455(List.of(),65536)));
                }
            });
            setDaemon(true);setConnectionLostTimeout(5);
        }
        @Override public void onOpen(WebSocket socket,ClientHandshake handshake) {
            if(handshake.hasFieldValue("Origin")) {socket.close(1008,"Native local clients only");return;}
            pending.put(socket,new java.util.concurrent.atomic.AtomicInteger());
            server.execute(()->{if(transport==this&&socket.isOpen()) sessions.put(socket,new Session(socket));});
        }
        @Override public void onMessage(WebSocket socket,String message) {
            var count=pending.get(socket);if(count==null)return;
            if(count.incrementAndGet()>256) {count.decrementAndGet();socket.close(1008,"Too many pending requests");return;}
            server.execute(()-> {try {if(transport==this&&socket.isOpen()) {Session session=sessions.get(socket);if(session!=null)session.receive(message);}} finally {count.decrementAndGet();}});
        }
        @Override public void onMessage(WebSocket socket,java.nio.ByteBuffer bytes) {socket.close(1003,"JSON text required");}
        @Override public void onClose(WebSocket socket,int code,String reason,boolean remote) {
            LOG.info("Bridge connection closed: code={}, reason={}, remote={}",code,reason,remote);
            pending.remove(socket);server.execute(()->{Session s=sessions.remove(socket);if(s!=null)s.disconnect("Disconnected",true);});
        }
        @Override public void onError(WebSocket socket,Exception error) {if(socket==null) LOG.error("Bridge transport error",error);}
        @Override public void onStart() {LOG.info("MinePilot bridge listening on 127.0.0.1:{} (token in access-restricted discovery file)",getPort());}
    }
    static final class Subscription {
        final double hz;final Set<String> events;final boolean bodyPoses;long sequence,bodySequence,lastStep=-1;double nextTime=-1;RobotRecoveryStatus.State recovery;boolean fallen;
        Subscription(double hz,Set<String> events,boolean bodyPoses) {this.hz=hz;this.events=events;this.bodyPoses=bodyPoses;}
    }
    final class Session {
        final WebSocket socket;final String id=UUID.randomUUID().toString();final long opened=System.nanoTime();
        final Map<UUID,AgentDrive> drives=new LinkedHashMap<>();final Map<UUID,Subscription> subscriptions=new LinkedHashMap<>();
        boolean authenticated,disconnected;
        Session(WebSocket socket) {this.socket=socket;}
        void send(JsonObject out) {
            if(!socket.isOpen()) return;
            if(socket instanceof WebSocketImpl impl&&impl.outQueue.size()>256) {socket.close(1008,"Consumer too slow");return;}
            try {socket.send(out.toString());} catch(org.java_websocket.exceptions.WebsocketNotConnectedException ignored) { /* onClose releases on server thread */ }
        }
        void receive(String text) {
            JsonElement requestId=JsonNull.INSTANCE;
            try {
                JsonObject request=JsonParser.parseString(text).getAsJsonObject();
                requestId=request.get("id");
                if(requestId==null||!requestId.isJsonPrimitive()||!(requestId.getAsJsonPrimitive().isString()||requestId.getAsJsonPrimitive().isNumber())) throw new IllegalArgumentException("id must be a string or number");
                if(BridgeJson.number(request,"v")!=1) throw new Fault("version","Only v=1 is supported");
                String op=BridgeJson.string(request,"type");JsonElement result;
                if(!authenticated) {
                    if(!op.equals("hello")||token==null||!MessageDigest.isEqual(token.getBytes(java.nio.charset.StandardCharsets.UTF_8),BridgeJson.string(request,"token").getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
                        throw new Fault("auth","First message must be hello with the unused token");
                    }
                    rotateToken();authenticated=true;
                    result=BridgeJson.object("session",id,"protocol",1,"command_timeout_ms",500);
                } else result=handle(op,request);
                send(BridgeJson.object("v",1,"id",requestId,"ok",true,"result",result));
            } catch(Fault e) {error(requestId,e.code,e.getMessage());}
            catch(IllegalArgumentException|IllegalStateException|NullPointerException|JsonParseException|ClassCastException e) {error(requestId,"invalid_request",e.getMessage());}
            catch(IOException e) {error(requestId,"io","Could not rotate local authentication token");}
        }
        private void error(JsonElement id,String code,String message) {send(BridgeJson.object("v",1,"id",id,"ok",false,"error",BridgeJson.object("code",code,"message",message==null?"Invalid request":message)));if(!authenticated)socket.close(1008,"Authentication failed");}
        private JsonElement handle(String op,JsonObject request) {
            if(op.equals("robots.list")) {
                Map<UUID,JsonObject> all=new LinkedHashMap<>(BridgeRoster.get(server).entries);
                loaded.forEach((id,body)->all.put(id,describe(body)));return BridgeJson.GSON.toJsonTree(all.values());
            }
            if(op.equals("players.list")) return BridgeJson.GSON.toJsonTree(server.getPlayerManager().getPlayerList().stream().map(p->BridgeJson.object("uuid",p.getUuidAsString(),"name",p.getName().getString(),"position",BridgeJson.position(p.getPos()),"dimension",p.getWorld().getRegistryKey().getValue().toString())).toList());
            if(op.equals("match.snapshot")) {
                String dimension=request.has("dimension")?BridgeJson.string(request,"dimension"):null;
                JsonObject snapshot=null;
                for(ServerWorld world:server.getWorlds()) {
                    if(dimension!=null&&!dimension.equals(world.getRegistryKey().getValue().toString()))continue;
                    var state=dev.minearena.MineArenaState.ifPresent(world);
                    var match=state==null?null:state.match;if(match==null)continue;
                    if(snapshot!=null)throw new Fault("ambiguous_match","Select a dimension for match.snapshot");
                    snapshot=dev.minearena.football.ChampionMatchView.snapshot(match,world);
                    for(JsonElement entry:snapshot.getAsJsonArray("players")) {
                        var player=entry.getAsJsonObject();Entity entity=world.getEntity(UUID.fromString(player.get("uuid").getAsString()));
                        if(entity instanceof ControllableRobot controlled&&dev.mujobots.MujoBots.packAvailable(entity))player.addProperty("controlled_by",controlled.controlSource() instanceof AgentDrive?"agent":controlled.controlSource() instanceof RobotDrive?"player":controlled.controlSource()==null?"none":"builtin");
                    }
                }
                if(snapshot==null)throw new Fault("no_match","Stage a MineArena match first");return snapshot;
            }
            UUID robotId=UUID.fromString(BridgeJson.string(request,"robot"));Entity body=loaded.get(robotId);
            if(!(body instanceof ControllableRobot robot)) throw new Fault("robot_unavailable","Robot is not loaded; see robots.list");
            switch(op) {
                case "robot.model" -> {return bodyModel(body).describe(robotId.toString(),dev.mujobots.api.RobotRegistry.id(body));}
                case "claim" -> {
                    if(drives.containsKey(robotId)) return describe(body);
                    AgentDrive drive=new AgentDrive(LocalBridge.this,this,body);
                    if(!robot.claimControl(drive)) {
                        if(robot.recoveryStatus().state()==RobotRecoveryStatus.State.FAILED)
                            throw new Fault("robot_failed",robot.recoveryStatus().message());
                        throw new Fault("controlled","Robot already has a controller (player takeover has priority)");
                    }
                    drives.put(robotId,drive);keepTicket(body);AgentLabelPayload.publish(body,true);return describe(body);
                }
                case "release" -> {owned(robotId);robot.releaseControl("Agent released");return BridgeJson.object("released",true);}
                case "name" -> {
                    owned(robotId);String name=BridgeJson.string(request,"name");
                    if(!name.matches("[\\p{L}\\p{N}_-]{1,32}")) throw new IllegalArgumentException("name must have 1–32 letters, digits, underscores or hyphens");
                    for(var value:BridgeRoster.get(server).entries.values()) if(!value.get("uuid").getAsString().equals(robotId.toString())&&value.get("name").getAsString().equalsIgnoreCase(name)) throw new Fault("name_conflict","Name already in use");
                    for(Entity e:loaded.values()) if(e!=body&&e.getAttachedOrElse(NAME,"").equalsIgnoreCase(name)) throw new Fault("name_conflict","Name already in use");
                    body.setAttached(NAME,name);BridgeRoster.get(server).remember(robotId,describe(body));return describe(body);
                }
                case "subscribe" -> {
                    double hz=request.has("observation_hz")?BridgeJson.number(request,"observation_hz"):20;
                    if(hz<0||hz>50)throw new IllegalArgumentException("observation_hz must be in [0,50]");
                    Set<String> events=new HashSet<>();
                    if(request.has("events")) for(JsonElement e:request.getAsJsonArray("events")) {String name=e.getAsString();if(!Set.of("recovery","fall","released","chat").contains(name))throw new IllegalArgumentException("Unknown event "+name);events.add(name);}
                    boolean bodyPoses=false;
                    if(request.has("body_poses")) {
                        if(!request.get("body_poses").isJsonPrimitive()||!request.getAsJsonPrimitive("body_poses").isBoolean())throw new IllegalArgumentException("body_poses must be a boolean");
                        bodyPoses=request.get("body_poses").getAsBoolean();
                    }
                    if(bodyPoses)bodyModel(body);
                    subscriptions.put(robotId,new Subscription(hz,events,bodyPoses));refreshViewTickets();
                    return BridgeJson.object("observation_hz",hz,"events",events,"body_poses",bodyPoses,"body_pose_hz",bodyPoses?500:0,"body_pose_phase","before_physics_step");
                }
                case "get_observation" -> {return BridgeJson.observation(robot.observation());}
                case "walk" -> {AgentDrive drive=owned(robotId);drive.walk(BridgeJson.number(request,"vx"),BridgeJson.number(request,"vy"),BridgeJson.number(request,"yaw"));return drive.command();}
                case "shoot" -> {owned(robotId).shoot(UUID.fromString(BridgeJson.string(request,"ball")),BridgeJson.number(request,"heading"),BridgeJson.number(request,"speed"));return BridgeJson.object("accepted",true,"expires_ms",500);}
                case "football.capabilities" -> {return BridgeJson.GSON.toJsonTree(robot.footballCapabilities());}
                case "football.models" -> {
                    if(!(body instanceof dev.mujobots.entity.RobotEntity entity))throw new Fault("unsupported","Robot has no pack model catalog");
                    return BridgeJson.GSON.toJsonTree(dev.mujobots.api.FootballModels.candidates(
                        dev.mujobots.api.RobotMotionProfiles.select(entity.definition(),entity.motionProfile())));
                }
                case "motion.profiles" -> {
                    if(!(body instanceof dev.mujobots.entity.RobotEntity entity))throw new Fault("unsupported","Robot has no motion profiles");
                    return BridgeJson.object("selected",entity.motionProfile(),"profiles",dev.mujobots.api.RobotMotionProfiles.profiles(entity.definition()));
                }
                case "football" -> {
                    double foot=request.has("foot")?BridgeJson.number(request,"foot"):0;
                    if(foot!=Math.rint(foot)||foot<0||foot>2)throw new IllegalArgumentException("foot must be 0, 1 or 2");
                    owned(robotId).football(new dev.mujobots.api.FootballRequest(
                        dev.mujobots.api.FootballAction.valueOf(BridgeJson.string(request,"action").toUpperCase(Locale.ROOT)),
                        UUID.fromString(BridgeJson.string(request,"ball")),BridgeJson.number(request,"heading"),BridgeJson.number(request,"speed"),(int)foot));
                    return BridgeJson.object("accepted",true,"expires_ms",500);
                }
                case "football.cancel" -> {
                    owned(robotId).stop();
                    if(body instanceof dev.mujobots.api.PhysicalRobot physical)physical.stopMotion();
                    return BridgeJson.object("cancelled",true);
                }
                case "head" -> {owned(robotId).head(BridgeJson.number(request,"yaw"),BridgeJson.number(request,"pitch"));return BridgeJson.object("accepted",true);}
                case "recover" -> {owned(robotId).stop();if(!robot.requestRecovery())throw new Fault("recovery_unavailable","Robot is upright, recovering, or has no recovery policy");return BridgeJson.object("accepted",true);}
                case "chase" -> {
                    JsonArray a=request.getAsJsonArray("target");if(a.size()!=3)throw new IllegalArgumentException("target needs [x,y,z]");
                    double[] p=new double[3];for(int i=0;i<3;i++) {p[i]=a.get(i).getAsDouble();if(!Double.isFinite(p[i]))throw new IllegalArgumentException("target must be finite");}
                    owned(robotId).chase(new net.minecraft.util.math.Vec3d(p[0],p[1],p[2]));return BridgeJson.object("accepted",true);
                }
                default -> throw new Fault("unknown_type","Unknown message type "+op);
            }
        }
        private AgentDrive owned(UUID id) {AgentDrive drive=drives.get(id);if(drive==null)throw new Fault("not_owner","Claim this robot first");return drive;}
        void observe(RobotObservation observation) {
            Subscription sub=subscriptions.get(observation.robotId());if(sub==null)return;
            var state=observation.recovery().state();
            if(state!=sub.recovery) {
                if(sub.recovery!=null) {
                    if(sub.events.contains("recovery"))send(BridgeJson.object("v",1,"type","event","robot",observation.robotId().toString(),"event","recovery","data",BridgeJson.object("previous",sub.recovery.name(),"recovery",observation.recovery())));
                }
                sub.recovery=state;
            }
            boolean fallen=observation.upright()<.5||state==RobotRecoveryStatus.State.FALLING||state==RobotRecoveryStatus.State.FALLEN;
            if(fallen&&!sub.fallen&&sub.events.contains("fall")) send(BridgeJson.object("v",1,"type","event","robot",observation.robotId().toString(),"event","fall","data",BridgeJson.observation(observation)));
            sub.fallen=fallen;
            // World step stays monotonic across scene rebuilds; the native model's own time may reset.
            double sampleTime=observation.worldSubsteps()*.002;
            if(sub.hz==0||observation.worldSubsteps()==sub.lastStep||sampleTime+1e-8<sub.nextTime) return;
            sub.lastStep=observation.worldSubsteps();sub.nextTime=sampleTime+1/sub.hz;
            send(BridgeJson.object("v",1,"type","observation","robot",observation.robotId().toString(),"seq",++sub.sequence,"data",BridgeJson.observation(observation)));
        }
        void disconnect(String reason,boolean grace) {
            if(disconnected)return;disconnected=true;
            for(AgentDrive drive:List.copyOf(drives.values())) {drive.disconnecting=grace;drive.robot.releaseControl(reason);}
            subscriptions.clear();refreshViewTickets();socket.close(1001,reason);
        }
    }
    static final class Fault extends RuntimeException {final String code;Fault(String code,String message){super(message);this.code=code;}}
}
