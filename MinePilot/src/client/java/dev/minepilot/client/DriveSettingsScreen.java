package dev.minepilot.client;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.option.KeybindsScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.CheckboxWidget;
import net.minecraft.client.gui.widget.CyclingButtonWidget;
import net.minecraft.screen.ScreenTexts;
import net.minecraft.text.Text;

final class DriveSettingsScreen extends Screen {
    private final Screen parent;
    DriveSettingsScreen(Screen parent) {
        super(Text.translatable("hud.minepilot.settings"));
        this.parent=parent instanceof DriveTaskScreen?null:parent;
    }
    @Override public boolean shouldPause() { return false; }
    @Override protected void init() {
        var options=DriveClient.hudOptions();
        int controlWidth=Math.min(280,width-32),x=(width-controlWidth)/2;
        int warningHeight=DriveClient.takeoverConflicts(client)?
            textRenderer.wrapLines(Text.translatable("feedback.minepilot.key_conflict"),Math.max(1,width-32)).size()*11:0;
        int y=Math.max(36+warningHeight,height/2-90);
        addDrawableChild(CyclingButtonWidget.<DriveHudOptions.Position>builder(position->Text.translatable(position.key()))
            .values(DriveHudOptions.Position.values()).initially(options.position)
            .build(x,y,controlWidth,20,Text.translatable("hud.minepilot.position"),
                (button,value)->{options.position=value;DriveClient.saveHudOptions();}));
        addDrawableChild(CheckboxWidget.builder(Text.translatable("hud.minepilot.markers"),textRenderer)
            .pos(x,y+30).checked(options.markers)
            .callback((box,checked)->{options.markers=checked;DriveClient.saveHudOptions();}).build());
        addDrawableChild(CheckboxWidget.builder(Text.translatable("hud.minepilot.debug"),textRenderer)
            .pos(x,y+58).checked(options.debug)
            .callback((box,checked)->{options.debug=checked;DriveClient.saveHudOptions();}).build());
        addDrawableChild(CheckboxWidget.builder(Text.translatable("hud.minepilot.toggle_command"),textRenderer)
            .pos(x,y+86).checked(options.toggleCommand)
            .callback((box,checked)->{DriveClient.cancelPointer();options.toggleCommand=checked;DriveClient.saveHudOptions();}).build());
        addDrawableChild(ButtonWidget.builder(Text.translatable("controls.keybinds"),
            button->client.setScreen(new KeybindsScreen(this,client.options))).dimensions(x,y+116,controlWidth,20).build());
        int half=(controlWidth-8)/2;
        addDrawableChild(ButtonWidget.builder(Text.translatable("controls.reset"),
            button->{DriveClient.cancelPointer();options.reset();DriveClient.saveHudOptions();clearAndInit();}).dimensions(x,y+146,half,20).build());
        addDrawableChild(ButtonWidget.builder(ScreenTexts.DONE,button->close())
            .dimensions(x+half+8,y+146,controlWidth-half-8,20).build());
    }
    @Override public void render(DrawContext draw,int mouseX,int mouseY,float delta) {
        super.render(draw,mouseX,mouseY,delta);
        draw.drawCenteredTextWithShadow(textRenderer,title,width/2,16,0xfff2f5f3);
        if(DriveClient.takeoverConflicts(client)) {
            var lines=textRenderer.wrapLines(Text.translatable("feedback.minepilot.key_conflict"),Math.max(1,width-32));
            int y=30;
            for(var line:lines){draw.drawCenteredTextWithShadow(textRenderer,line,width/2,y,0xffffcf75);y+=11;}
        }
    }
    @Override public void close() { client.setScreen(parent); }
}
