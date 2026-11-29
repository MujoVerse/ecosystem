package dev.minepilot.client;

import dev.minepilot.client.drone.DroneClient;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.text.Text;

final class DriveHud {
    private static final int TEXT=0xfff2f5f3, MUTED=0xffbdc8c4, ACCENT=0xff71efcc, WARNING=0xffffcf75;
    private static final int PANEL_WIDTH=336, PANEL_HEIGHT=73;
    private DriveHud() {}

    static void render(DrawContext draw, RenderTickCounter counter) {
        MinecraftClient client=MinecraftClient.getInstance();
        if(client.player==null||client.options.hudHidden||DroneClient.controlling()
            ||client.currentScreen!=null&&!(client.currentScreen instanceof DriveTaskScreen))return;
        var robot=DriveClient.activeRobot(client);
        if(robot==null) {
            var target=DriveClient.aimedDevice(client);
            String feedback=DriveClient.feedback();
            if(target!=null) {
                String action=DriveClient.takeoverConflicts(client)?t("feedback.minepilot.key_conflict"):
                    t("hud.minepilot.enter",DriveClient.TAKEOVER.getBoundKeyLocalizedText());
                prompt(draw,target.getName().getString()+"\n"+action,draw.getScaledWindowWidth()/2,
                    draw.getScaledWindowHeight()/2+24);
            } else if(!feedback.isEmpty()) {
                prompt(draw,feedback,draw.getScaledWindowWidth()/2,draw.getScaledWindowHeight()-66);
            }
            return;
        }
        NbtCompound state=DriveClient.status(robot);
        String mode=state.getString("mode"), recovery=state.getString("recoveryState");
        boolean unstable=!recovery.isEmpty()&&!"READY".equals(recovery);
        String badge=unstable?t("recovery.minepilot."+recovery.toLowerCase(java.util.Locale.ROOT)):
            DriveClient.commandPointer()?t(DriveClient.hudOptions().toggleCommand?"hud.minepilot.command_latched":"hud.minepilot.command"):
                "CHASE".equals(mode)&&state.getBoolean("preciseArrival")?t("hud.minepilot.precise"):
                "WATCH".equals(mode)&&!state.getBoolean("motionSettled")?t("hud.minepilot.decelerating"):
                t("mode.minepilot."+mode.toLowerCase(java.util.Locale.ROOT));
        var box=DriveHudLayout.place(draw.getScaledWindowWidth(),draw.getScaledWindowHeight(),
            PANEL_WIDTH,PANEL_HEIGHT,DriveClient.hudOptions().position);
        panel(draw,box,unstable?WARNING:ACCENT);
        int badgeWidth=Math.min(client.textRenderer.getWidth(badge),box.width()/2);
        clipped(draw,robot.getName().getString(),box.x()+9,box.y()+8,box.width()-badgeWidth-28,TEXT);
        clipped(draw,badge,box.x()+box.width()-badgeWidth-9,box.y()+8,badgeWidth,unstable?WARNING:ACCENT);

        String feedback=DriveClient.feedback();
        String detail=feedback.isEmpty()?detail(client,state,robot):feedback;
        wrapped(draw,detail,box.x()+9,box.y()+23,box.width()-18,2,TEXT);
        String hints;
        if(state.getBoolean("recoveryOwnsBody"))
            hints=t("hud.minepilot.recovery_actions",DriveClient.LEAVE.getBoundKeyLocalizedText(),
                client.options.togglePerspectiveKey.getBoundKeyLocalizedText(),DriveClient.SETTINGS.getBoundKeyLocalizedText());
        else if(DriveClient.takeoverConflicts(client))
            hints=t("hud.minepilot.actions_conflict",DriveClient.COMMAND.getBoundKeyLocalizedText(),
                DriveClient.STOP.getBoundKeyLocalizedText(),DriveClient.LEAVE.getBoundKeyLocalizedText(),
                client.options.togglePerspectiveKey.getBoundKeyLocalizedText(),DriveClient.SETTINGS.getBoundKeyLocalizedText());
        else
            hints=t("hud.minepilot.actions",DriveClient.COMMAND.getBoundKeyLocalizedText(),DriveClient.TAKEOVER.getBoundKeyLocalizedText(),
                DriveClient.STOP.getBoundKeyLocalizedText(),DriveClient.LEAVE.getBoundKeyLocalizedText(),
                client.options.togglePerspectiveKey.getBoundKeyLocalizedText(),DriveClient.SETTINGS.getBoundKeyLocalizedText());
        wrapped(draw,hints,box.x()+9,box.y()+48,box.width()-18,2,MUTED);

        if(DriveClient.commandPointer()&&!DriveClient.protectedBody(state)&&DriveClient.preview()!=null) {
            boolean ball=DriveClient.draftBall()!=null;
            String hint=DriveClient.shotDragging()?t("hud.minepilot.shoot",DriveClient.format(DriveClient.shotSpeed())):
                DriveClient.preciseRequested()?t(DriveClient.draftHeading()!=null?"hud.minepilot.precise_pose":"hud.minepilot.precise_point",DriveClient.format(DriveClient.chaseSpeed())):
                DriveClient.draftHeading()!=null?t("hud.minepilot.pose",DriveClient.format(DriveClient.chaseSpeed())):
                ball?(DriveClient.shootAvailable(robot)?t("hud.minepilot.ball_selected"):t("feedback.minepilot.shoot_unavailable")):
                t("hud.minepilot.chase",DriveClient.format(DriveClient.chaseSpeed()));
            int x=draw.getScaledWindowWidth()/2,y=draw.getScaledWindowHeight()/2;
            if(client.currentScreen instanceof DriveTaskScreen) {
                x=(int)(client.mouse.getX()*draw.getScaledWindowWidth()/client.getWindow().getWidth());
                y=(int)(client.mouse.getY()*draw.getScaledWindowHeight()/client.getWindow().getHeight());
            }
            int promptY=y+24;
            int promptWidth=Math.max(1,Math.min(270,draw.getScaledWindowWidth()-24));
            int promptHeight=Math.min(3,client.textRenderer.wrapLines(Text.literal(hint),promptWidth).size())*11+8;
            if(promptY+promptHeight<box.y()-8||promptY>box.y()+box.height()+8)prompt(draw,hint,x,promptY);
            if(ball&&DriveClient.shootAvailable(robot))draw.drawBorder(x-15,y-15,31,31,WARNING);
        }
        if(DriveClient.hudOptions().debug)debug(draw,counter,robot,state,box);
    }

