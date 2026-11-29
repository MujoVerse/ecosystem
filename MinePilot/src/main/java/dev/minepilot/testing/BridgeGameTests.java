package dev.minepilot.testing;

import com.google.gson.*;
import dev.minepilot.bridge.LocalBridge;
import dev.minepilot.control.RobotDrive;
import dev.minepilot.control.DrivePayload;
import dev.mujobots.MujoBots;
import dev.mujobots.api.*;
import dev.mujobots.entity.RobotEntity;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Blocks;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.test.*;
import net.minecraft.util.math.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Real loopback WebSocket clients, real control admission and native T2 locomotion. */
public final class BridgeGameTests implements FabricGameTest {
    @net.minecraft.test.CustomTestProvider
    public java.util.Collection<net.minecraft.test.TestFunction> installedRobotTests() { return dev.mujobots.testing.PackGameTests.installed(this); }

    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",tickLimit=100000,batchId="minepilot_policy_k1",pack="booster_k1")
    public void k1PolicyBridgeAndPlayerDrive(TestContext context)throws Exception {policyDrive(context,"booster_k1");}
    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",tickLimit=100000,batchId="minepilot_policy_t1",pack="booster_t1")
    public void t1PolicyBridgeAndPlayerDrive(TestContext context)throws Exception {policyDrive(context,"booster_t1");}
    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",tickLimit=100000,batchId="minepilot_policy_go1",pack="unitree_go1")
    public void go1PolicyBridgeAndPlayerDrive(TestContext context)throws Exception {policyDrive(context,"unitree_go1");}
    private void policyDrive(TestContext context,String kind)throws Exception {
        var world=context.getWorld();var server=world.getServer();var bridge=LocalBridge.get(server);bridge.stop();
        // The template's delayed barrier enclosure is at x=12. Keep the real
        // native walking lane outside it, as the MujoBots policy fixtures do.
        BlockPos origin=context.getAbsolutePos(BlockPos.ORIGIN).add(Integer.getInteger("minepilot.policyTestLaneOffset",96),0,0);
        var forced=new ArrayList<ChunkPos>();var centre=new ChunkPos(origin.add(12,4,8));
        for(int x=centre.x-1;x<=centre.x+2;x++)for(int z=centre.z-1;z<=centre.z+1;z++)
            if(!world.getForcedChunks().contains(ChunkPos.toLong(x,z))) {
                world.setChunkForced(x,z,true);forced.add(new ChunkPos(x,z));
            }
        for(int x=0;x<28;x++)for(int z=0;z<16;z++)world.setBlockState(origin.add(x,3,z),Blocks.STONE.getDefaultState());
        var feet=Vec3d.ofBottomCenter(origin.add(5,4,6));
        server.runTasks(()->{world.getChunkManager().executeQueuedTasks();return world.shouldTickEntity(BlockPos.ofFloored(feet));});
        var robot=RobotRegistry.spawnLive(world,kind,feet,-90);
        var player=context.createMockCreativeServerPlayerInWorld();
        boolean[] playerDriving={false},tiltLogged={false};double[] minimumUp={1};
        var listener=dev.mujocraft.world.PhysicsWorld.addStepListener((observedWorld,physics,step,time)->{
            if(observedWorld!=world||!playerDriving[0]||robot.isRemoved())return;
            double[] root=physics.state(robot.model().qualified(robot.rootBody()));
            minimumUp[0]=Math.min(minimumUp[0],1-2*(root[4]*root[4]+root[5]*root[5]));
        });
        bridge.start(0);int port=bridge.port();
        run(context,45,()->{
            double bridgeAdvance;
            try(Client client=new Client(port)) {
                client.hello(readToken(bridge));
                var claim=client.ok("claim","robot",robot.getUuidAsString()).getAsJsonObject();
                var caps=claim.getAsJsonObject("capabilities");
                require(caps.get("shooting").getAsBoolean()==robot.capabilities().shooting()
                    &&caps.get("recovery").getAsBoolean()==robot.capabilities().recovery(),"Policy reports installed skills");
                client.ok("subscribe","robot",robot.getUuidAsString(),"observation_hz",50);
                var start=client.ok("get_observation","robot",robot.getUuidAsString()).getAsJsonObject();
                var end=start;long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
                // GameTests can advance far faster than wall time after physics
                // optimizations. Stop at the measured distance while waiting for
                // the existing observation-count gate, instead of walking out
                // of the forced lane during a fixed two-second wall-clock loop.
                while(true) {
                    boolean moved=end.getAsJsonArray("root_position").get(0).getAsDouble()-start.getAsJsonArray("root_position").get(0).getAsDouble()>.35;
                    client.ok("walk","robot",robot.getUuidAsString(),"vx",moved?0:.5,"vy",0,"yaw",0);
                    if(moved&&client.observations.get()>20)break;
                    require(System.nanoTime()<deadline,"Policy bridge must walk and publish observations before its deadline");
                    Thread.sleep(10);
                    end=client.ok("get_observation","robot",robot.getUuidAsString()).getAsJsonObject();
                }
                bridgeAdvance=end.getAsJsonArray("root_position").get(0).getAsDouble()-start.getAsJsonArray("root_position").get(0).getAsDouble();
                require(bridgeAdvance>.3&&end.get("upright").getAsDouble()>.9,
                    "Policy physically walks through real bridge: advance="+bridgeAdvance+", upright="+end.get("upright"));
                require(client.observations.get()>20,"Policy publishes native observations");
                client.ok("release","robot",robot.getUuidAsString());
            }
            var playerResult=new CompletableFuture<Double>();
            server.submit(()->{
                player.teleport(world,robot.getX()+1,feet.y,robot.getZ(),0,0);
                require(RobotDrive.acquire(robot,player),"Player can enter policy robot");
                double start=robot.getX();
                long startStep=robot.physicsSteps();
                int[] sequence={0};playerDriving[0]=true;
                MujoBots.LOGGER.info("MinePilot policy {} player start: pos={}, origin={}, nativeSteps={}, command={}",
                    kind,robot.getPos(),origin,robot.physicsSteps(),Arrays.toString(robot.walkCommand()));
                for(int x=11;x<=13;x++) {
                    var cells=new ArrayList<String>();
                    for(int y=2;y<=5;y++)cells.add("y="+y+":"+world.getBlockState(origin.add(x,y,6)));
                    MujoBots.LOGGER.info("MinePilot policy lane x={}: {}",x,cells);
                }
                // Player freshness uses world ticks; GameTests do not run at wall-clock 20 Hz.
                context.runAtEveryTick(()->{
                    if(playerResult.isDone())return;
                    try {
                        var drive=RobotDrive.get(robot);
                        if(robot.uprightCosine()<.9&&!tiltLogged[0]) {
                            tiltLogged[0]=true;
                            MujoBots.LOGGER.info("MinePilot policy {} tilt: pos={}, relative={}, upright={}, command={}, input={}, floor={}",
                                kind,robot.getPos(),robot.getPos().subtract(Vec3d.of(origin)),robot.uprightCosine(),
                                Arrays.toString(robot.walkCommand()),drive.status(),world.getBlockState(robot.getBlockPos().down()));
                        }
                        if(robot.physicsSteps()-startStep>=1500) {
                            require(drive.status().getLong("appliedSequence")==sequence[0]-1,"Player inputs reach native controls");
                            require(!drive.status().getBoolean("headAvailable")&&drive.status().getBoolean("shootAvailable")==robot.capabilities().shooting(),"Policy HUD follows installed capabilities");
                            double advance=robot.getX()-start;
                            MujoBots.LOGGER.info("MinePilot policy {} player diagnostics: advance={} m, minUpright={}, nativeSteps={}",
                                kind,advance,minimumUp[0],robot.physicsSteps()-startStep);
                            require(advance>.2&&minimumUp[0]>.9,
                                "MinePilot player input physically drives policy: advance="+advance+", minUpright="+minimumUp[0]);
                            player.stopRiding();
                            require(robot.controlSource()==null&&robot.walkCommand()[0]==0,"Driver exit releases and stops policy");
                            playerResult.complete(advance);
                        } else drive.receive(player,new DrivePayload(robot.getId(),drive.status().getLong("session"),sequence[0]++,
                            DrivePayload.MANUAL,DrivePayload.FORWARD|DrivePayload.SNEAK,0,0,0,0,0,0,.5));
                    }catch(RuntimeException failure){playerResult.completeExceptionally(failure);}
                });
            }).get(3,TimeUnit.SECONDS);
            double playerAdvance=playerResult.get(15,TimeUnit.SECONDS);
            MujoBots.LOGGER.info("MinePilot policy {} acceptance: bridgeAdvance={} m, playerAdvance={} m",kind,bridgeAdvance,playerAdvance);
        },()->{
            bridge.stop();robot.discard();player.discard();
            try{listener.close();}catch(Exception error){throw new IllegalStateException(error);}
            for(var chunk:forced)world.setChunkForced(chunk.x,chunk.z,false);
        });
    }

    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",tickLimit=40,batchId="minepilot_fixture_restart",pack="t2,g1")
    public void secondFixtureInitializationReusesRegistryRobots(TestContext context) {
        var world=context.getWorld();
        var first=context.getAbsolute(new Vec3d(4.5,4,5.5));
        var second=first.add(12,0,0);
        var bounds=new Box(first.add(-2,-2,-2),second.add(2,4,2));
        context.assertTrue(BridgeE2eFixture.initializeRobots(world,bounds,first,second)==2,"First fixture initialization spawns both robots");
        var robots=world.getEntitiesByClass(RobotEntity.class,bounds,e->true);
        try {
            context.assertTrue(robots.size()==2,"Fixture has exactly two generic entities");
            context.assertTrue(BridgeE2eFixture.initializeRobots(world,bounds,first,second)==0,"Second fixture initialization spawns nothing without relying on a marker");
            context.assertTrue(world.getEntitiesByClass(RobotEntity.class,bounds,e->true).size()==2,"Registry identity prevents duplicates");
        } finally {robots.forEach(RobotEntity::discard);}
        context.complete();
    }

