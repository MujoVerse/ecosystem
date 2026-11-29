package dev.minearena.client;

import dev.minearena.MatchStatusPayload;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

/** Match UI belongs to the scenario mod and works independently of robot teleoperation. */
public final class MineArenaClient implements ClientModInitializer {
    static NbtCompound status=new NbtCompound();
    private static KeyBinding console;
    @Override public void onInitializeClient(){
        FootballItemRenderer.install();
        ClientPlayNetworking.registerGlobalReceiver(MatchStatusPayload.ID,(packet,context)->context.client().execute(()->{
            status=packet.status().copy();
            if(context.client().currentScreen instanceof ArenaManagementScreen screen)screen.receive(status);
        }));
        console=KeyBindingHelper.registerKeyBinding(new KeyBinding("key.minearena.console",InputUtil.Type.KEYSYM,GLFW.GLFW_KEY_F6,"category.minearena"));
        ClientTickEvents.END_CLIENT_TICK.register(client->{while(console.wasPressed())if(client.player!=null)client.setScreen(new ArenaManagementScreen());if(client.world==null)status=new NbtCompound();});
        net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback.EVENT.register((dispatcher,access)->
            dispatcher.register(net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.literal("arenamanager")
                .executes(context->{context.getSource().getClient().send(()->context.getSource().getClient().setScreen(new ArenaManagementScreen()));return 1;})));
        HudRenderCallback.EVENT.register((draw,counter)->hud(draw));
        String football=System.getProperty("minearena.football",System.getProperty("mujobots.football"));if(football!=null)FootballClient.install(football);
        String render=System.getProperty("minearena.renderCheck",System.getProperty("mujobots.renderCheck"));if(render!=null)RenderSyncClient.install(render);
    }
    private static void hud(DrawContext draw){
        MinecraftClient c=MinecraftClient.getInstance();if(c.options.hudHidden||c.player==null||!status.getBoolean("active"))return;
        int width=draw.getScaledWindowWidth(),half=Math.min(143,Math.max(70,(width-160)/2));
        int mid=Math.min(width-half-7,Math.max(width/2,153+half)),seconds=status.getInt("seconds"),abs=Math.abs(seconds);
        Text score=ArenaManagementScreen.tr("score",status.getInt("home"),status.getInt("away"));
        String phase=(status.getBoolean("firstHalf")?"1":"2")+"  "+(seconds<0?"+":"")+String.format(java.util.Locale.ROOT,"%02d:%02d",abs/60,abs%60)+"  "+
            ArenaManagementScreen.tr("phase."+status.getString("state").toLowerCase(java.util.Locale.ROOT)).getString();
        if(status.getBoolean("stopped"))phase+="  "+ArenaManagementScreen.tr("stopped").getString();
        draw.fill(mid-half,7,mid+half,52,0xb51c2825);
        draw.drawCenteredTextWithShadow(c.textRenderer,score,mid,14,0xffffff);
        draw.drawCenteredTextWithShadow(c.textRenderer,c.textRenderer.trimToWidth(phase,half*2-10),mid,29,0xdee7f0);
    }
}