    private static String detail(MinecraftClient client,NbtCompound state,net.minecraft.entity.Entity robot) {
        String recovery=state.getString("recoveryState");
        if(state.getBoolean("recoveryOwnsBody"))return t("hud.minepilot.recovering");
        if("FALLEN".equals(recovery)||"FAILED".equals(recovery))return DriveClient.recoveryAvailable(robot)?
            t("hud.minepilot.recover",DriveClient.RECOVER.getBoundKeyLocalizedText()):t("reason.minepilot.recovery_unsupported");
        String detail=switch(state.getString("mode")) {
            case "CHASE" -> state.getBoolean("taskStalled")?t("hud.minepilot.stalled"):
                switch(state.getString("taskPhase")){
                    case "braking" -> t("hud.minepilot.braking",DriveClient.format(state.getDouble("targetDistance")));
                    case "aligning" -> t("hud.minepilot.aligning",DriveClient.format(Math.toDegrees(Math.abs(state.getDouble("headingError")))));
                    case "settling" -> t("hud.minepilot.settling",DriveClient.format(state.getDouble("stableSeconds")));
                    default -> t("hud.minepilot.chasing",DriveClient.format(state.getDouble("targetDistance")));
                };
            case "SHOOT" -> t("hud.minepilot.shooting");
            case "WATCH" -> "completed".equals(state.getString("taskState"))&&state.contains("targetX")?t("feedback.minepilot.arrived"):
                "reached".equals(state.getString("taskState"))&&state.contains("targetX")?t("hud.minepilot.reached",DriveClient.format(Math.hypot(state.getDouble("actualVx"),state.getDouble("actualVy")))):
                !state.getBoolean("motionSettled")?t("hud.minepilot.stop_settling"):
                t("hud.minepilot.stopped",DriveClient.TAKEOVER.getBoundKeyLocalizedText());
            default -> t("hud.minepilot.movement",client.options.forwardKey.getBoundKeyLocalizedText(),
                client.options.leftKey.getBoundKeyLocalizedText(),client.options.backKey.getBoundKeyLocalizedText(),
                client.options.rightKey.getBoundKeyLocalizedText(),client.options.sprintKey.getBoundKeyLocalizedText(),
                client.options.sneakKey.getBoundKeyLocalizedText());
        };
        return state.getBoolean("headAtLimit")?detail+" / "+t("hud.minepilot.head_limit"):detail;
    }