    @GameTest(templateName="mujocraft:test_room",tickLimit=100000,batchId="minepilot_bridge_auth")
    public void opOnlyStartupFallsBackAndRejectsBadAndReusedTokens(TestContext context) throws Exception {
        var server=context.getWorld().getServer();var bridge=LocalBridge.get(server);bridge.stop();
        var dispatcher=server.getCommandManager().getDispatcher();
        boolean refused=false;
        try {dispatcher.execute("minepilot bridge start 0",server.getCommandSource().withLevel(0));}
        catch(com.mojang.brigadier.exceptions.CommandSyntaxException expected) {refused=true;}
        context.assertTrue(refused&&!bridge.running(),"OP level <2 must not start bridge");
        try(ServerSocket occupied=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))) {
            int requested=occupied.getLocalPort();
            context.assertTrue(dispatcher.execute("minepilot bridge start "+requested,server.getCommandSource().withLevel(2))==1,"OP2 start command succeeds");
            context.assertTrue(bridge.port()!=requested&&bridge.port()>0,"Busy port falls back to an actual free port");
        }
        String token=readToken(bridge);int port=bridge.port();
        run(context,0,()-> {
            try(Client bad=new Client(port)) {
                JsonObject reply=bad.request("hello","token","wrong");
                require(!reply.get("ok").getAsBoolean()&&reply.getAsJsonObject("error").get("code").getAsString().equals("auth"),"Wrong token rejected");
                bad.closed.get(3,TimeUnit.SECONDS);
            }
            try(Client good=new Client(port)) {good.hello(token);require(!readToken(bridge).equals(token),"Successful hello rotates single-use token");}
            try(Client reused=new Client(port)) {require(!reused.request("hello","token",token).get("ok").getAsBoolean(),"Consumed token cannot be reused");reused.closed.get(3,TimeUnit.SECONDS);}
            try {require(Files.getPosixFilePermissions(bridge.discoveryFile()).equals(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")),"Discovery token is mode 0600");}
            catch(UnsupportedOperationException ignored) { }
        },()->{bridge.stop();context.assertTrue(!Files.exists(bridge.discoveryFile()),"Stop removes discovery token");});
    }

    // The asynchronous WebSocket probe sleeps in wall time; a fast native
    // runner can consume 500 game ticks before its final disconnect checks.
    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",tickLimit=100000,batchId="minepilot_bridge_drive")
    public void agentWalkPlayerConflictTakeoverReleaseAndDisconnect(TestContext context) throws Exception {
        var world=context.getWorld();var server=world.getServer();var bridge=LocalBridge.get(server);bridge.stop();
        BlockPos origin=context.getAbsolutePos(BlockPos.ORIGIN);
        for(int x=0;x<24;x++) for(int z=0;z<16;z++)world.setBlockState(origin.add(x,3,z),Blocks.STONE.getDefaultState());
        Vec3d feet=Vec3d.ofBottomCenter(origin.add(5,4,6));RobotEntity robot=dev.mujobots.api.RobotRegistry.spawnLive(world,"t2",feet,-90);
        String robotId=robot.getUuidAsString();
        var player=context.createMockCreativeServerPlayerInWorld();
        bridge.start(0);int port=bridge.port();
        AtomicBoolean blocked=new AtomicBoolean(false);
        RobotCommandRules.register(new RobotCommandRules.Rule(){@Override public boolean motionAllowed(UUID id){return !id.equals(robot.getUuid())||!blocked.get();}});
        run(context,45,()-> {
            String id=robotId;
            try(Client client=new Client(port)) {
                client.hello(readToken(bridge));JsonObject claimed=client.ok("claim","robot",id).getAsJsonObject();
                JsonObject clamped=client.ok("walk","robot",id,"vx",100,"vy",-100,"yaw",100).getAsJsonObject();
                require(clamped.get("vx").getAsDouble()==claimed.getAsJsonObject("capabilities").get("maximumForward").getAsDouble(),"WALK reply reports clamped capabilities");
                client.ok("walk","robot",id,"vx",0,"vy",0,"yaw",0);
                require(!client.request("chase","robot",id,"target",Map.of("x",1)).get("ok").getAsBoolean(),"Malformed target returns an error without killing session");
                client.ok("subscribe","robot",id,"observation_hz",50,"events",List.of("chat","released","recovery","fall"));
                client.ok("name","robot",id,"name","BridgeAda");
                require(server.submit(()-> {
                    RobotEntity restored=dev.mujobots.entity.RobotEntity.of(world, "t2");restored.readNbt(robot.writeNbt(new NbtCompound()));
                    return restored.getAttachedOrElse(LocalBridge.NAME,"").equals("BridgeAda")&&bridge.hasTicket(robot.getUuid());
                }).get(3,TimeUnit.SECONDS),"MinePilot name survives robot NBT and active driver holds chunk ticket");
                JsonObject start=client.ok("get_observation","robot",id).getAsJsonObject();
                for(int i=0;i<20;i++){client.ok("walk","robot",id,"vx",.5,"vy",0,"yaw",0);Thread.sleep(100);}
                JsonObject end=client.ok("get_observation","robot",id).getAsJsonObject();
                double dx=end.getAsJsonArray("root_position").get(0).getAsDouble()-start.getAsJsonArray("root_position").get(0).getAsDouble();
                require(dx>=.3,"Agent native T2 forward displacement >=0.3 m; actual="+dx);
                require(end.get("upright").getAsDouble()>.65,"Driven T2 remains upright");
                require(client.observations.get()>20,"Unique native observations streamed during walk");
                int beforeRebuild=client.observations.get();
                RobotEntity neighbour=server.submit(()->dev.mujobots.api.RobotRegistry.spawnLive(world,"t2",new Vec3d(robot.getX()+5,feet.y,robot.getZ()+3),-90)).get(3,TimeUnit.SECONDS);
                Thread.sleep(150);
                server.submit(neighbour::discard).get(3,TimeUnit.SECONDS);Thread.sleep(150);
                require(client.observations.get()>beforeRebuild+3,"Observation stream survives native scene add/remove rebuilds");
                blocked.set(true);client.ok("walk","robot",id,"vx",1,"vy",0,"yaw",0);Thread.sleep(150);
                require(server.submit(()->robot.walkCommand()[0]==0).get(3,TimeUnit.SECONDS),"Scenario RobotCommandRules gate bridge WALK");blocked.set(false);
                client.ok("walk","robot",id,"vx",1,"vy",0,"yaw",0);Thread.sleep(700);
                require(server.submit(()->robot.walkCommand()[0]==0).get(3,TimeUnit.SECONDS),"WALK command expires without refresh");
                client.ok("release","robot",id);
                require(server.submit(()->!bridge.hasTicket(robot.getUuid())).get(3,TimeUnit.SECONDS),"Explicit release removes ticket immediately");
                require(server.submit(()->{player.teleport(world,robot.getX()+1,feet.y,robot.getZ(),0,0);return RobotDrive.acquire(robot,player);}).get(3,TimeUnit.SECONDS),"Player may claim free robot");
                require(!client.request("claim","robot",id).get("ok").getAsBoolean(),"Agent cannot steal a player-driven robot");
                server.submit(()->player.stopRiding()).get(3,TimeUnit.SECONDS);
                client.ok("claim","robot",id);
                require(server.submit(()->RobotDrive.acquire(robot,player)).get(3,TimeUnit.SECONDS),"Player takeover interrupts agent");
                boolean interrupted=false;
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
                while(System.nanoTime()<deadline&&!interrupted) {
                    JsonObject event=client.events.poll(100,TimeUnit.MILLISECONDS);
                    interrupted=event!=null&&event.get("event").getAsString().equals("released")&&event.getAsJsonObject("data").get("reason").getAsString().equals("Player takeover");
                }
                require(interrupted,"Agent receives released with Player takeover reason");
                require(!client.request("walk","robot",id,"vx",1,"vy",0,"yaw",0).get("ok").getAsBoolean(),"Former owner cannot keep commanding");
                server.submit(()->player.stopRiding()).get(3,TimeUnit.SECONDS);client.ok("claim","robot",id);
                server.submit(()->bridge.chat(player,"@BridgeAda stop")).get(3,TimeUnit.SECONDS);
                boolean chat=false;deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
                while(System.nanoTime()<deadline&&!chat) {JsonObject event=client.events.poll(100,TimeUnit.MILLISECONDS);chat=event!=null&&event.get("event").getAsString().equals("chat");}
                require(chat,"Named player @mention arrives on bridge");
                MujoBots.LOGGER.info("MinePilot bridge T2 real WebSocket forward={} m observations={}",dx,client.observations.get());
            }
            Thread.sleep(150);
            require(server.submit(()->robot.controlSource()==null&&robot.walkCommand()[0]==0).get(3,TimeUnit.SECONDS),"Disconnect releases source and stops WALK");
            long remaining=server.submit(()->bridge.ticketRemainingMillis(robot.getUuid())).get(3,TimeUnit.SECONDS);
            require(remaining>298000&&remaining<=300000,"Disconnect ticket gets five-minute grace; actual ms="+remaining);
        },()->{blocked.set(false);bridge.stop();robot.discard();player.discard();});
    }

    @dev.mujobots.testing.RobotGameTest(templateName="mujocraft:test_room",tickLimit=1600,batchId="minepilot_body_stream",pack="t2,g1")
    public void readOnlyBodiesAreCompleteAtEveryPhysicsStepForT2AndG1(TestContext context) throws Exception {
        var world=context.getWorld();var server=world.getServer();var bridge=LocalBridge.get(server);bridge.stop();
        BlockPos origin=context.getAbsolutePos(BlockPos.ORIGIN);
        for(int x=0;x<28;x++)for(int z=0;z<16;z++)world.setBlockState(origin.add(x,3,z),Blocks.STONE.getDefaultState());
        RobotEntity t2=dev.mujobots.api.RobotRegistry.spawnLive(world,"t2",Vec3d.ofBottomCenter(origin.add(5,4,5)),-90);
        RobotEntity g1=dev.mujobots.api.RobotRegistry.spawnLive(world,"g1",Vec3d.ofBottomCenter(origin.add(18,4,5)),-90);
        String[] ids={t2.getUuidAsString(),g1.getUuidAsString()};int[] counts={32,30};
        bridge.start(0);int port=bridge.port();
        run(context,45,()-> {
            try(Client client=new Client(port)) {
                client.hello(readToken(bridge));
                for(int kind=0;kind<ids.length;kind++) {
                    String id=ids[kind];JsonObject model=client.ok("robot.model","robot",id).getAsJsonObject();
                    JsonArray names=model.getAsJsonArray("body_names");
                    require(names.size()==counts[kind],"ALL named MJCF bodies included, including fixed links");
                    require(model.getAsJsonArray("joint_names").size()==counts[kind],"Ordered MJCF joint list includes free root joint");
                    client.ok("subscribe","robot",id,"observation_hz",0,"body_poses",true);
                    long previous=-1;double previousTime=-1;
                    for(int sample=0;sample<50;) {
                        JsonObject envelope=client.bodyFrames.poll(3,TimeUnit.SECONDS);require(envelope!=null,"Read-only native body stream arrives");
                        if(!envelope.get("robot").getAsString().equals(id))continue;
                        JsonObject frame=envelope.getAsJsonObject("data");JsonArray bodies=frame.getAsJsonArray("bodies");
                        long step=frame.get("native_step").getAsLong();double time=frame.get("sim_time").getAsDouble();
                        if(previous>=0){require(step==previous+1,"Body stream sends every native step");require(Math.abs(time-previousTime-.002)<1e-8,"Body sim time increments by 2 ms");}
                        require(frame.get("model_id").getAsString().equals(model.get("model_id").getAsString()),"Frame/model identity agrees");
                        require(bodies.size()==names.size(),"No native body omitted");
                        for(int i=0;i<bodies.size();i++) {
                            JsonObject body=bodies.get(i).getAsJsonObject();require(body.get("name").equals(names.get(i)),"Original unqualified MJCF body names and order");
                            double norm=0;for(JsonElement q:body.getAsJsonArray("quaternion"))norm+=q.getAsDouble()*q.getAsDouble();
                            require(Math.abs(norm-1)<1e-6,"Native WXYZ quaternion is unit length");
                        }
                        previous=step;previousTime=time;sample++;
                    }
                    require(server.submit(()->t2.controlSource()==null&&g1.controlSource()==null).get(3,TimeUnit.SECONDS),"Viewer never claims either robot");
                    client.ok("subscribe","robot",id,"observation_hz",0,"body_poses",false);
                }
            }
            Thread.sleep(100);
            require(server.submit(()->!bridge.hasViewTicket(t2.getUuid())&&!bridge.hasViewTicket(g1.getUuid())).get(3,TimeUnit.SECONDS),"Observer tickets released on unsubscribe/disconnect");
        },()->{bridge.stop();t2.discard();g1.discard();});
    }

    @FunctionalInterface interface Checked {void run() throws Exception;}
    static void run(TestContext context,int delay,Checked action,Runnable cleanup) {
        AtomicBoolean done=new AtomicBoolean();AtomicReference<Throwable> error=new AtomicReference<>();
        long started=System.nanoTime();
        context.waitAndRun(delay,()->Thread.ofVirtual().name("minepilot-bridge-test").start(()->{try{action.run();}catch(Throwable e){error.set(e);}finally{done.set(true);}}));
        context.runAtEveryTick(()->{
            if(done.getAndSet(false)){cleanup.run();Throwable failure=error.get();if(failure!=null)throw new GameTestException("Bridge test: "+failure);context.complete();}
            else if(System.nanoTime()-started>TimeUnit.SECONDS.toNanos(30)){cleanup.run();throw new GameTestException("Bridge worker exceeded 30 seconds");}
        });
    }
    static void require(boolean condition,String message) {if(!condition)throw new IllegalStateException(message);}
    static String readToken(LocalBridge bridge) throws Exception {return JsonParser.parseString(Files.readString(bridge.discoveryFile())).getAsJsonObject().get("token").getAsString();}
    private static JsonObject object(Object...pairs) {JsonObject value=new JsonObject();Gson gson=new Gson();for(int i=0;i<pairs.length;i+=2)value.add((String)pairs[i],gson.toJsonTree(pairs[i+1]));return value;}
    static final class Client implements WebSocket.Listener,AutoCloseable {
        final WebSocket socket;final AtomicInteger next=new AtomicInteger(),observations=new AtomicInteger();
        final Map<Integer,CompletableFuture<JsonObject>> replies=new ConcurrentHashMap<>();
        final BlockingQueue<JsonObject> events=new LinkedBlockingQueue<>();final CompletableFuture<Void> closed=new CompletableFuture<>();
        final BlockingQueue<JsonObject> bodyFrames=new LinkedBlockingQueue<>();
        final StringBuilder frame=new StringBuilder();
        Client(int port) throws Exception {socket=HttpClient.newHttpClient().newWebSocketBuilder().buildAsync(URI.create("ws://127.0.0.1:"+port),this).get(3,TimeUnit.SECONDS);}
        @Override public void onOpen(WebSocket ws) {ws.request(1);}
        @Override public CompletionStage<?> onText(WebSocket ws,CharSequence data,boolean last) {
            frame.append(data);if(last){JsonObject value=JsonParser.parseString(frame.toString()).getAsJsonObject();frame.setLength(0);
                if(value.has("id")&&!value.get("id").isJsonNull()){var pending=replies.get(value.get("id").getAsInt());if(pending!=null)pending.complete(value);}
                else if(value.get("type").getAsString().equals("event"))events.add(value);
                else if(value.get("type").getAsString().equals("body_pose"))bodyFrames.add(value);else observations.incrementAndGet();
            }ws.request(1);return null;
        }
        @Override public CompletionStage<?> onClose(WebSocket ws,int code,String reason){closed.complete(null);return null;}
        @Override public void onError(WebSocket ws,Throwable error){closed.completeExceptionally(error);replies.values().forEach(f->f.completeExceptionally(error));}
        JsonObject request(String type,Object...fields) throws Exception {
            int id=next.incrementAndGet();var reply=new CompletableFuture<JsonObject>();replies.put(id,reply);
            JsonObject message=object(fields);message.addProperty("v",1);message.addProperty("id",id);message.addProperty("type",type);
            try{socket.sendText(message.toString(),true).get(3,TimeUnit.SECONDS);return reply.get(3,TimeUnit.SECONDS);}finally{replies.remove(id);}
        }
        JsonElement ok(String type,Object...fields) throws Exception {JsonObject reply=request(type,fields);require(reply.get("ok").getAsBoolean(),reply.toString());return reply.get("result");}
        void hello(String token) throws Exception {ok("hello","token",token);}
        @Override public void close(){if(!socket.isOutputClosed())socket.sendClose(WebSocket.NORMAL_CLOSURE,"test complete");}
    }
}
