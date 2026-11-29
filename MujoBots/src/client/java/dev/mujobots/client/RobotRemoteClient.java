package dev.mujobots.client;

import dev.mujobots.remote.RemoteStatusPayload;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

final class RobotRemoteClient {
    private RobotRemoteClient(){}
    static void install(){
        ClientPlayNetworking.registerGlobalReceiver(RemoteStatusPayload.ID,(packet,context)->context.client().execute(()->{
            var n=packet.status();
            if(n.getBoolean("open"))context.client().setScreen(new RobotRemoteScreen(n));
            else if(context.client().currentScreen instanceof RobotRemoteScreen screen)screen.receive(n);
        }));
    }
}