    private static void debug(DrawContext draw,RenderTickCounter counter,net.minecraft.entity.Entity robot,
                              NbtCompound state,DriveHudLayout main) {
        var box=DriveHudLayout.place(draw.getScaledWindowWidth(),draw.getScaledWindowHeight(),420,106,
            main.y()<draw.getScaledWindowHeight()/2?DriveHudOptions.Position.BOTTOM_CENTER:DriveHudOptions.Position.TOP_CENTER);
        if(box.y()<main.y()+main.height()+8&&box.y()+box.height()+8>main.y())return;
        panel(draw,box,MUTED);
        var body=DriveClient.body(robot);
        var pose=body==null?null:body.renderSample(counter.getTickDelta(true));
        double age=pose==null?0:Math.max(0,(state.getLong("worldSubsteps")-pose.step())*.002);
        String[] lines={
            t("hud.minepilot.debug"),
            t("debug.minepilot.velocity",f(state,"commandVx"),f(state,"commandVy"),f(state,"actualVx"),f(state,"actualVy")),
            t("debug.minepilot.pose",f(state,"upright"),f(state,"actualHeadYaw"),f(state,"actualHeadPitch")),
            t("debug.minepilot.sequence",state.getLong("requestedSequence"),state.getLong("appliedSequence")),
            t("debug.minepilot.response",state.getLong("actionSequence"),state.getString("actionResult")),
            t("debug.minepilot.timeline",DriveClient.format(age*1000),state.getLong("worldSubsteps")),
            t("debug.minepilot.capabilities",DriveClient.headAvailable(robot),DriveClient.shootAvailable(robot),DriveClient.recoveryAvailable(robot)),
            state.getString("recoveryState")+" / "+state.getString("recoveryMessage")
        };
        for(int i=0;i<lines.length;i++)clipped(draw,lines[i],box.x()+9,box.y()+8+i*12,box.width()-18,i==0?ACCENT:MUTED);
    }

    private static void prompt(DrawContext draw,String message,int centerX,int y) {
        int width=Math.max(1,Math.min(270,draw.getScaledWindowWidth()-24));
        var renderer=MinecraftClient.getInstance().textRenderer;
        var lines=renderer.wrapLines(Text.literal(message),width);
        int count=Math.min(3,lines.size()),height=count*11+8;
        int x=Math.max(4,Math.min(centerX-width/2,draw.getScaledWindowWidth()-width-4));
        y=Math.max(4,Math.min(y,draw.getScaledWindowHeight()-height-4));
        draw.fill(x-4,y-4,x+width+4,y+height-4,0xc41a211f);
        for(int i=0;i<count;i++)draw.drawTextWithShadow(renderer,lines.get(i),x,y+i*11,TEXT);
    }
    private static String t(String key,Object... args) { return DriveClient.text(key,args); }
    private static String f(NbtCompound state,String key) { return DriveClient.format(state.getDouble(key)); }
    private static void panel(DrawContext draw,DriveHudLayout box,int accent) {
        draw.fill(box.x(),box.y(),box.x()+box.width(),box.y()+box.height(),0xd51a211f);
        draw.fill(box.x(),box.y(),box.x()+2,box.y()+box.height(),accent);
    }
    private static void wrapped(DrawContext draw,String text,int x,int y,int width,int limit,int color) {
        var renderer=MinecraftClient.getInstance().textRenderer;
        var lines=renderer.wrapLines(Text.literal(text),Math.max(1,width));
        for(int i=0;i<Math.min(limit,lines.size());i++)draw.drawTextWithShadow(renderer,lines.get(i),x,y+i*11,color);
    }
    private static void clipped(DrawContext draw,String text,int x,int y,int width,int color) {
        if(width<=0)return;
        var renderer=MinecraftClient.getInstance().textRenderer;
        String value=renderer.getWidth(text)>width?renderer.trimToWidth(text,Math.max(0,width-renderer.getWidth("...")))+"...":text;
        draw.drawTextWithShadow(renderer,value,x,y,color);
    }
}
