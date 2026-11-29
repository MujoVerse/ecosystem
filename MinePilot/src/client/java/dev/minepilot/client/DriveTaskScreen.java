package dev.minepilot.client;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.gui.widget.CheckboxWidget;
import net.minecraft.client.util.InputUtil;
import net.minecraft.text.Text;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;

/** A live targeting overlay: releasing the pointer never pauses the server. */
public final class DriveTaskScreen extends Screen {
    private dev.mujobots.entity.FootballBallEntity dragBall;
    private Vec3d moveTarget;
    private Double moveHeading;
    private final DrivePointerGesture gesture=new DrivePointerGesture();
    private CheckboxWidget precise;
    public DriveTaskScreen(){super(Text.translatable("hud.minepilot.task_pointer"));}
    @Override protected void init(){
        cancelDraft();
        int x=width<480?Math.max(8,width-180):width/2-90,y=12;
        var hud=DriveHudLayout.place(width,height,336,73,DriveClient.hudOptions().position);
        if(x<hud.x()+hud.width()&&x+180>hud.x()&&y<hud.y()+hud.height()&&y+20>hud.y())
            y=hud.y()+hud.height()+8;
        precise=addDrawableChild(CheckboxWidget.builder(Text.translatable("hud.minepilot.precise_once"),textRenderer)
            .pos(x,y).checked(false).build());
    }
    @Override public boolean shouldPause(){return false;}
    @Override public void render(DrawContext draw,int mouseX,int mouseY,float delta){
        if(precise!=null)precise.render(draw,mouseX,mouseY,delta);
        DriveClient.updateTarget(mouseX,mouseY);
        updateHeading(mouseX,mouseY);
        draw.fill(mouseX-5,mouseY,mouseX+6,mouseY+1,0xff71efcc);
        draw.fill(mouseX,mouseY-5,mouseX+1,mouseY+6,0xff71efcc);
    }
    @Override public boolean mouseClicked(double x,double y,int button){
        if(DriveClient.mouseCommand(button,1))return true;
        if(!DriveClient.taskInputAllowed())return true;
        if(super.mouseClicked(x,y,button))return true;
        DriveClient.updateTarget(x,y);
        if(!gesture.begin(button,x,y))return true;
        if(button==1){
            var robot=DriveClient.activeRobot(client);
            if(robot==null||!DriveClient.shootAvailable(robot)){
                cancelDraft();DriveClient.feedback(DriveClient.text("feedback.minepilot.shoot_unavailable"));return true;
            }
            dragBall=DriveClient.previewBall();
            if(dragBall==null){cancelDraft();DriveClient.feedback(DriveClient.text("feedback.minepilot.select_ball"));}
            return true;
        }
        if(button==0){
            moveTarget=DriveClient.groundPreview();
            if(moveTarget==null){cancelDraft();DriveClient.feedback(DriveClient.text("feedback.minepilot.aim_ground"));}
            return true;
        }
        return super.mouseClicked(x,y,button);
    }
    @Override public boolean mouseReleased(double x,double y,int button){
        DriveClient.mouseCommand(button,0);
        KeyBinding.setKeyPressed(InputUtil.Type.MOUSE.createFromCode(button),false);
        if(DriveClient.COMMAND.matchesMouse(button)&&!DriveClient.hudOptions().toggleCommand){DriveClient.cancelPointer();return true;}
        if(!DriveClient.taskInputAllowed()){cancelDraft();return true;}
        DriveClient.updateTarget(x,y);
        updateHeading(x,y);
        var result=gesture.finish(button,x,y,true);
        if(result==DrivePointerGesture.Result.NONE)return super.mouseReleased(x,y,button);
        if(result==DrivePointerGesture.Result.MOVE&&moveTarget!=null){
            DriveClient.chase(moveTarget,DriveClient.chaseSpeed(),DriveClient.preciseRequested());
        }else if(result==DrivePointerGesture.Result.POSE&&moveTarget!=null){
            if(moveHeading!=null)DriveClient.pose(moveTarget,moveHeading,DriveClient.chaseSpeed(),DriveClient.preciseRequested());
            else DriveClient.feedback(DriveClient.text("feedback.minepilot.pose_invalid"));
        }else if(result==DrivePointerGesture.Result.TOO_SHORT){
            DriveClient.feedback(DriveClient.text("feedback.minepilot.drag_short"));
        }else if(result==DrivePointerGesture.Result.SHOT){
            var end=DriveClient.groundPreview();
            if(dragBall!=null&&!dragBall.isRemoved()&&end!=null)
                DriveClient.shoot(dragBall,end,DriveClient.shotSpeed());
            else DriveClient.feedback(DriveClient.text("feedback.minepilot.shot_cancelled"));
        }
        cancelDraft();return true;
    }
    @Override public boolean mouseScrolled(double x,double y,double horizontal,double vertical){
        if(DriveClient.taskInputAllowed()&&vertical!=0)DriveClient.adjustSpeed(Math.signum(vertical));
        return true;
    }
    @Override public boolean mouseDragged(double x,double y,int button,double dx,double dy){
        if(!DriveClient.taskInputAllowed()){cancelDraft();return true;}
        DriveClient.updateTarget(x,y);updateHeading(x,y);return true;
    }
    @Override public boolean keyPressed(int key,int scan,int modifiers){
        if(key==GLFW.GLFW_KEY_ESCAPE){DriveClient.release();client.setScreen(null);client.openGameMenu(false);return true;}
        if(DriveClient.LEAVE.matchesKey(key,scan)){DriveClient.leave();return true;}
        if(DriveClient.STOP.matchesKey(key,scan)){DriveClient.release();return true;}
        if(DriveClient.SETTINGS.matchesKey(key,scan)){DriveClient.openSettings();return true;}
        if(DriveClient.TAKEOVER.matchesKey(key,scan)){DriveClient.takeoverTarget(client);return true;}
        if(DriveClient.RECOVER.matchesKey(key,scan)){DriveClient.recover();return true;}
        if(DriveClient.COMMAND.matchesKey(key,scan)&&DriveClient.hudOptions().toggleCommand){
            KeyBinding.setKeyPressed(InputUtil.fromKeyCode(key,scan),true);
            DriveClient.pointerCommandPressed();return true;
        }
        if(client.options.togglePerspectiveKey.matchesKey(key,scan)){
            cancelDraft();
            client.options.setPerspective(client.options.getPerspective().next());return true;
        }
        if(DriveClient.FASTER.matchesKey(key,scan)){DriveClient.adjustSpeed(1);return true;}
        if(DriveClient.SLOWER.matchesKey(key,scan)){DriveClient.adjustSpeed(-1);return true;}
        KeyBinding.setKeyPressed(InputUtil.fromKeyCode(key,scan),true);
        DriveClient.pointerMovement(key,scan);
        return super.keyPressed(key,scan,modifiers);
    }
    @Override public boolean keyReleased(int key,int scan,int modifiers){
        KeyBinding.setKeyPressed(InputUtil.fromKeyCode(key,scan),false);
        if(DriveClient.COMMAND.matchesKey(key,scan)&&!DriveClient.hudOptions().toggleCommand){DriveClient.cancelPointer();return true;}
        return super.keyReleased(key,scan,modifiers);
    }
    public boolean shotDragging(){return gesture.shooting()&&dragBall!=null;}
    public dev.mujobots.entity.FootballBallEntity dragBall(){return dragBall;}
    public Vec3d moveTarget(){return moveTarget;}
    public Double moveHeading(){return moveHeading;}
    boolean preciseGoal(){return precise!=null&&precise.isChecked();}
    private void updateHeading(double x,double y){
        moveHeading=null;
        Vec3d end=DriveClient.groundPreview();
        if(gesture.moving()&&gesture.dragged(x,y)&&moveTarget!=null&&end!=null
            &&end.subtract(moveTarget).horizontalLength()>=.2)
            moveHeading=Math.atan2(-(end.z-moveTarget.z),end.x-moveTarget.x);
    }
    public void cancelDraft(){
        gesture.cancel();dragBall=null;moveTarget=null;moveHeading=null;
        if(preciseGoal())precise.onPress();
    }
    @Override public void removed(){cancelDraft();super.removed();}
    @Override public void close(){DriveClient.cancelPointer();}
}
