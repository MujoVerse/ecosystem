package dev.minepilot.client;

import dev.minepilot.client.drone.DroneClient;
import dev.mujobots.api.client.RobotViewHooks;
import net.fabricmc.api.ClientModInitializer;

public final class MinePilotClient implements ClientModInitializer {
    @Override public void onInitializeClient(){
        DriveClient.install();
        DroneClient.install();
        AgentLabels.install();
        ReplayPromoClient.install();
        RobotViewHooks.registerHeadVisibility(DriveClient::firstPerson);
        RobotViewHooks.registerBodyVisibility(DroneClient::hidesBody);
        RobotViewHooks.registerPlayerCamera(() -> DriveClient.driving() || DroneClient.controlling());
        String smoke=System.getProperty("minepilot.driveSmoke");
        if(smoke!=null)DriveClientSmoke.install(smoke);
    }
}
