package dev.mujobots.client;

import dev.mujobots.entity.RobotEntity;
import dev.mujobots.api.RobotRegistry;
import dev.mujobots.remote.RemoteInputPayload;
import dev.mujobots.remote.RemoteDepthProjection;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.tooltip.Tooltip;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.CyclingButtonWidget;
import net.minecraft.client.gui.widget.SliderWidget;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.screen.ScreenTexts;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;
import java.util.*;
import java.util.function.DoubleConsumer;

/** The server supplies both the selected robot and its available controls. */
public final class RobotRemoteScreen extends Screen {
    private NbtCompound status;
    private final long session;
    private final Map<String,NbtCompound> controls=new LinkedHashMap<>();
    private final List<String> pages=new ArrayList<>();
    private final List<HoldButton> heldButtons=new ArrayList<>();
    private final RemoteRobotPreview preview=new RemoteRobotPreview();
    private final RemoteDepthView depth=new RemoteDepthView();
    private String page="move",skill="",signature="";
    private int left,content,controlX,controlWidth,previewWidth,ball=-1,ticks;
    private int jointScroll;
    private long jointStep=Long.MIN_VALUE,jointAt;
    private long sequence,pending;
    private long pendingAt,lastStatus=System.nanoTime();
    private double power=.25,headYaw,headPitch,heading,speed;
    private Text feedback=Text.empty();
    private boolean failed,closed,staleStopped,focusStopped;
    private ButtonWidget connect,stop,execute,recover;

    public RobotRemoteScreen(NbtCompound initial){
        super(tr("title"));status=initial.copy();session=status.getLong("session");
        headYaw=status.getDouble("headYaw");headPitch=status.getDouble("headPitch");readControls();
    }
    static Text tr(String key,Object... args){return Text.translatable("remote.mujobots."+key,args);}
    @Override public boolean shouldPause(){return false;}
    private boolean connected(){return status.getBoolean("connected")&&!status.getBoolean("closed")&&fresh();}
    private boolean fresh(){return System.nanoTime()-lastStatus<3_000_000_000L;}
    private boolean ready(){return connected()&&pending==0&&!status.getBoolean("recovering");}
    private boolean has(String id){return controls.containsKey(id);}
    private void readControls(){
        controls.clear();var list=status.getList("controls",10);
        for(int i=0;i<list.size();i++){var n=list.getCompound(i);controls.put(n.getString("id"),n);}
        pages.clear();
        if(has("forward")||has("lateral")||has("turn"))pages.add("move");
        if(has("head_yaw")||has("head_pitch"))pages.add("head");
        if(has("recover")||!skills().isEmpty())pages.add("skills");
        if(status.getBoolean("jointView")){pages.add("joints");pages.add("depth");}
        if(pages.isEmpty())pages.add("empty");
        if(!pages.contains(page))page=pages.getFirst();
        if(!skills().contains(skill)){skill=skills().isEmpty()?"":skills().getFirst();speed=skill.isEmpty()?0:controls.get(skill).getDouble("min");}
    }
    private List<String> skills(){return controls.keySet().stream().filter(s->Set.of("kick","shoot","pass","goalkeep","fancy_forward_kick").contains(s)).toList();}
    private List<Integer> balls(){
        var list=status.getList("balls",10);var ids=new ArrayList<Integer>();
        for(int i=0;i<list.size();i++)ids.add(list.getCompound(i).getInt("id"));return ids;
    }
    private String signature(){return status.getList("controls",10).toString()+balls()+status.getBoolean("jointView");}
    public void receive(NbtCompound n){
        if(n.getLong("session")!=session)return;
        status=n.copy();lastStatus=System.nanoTime();
        var sample=status.getCompound("joints");
        if(sample.contains("step")&&sample.getLong("step")!=jointStep){jointStep=sample.getLong("step");jointAt=lastStatus;}
        staleStopped=false;
        if(status.getBoolean("closed")){closed=true;releaseButtons();feedback=tr("feedback."+status.getString("reason"));failed=true;}
        if(pending!=0&&status.getLong("actionSequence")==pending&&!status.getString("result").equals("pending_skill")){
            pending=0;String result=status.getString("result");feedback=tr("feedback."+result);failed=!result.equals("accepted");
        }
        if(!signature.equals(signature())){readControls();rebuild();}
        updateEnabled();
    }
    @Override protected void init(){
        content=Math.min(680,width-24);left=(width-content)/2;
        previewWidth=width>=600?190:0;controlX=left+(previewWidth>0?previewWidth+16:0);controlWidth=content-(controlX-left);
        signature=signature();build();
    }
    private void rebuild(){releaseButtons();clearChildren();heldButtons.clear();build();signature=signature();}
    private ButtonWidget button(Text label,int x,int y,int w,Runnable action){
        return addDrawableChild(ButtonWidget.builder(label,b->action.run()).dimensions(x,y,w,20).build());
    }
    private void build(){
        connect=stop=execute=recover=null;
        int tabWidth=(controlWidth-(pages.size()-1)*4)/pages.size();
        for(int i=0;i<pages.size();i++){
            var id=pages.get(i);
            button(tr("tab."+id),controlX+i*(tabWidth+4),66,tabWidth,()->{
                switchPage(id);
            }).active=!page.equals(id);
        }
        switch(page){case "move"->movement();case "head"->head();case "skills"->skillsPage();default->{}}
        int footer=height-29,third=(controlWidth-8)/3;
        connect=button(tr(status.getBoolean("connected")?"disconnect":"connect"),controlX,footer,third,()->send(connected()?RemoteInputPayload.DISCONNECT:RemoteInputPayload.CONNECT));
        stop=button(tr("stop"),controlX+third+4,footer,third,()->{releaseButtons();send(RemoteInputPayload.STOP);});
        stop.setTooltip(Tooltip.of(tr("stop")));
        button(ScreenTexts.DONE,controlX+2*(third+4),footer,controlWidth-2*(third+4),this::close);
        updateEnabled();
    }
    private void switchPage(String id){
        releaseButtons();heartbeat();
        boolean wasJoints=page.equals("joints");
        page=id;feedback=Text.empty();depth.clear();
        if(wasJoints||id.equals("joints")){
            jointStep=Long.MIN_VALUE;jointAt=0;status.remove("joints");
            sendPacket(wasJoints?RemoteInputPayload.HIDE_JOINTS:RemoteInputPayload.SHOW_JOINTS);
        }
        rebuild();
    }
    private void movement(){
        int cell=Math.min(40,(controlWidth-12)/6),gap=4,x=controlX+(controlWidth-3*cell-2*gap)/2,y=96;
        hold("^","forward",1,0,0,x+cell+gap,y,cell);
        hold("v","back",-1,0,0,x+cell+gap,y+24,cell);
        hold("<","left",0,1,0,x,y+24,cell);
        hold(">","right",0,-1,0,x+2*(cell+gap),y+24,cell);
        hold("<<","turn_left",0,0,1,x,y,cell);
        hold(">>","turn_right",0,0,-1,x+2*(cell+gap),y,cell);
        addDrawableChild(new RemoteSlider(controlX,150,controlWidth,"power",0.05,1,power,v->power=v,false));
    }
    private void hold(String symbol,String label,double f,double l,double t,int x,int y,int width){
        boolean available=f!=0?has("forward")&&(f>0?controls.get("forward").getDouble("max")>0:controls.get("forward").getDouble("min")<0):
            l!=0?has("lateral"):has("turn");
        if(!available)return;
        var button=new HoldButton(x,y,width,Text.literal(symbol),f,l,t);
        button.setTooltip(Tooltip.of(tr(label)));heldButtons.add(addDrawableChild(button));
    }
    private void head(){
        int y=98;
        if(has("head_yaw")){var n=controls.get("head_yaw");addDrawableChild(new RemoteSlider(controlX,y,controlWidth,"head_yaw",n.getDouble("min"),n.getDouble("max"),headYaw,v->headYaw=v,true));y+=26;}
        if(has("head_pitch")){var n=controls.get("head_pitch");addDrawableChild(new RemoteSlider(controlX,y,controlWidth,"head_pitch",n.getDouble("min"),n.getDouble("max"),headPitch,v->headPitch=v,true));y+=26;}
        button(tr("center"),controlX,y,controlWidth,()->{
            if(has("head_yaw"))headYaw=Math.clamp(0,controls.get("head_yaw").getDouble("min"),controls.get("head_yaw").getDouble("max"));
            if(has("head_pitch"))headPitch=Math.clamp(0,controls.get("head_pitch").getDouble("min"),controls.get("head_pitch").getDouble("max"));
            heartbeat();rebuild();
        });
    }
    private void skillsPage(){
        int y=96;
        if(!skills().isEmpty()){
            int half=(controlWidth-4)/2;
            addDrawableChild(CyclingButtonWidget.<String>builder(s->tr("skill."+s)).values(skills()).initially(skill).omitKeyText()
                .build(controlX,y,half,20,tr("skill"),(b,v)->{skill=v;speed=controls.get(skill).getDouble("min");rebuild();}));
            var ids=balls();
            if(!ids.contains(ball))ball=ids.isEmpty()?-1:ids.getFirst();
            if(!ids.isEmpty())addDrawableChild(CyclingButtonWidget.<Integer>builder(id->tr("ball",id)).values(ids).initially(ball).omitKeyText()
                .build(controlX+half+4,y,controlWidth-half-4,20,tr("ball"),(b,v)->ball=v));
            else button(tr("no_ball"),controlX+half+4,y,controlWidth-half-4,()->{}).active=false;
            y+=25;
            int sliderWidth=(controlWidth-4)/2;var n=controls.get(skill);
            addDrawableChild(new RemoteSlider(controlX,y,sliderWidth,"heading",-180,180,heading,v->heading=v,false));
            addDrawableChild(new RemoteSlider(controlX+sliderWidth+4,y,controlWidth-sliderWidth-4,"speed",n.getDouble("min"),n.getDouble("max"),speed,v->speed=v,false));
            y+=25;
            execute=button(tr("execute"),controlX,y,controlWidth,()->send(RemoteInputPayload.FOOTBALL));y+=25;
        }
        if(has("recover")){
            recover=button(tr("recover"),controlX,y,controlWidth,()->send(RemoteInputPayload.RECOVER));
            recover.setTooltip(Tooltip.of(tr("recovery."+status.getString("recovery").toLowerCase(Locale.ROOT))));
        }
    }
    private void releaseButtons(){for(var b:heldButtons)b.down=false;}
    private void heartbeat(){sendPacket(RemoteInputPayload.KEEP);}
    private void send(int action){
        if(closed||pending!=0&&action!=RemoteInputPayload.STOP||!fresh())return;
        if(action!=RemoteInputPayload.CONNECT&&!connected())return;
        releaseButtons();pending=sequence+1;pendingAt=System.nanoTime();feedback=tr("feedback.pending");failed=false;
        sendPacket(action);updateEnabled();
    }
    private void sendPacket(int action){
        if(closed||client.getNetworkHandler()==null||client.player==null||!ClientPlayNetworking.canSend(RemoteInputPayload.ID))return;
        double f=0,l=0,t=0;
        if(ready()&&client.isWindowFocused())for(var b:heldButtons)if(b.down){f+=b.forward;l+=b.lateral;t+=b.turn;}
        ClientPlayNetworking.send(new RemoteInputPayload(session,++sequence,action,Math.clamp(f,-1,1)*power,Math.clamp(l,-1,1)*power,
            Math.clamp(t,-1,1)*power,headYaw,headPitch,skill,ball,heading,speed));
    }
    private void updateEnabled(){
        if(connect==null)return;
        connect.setMessage(tr(status.getBoolean("connected")?"disconnect":"connect"));
        connect.active=!closed&&fresh()&&pending==0&&!status.getBoolean("busy");
        stop.active=connected();
        if(execute!=null)execute.active=ready()&&ball>=0&&status.getBoolean("motionAllowed")&&status.getBoolean("ballAllowed");
        if(recover!=null)recover.active=ready()&&status.getBoolean("canRecover");
        for(var b:heldButtons)b.active=ready()&&status.getBoolean("motionAllowed");
        for(var child:children())if(child instanceof RemoteSlider slider&&slider.requiresConnection)slider.active=ready();
    }
    @Override public void tick(){
        ticks++;
        if(!client.isWindowFocused()){
            releaseButtons();
            if(!focusStopped&&connected())send(RemoteInputPayload.STOP);
            focusStopped=true;
        } else focusStopped=false;
        if(!fresh()){
            releaseButtons();
            if(!staleStopped&&status.getBoolean("connected"))sendPacket(RemoteInputPayload.STOP);
            staleStopped=true;
        }
        if(pending!=0&&System.nanoTime()-pendingAt>8_000_000_000L){pending=0;failed=true;feedback=tr("feedback.timeout");releaseButtons();}
        if(ticks%4==0)heartbeat();
        if(page.equals("depth")&&ticks%4==0)depth.capture(fresh()&&!closed?selectedRobot():null);
        updateEnabled();
    }
    @Override public boolean mouseReleased(double x,double y,int button){
        if(button==0){boolean held=heldButtons.stream().anyMatch(b->b.down);releaseButtons();if(held)heartbeat();}
        return super.mouseReleased(x,y,button);
    }
    @Override public boolean keyPressed(int key,int scan,int modifiers){
        if(key==GLFW.GLFW_KEY_SPACE&&connected()){releaseButtons();send(RemoteInputPayload.STOP);return true;}
        if(page.equals("joints")&&(key==GLFW.GLFW_KEY_PAGE_UP||key==GLFW.GLFW_KEY_PAGE_DOWN)){
            scrollJoints(key==GLFW.GLFW_KEY_PAGE_UP?-visibleJoints():visibleJoints());return true;
        }
        return super.keyPressed(key,scan,modifiers);
    }
    @Override public boolean mouseScrolled(double x,double y,double horizontal,double vertical){
        if(page.equals("joints")&&x>=controlX&&x<controlX+controlWidth&&y>=97&&y<height-51&&vertical!=0){
            scrollJoints(vertical>0?-3:3);return true;
        }
        return super.mouseScrolled(x,y,horizontal,vertical);
    }
    @Override public void removed(){
        releaseButtons();
        if(!closed)sendPacket(RemoteInputPayload.CLOSE);
        closed=true;super.removed();
    }
    private void line(DrawContext draw,Text value,int x,int y,int max,int color){
        draw.drawTextWithShadow(textRenderer,net.minecraft.util.Language.getInstance().reorder(textRenderer.trimToWidth(value,Math.max(1,max))),x,y,color);
    }
    private RobotEntity selectedRobot(){
        if(client.world==null)return null;
        var entity=client.world.getEntityById(status.getInt("entity"));
        return entity instanceof RobotEntity r&&r.getUuid().equals(status.getUuid("robotUuid"))?r:null;
    }
    private int visibleJoints(){return Math.max(0,(height-52-135)/14);}
    private void scrollJoints(int delta){
        int count=status.getCompound("joints").getList("rows",10).size();
        jointScroll=Math.clamp(jointScroll+delta,0,Math.max(0,count-visibleJoints()));
    }
    com.google.gson.JsonObject sensorObservation(){
        var result=new com.google.gson.JsonObject();
        result.addProperty("page",page);
        if(page.equals("joints")){
            result.addProperty("step",jointStep);
            result.addProperty("rows",status.getCompound("joints").getList("rows",10).size());
            result.addProperty("firstRow",jointScroll);
        } else if(page.equals("depth")&&depth.available()){
            int code=depth.center();
            if(code!=0)result.addProperty("centerDepth",RemoteDepthProjection.metres(code));
        }
        return result;
    }
    private static String number(double value,int precision){
        return Double.isFinite(value)?String.format(Locale.ROOT,precision==0?"%.0f":precision==2?"%.2f":"%.1f",value):"--";
    }
    private void renderJoints(DrawContext draw,int mouseX,int mouseY){
        if(height<160)return;
        var sample=status.getCompound("joints");
        var rows=sample.getList("rows",10);
        if(closed||!fresh()||rows.isEmpty()){
            line(draw,tr("sensor.unavailable"),controlX,101,controlWidth,0xaebeb7);return;
        }
        int age=(int)Math.min(60_000,(System.nanoTime()-jointAt)/1_000_000);
        line(draw,tr("sensor.joint_sample",sample.getLong("step"),number(sample.getDouble("time"),2),age),
            controlX,96,controlWidth,age<600?0x8bd5b3:0xe9c47a);
        if(height<190)return;
        if(sample.contains("gyroZ"))
            line(draw,tr("sensor.gyro",number(Math.toDegrees(sample.getDouble("gyroX")),0),number(Math.toDegrees(sample.getDouble("gyroY")),0),
                number(Math.toDegrees(sample.getDouble("gyroZ")),0)),controlX,108,controlWidth,0xaebeb7);
        int barWidth=controlWidth>=280?Math.min(88,controlWidth/5):0;
        int velocityX=controlX+controlWidth-58-barWidth,angleX=velocityX-57;
        line(draw,tr("sensor.joint"),controlX,122,angleX-controlX-3,0xbac9c0);
        line(draw,tr("sensor.angle"),angleX,122,54,0xbac9c0);
        line(draw,tr("sensor.velocity"),velocityX,122,55,0xbac9c0);
        if(barWidth>0)line(draw,tr("sensor.limit"),velocityX+58,122,barWidth,0xbac9c0);
        int limit=visibleJoints();
        jointScroll=Math.min(jointScroll,Math.max(0,rows.size()-limit));
        boolean scrollable=rows.size()>limit;
        if(scrollable&&limit>0){
            int right=controlX+controlWidth+4,track=limit*14;
            draw.fill(right,135,right+2,135+track,0xff35413e);
            int thumb=Math.max(5,track*limit/rows.size()),top=135+(track-thumb)*jointScroll/(rows.size()-limit);
            draw.fill(right,top,right+2,top+thumb,0xff8bd5b3);
        }
        for(int i=0;i<limit&&i+jointScroll<rows.size();i++){
            var row=rows.getCompound(i+jointScroll);
            int y=135+i*14;
            draw.fill(controlX,y,controlX+controlWidth,y+13,i%2==0?0x90313b39:0x90232e2c);
            String name=row.getString("name");
            boolean linear=row.getBoolean("linear");
            double angle=row.getDouble("angle"),velocity=row.getDouble("velocity");
            String unit=linear?" m":"\u00b0";
            int color=age<600?0xe5ece8:0xaebeb7;
            double minimum=row.getDouble("min"),maximum=row.getDouble("max");
            boolean limited=row.contains("min")&&maximum>minimum&&Double.isFinite(angle);
            if(limited){
                double ratio=(angle-minimum)/(maximum-minimum);
                if(ratio<0||ratio>1)color=0xff9c8d;
                else if(ratio<.05||ratio>.95)color=0xffd68c;
                if(barWidth>0){
                    int x=velocityX+58,marker=x+(int)(Math.clamp(ratio,0,1)*(barWidth-3));
                    draw.fill(x,y+5,x+barWidth,y+8,0xff536864);
                    draw.fill(marker,y+3,marker+3,y+10,0xff000000|color);
                }
            }
            line(draw,Text.literal(name),controlX+2,y+2,angleX-controlX-6,0xe5ece8);
            line(draw,Text.literal(number(linear?angle:Math.toDegrees(angle),linear?2:1)+unit),angleX,y+2,54,color);
            line(draw,Text.literal(number(linear?velocity:Math.toDegrees(velocity),linear?2:1)+unit+"/s"),velocityX,y+2,55,color);
            if(mouseX>=controlX&&mouseX<controlX+controlWidth&&mouseY>=y&&mouseY<y+13){
                var tooltip=new ArrayList<Text>();
                tooltip.add(Text.literal(name));
                if(limited)tooltip.add(tr("sensor.limit_value",number(linear?minimum:Math.toDegrees(minimum),1)+unit,
                    number(linear?maximum:Math.toDegrees(maximum),1)+unit));
                draw.drawTooltip(textRenderer,tooltip,mouseX,mouseY);
            }
        }
    }
    private void renderDepth(DrawContext draw){
        int maxHeight=height-166;
        if(maxHeight<20||!depth.available()||closed||!fresh()){
            if(height>=160)line(draw,tr("sensor.unavailable"),controlX,101,controlWidth,0xaebeb7);
            return;
        }
        int w=Math.min(controlWidth-4,maxHeight*RemoteDepthProjection.WIDTH/RemoteDepthProjection.HEIGHT);
        int h=w*RemoteDepthProjection.HEIGHT/RemoteDepthProjection.WIDTH;
        int x=controlX+(controlWidth-w)/2,y=116;
        int center=depth.center();
        line(draw,tr("sensor.depth_info",center==0?tr("sensor.no_return"):Text.literal(number(RemoteDepthProjection.metres(center),2)+" m")),
            controlX,97,controlWidth,0x8bd5b3);
        depth.draw(draw,x,y,w,h);
        line(draw,tr("sensor.depth_scale"),controlX,y+h+5,controlWidth,0xaebeb7);
    }
    @Override public void render(DrawContext draw,int mouseX,int mouseY,float delta){
        super.render(draw,mouseX,mouseY,delta);
        draw.drawCenteredTextWithShadow(textRenderer,title,width/2,12,0xffffff);
        var definition=RobotRegistry.get(status.getString("robot"));
        line(draw,definition==null?Text.literal(status.getString("robot")):definition.displayName(),controlX,31,controlWidth-74,0xffffff);
        line(draw,Text.literal(String.format(Locale.ROOT,"%.1f m",status.getDouble("distance"))),controlX+controlWidth-66,31,66,0xaebeb7);
        String state=status.getBoolean("closed")?"unavailable":!fresh()?"stale":status.getBoolean("busy")?"busy":connected()?"connected":"viewing";
        if(connected()&&status.getBoolean("recovering"))state="recovering";
        else if(connected()&&status.getBoolean("skillActive"))state="skill_active";
        else if(connected()&&!status.getBoolean("motionAllowed"))state="rules";
        line(draw,tr("state."+state),controlX,47,controlWidth,state.equals("busy")||state.equals("stale")?0xe9c47a:0x8bd5b3);
        if(page.equals("empty"))line(draw,tr("empty"),controlX,105,controlWidth,0xb9c8c0);
        if(page.equals("move")&&height>=300)
            line(draw,tr("velocity",String.format(Locale.ROOT,"%.2f",status.getDouble("vx")),String.format(Locale.ROOT,"%.2f",status.getDouble("vy"))),
                controlX,184,controlWidth,0xbac9c0);
        if(page.equals("skills")&&has("recover")&&height>=300)
            line(draw,tr("recovery."+status.getString("recovery").toLowerCase(Locale.ROOT)),controlX,201,controlWidth,0xbac9c0);
        if(page.equals("depth"))renderDepth(draw);
        if(previewWidth>0&&client.world!=null){
            draw.fill(controlX-9,30,controlX-8,height-10,0x607d9184);
            var robot=selectedRobot();
            if(robot!=null&&height>110)preview.render(draw,robot,left,50,previewWidth,height-110,delta);
            line(draw,Text.literal(status.getString("robot")),left,height-46,previewWidth,0xaebeb7);
            line(draw,Text.literal("#"+status.getUuid("robotUuid").toString().substring(0,8)+" / "+status.getString("motion")),left,height-31,previewWidth,0x8fa69a);
        }
        Text message=!fresh()&&!closed?tr("feedback.stale"):feedback;
        line(draw,message,controlX,height-46,controlWidth,failed?0xef9a89:0xe4d394);
        if(mouseY>=height-49&&mouseY<height-30&&!message.getString().isEmpty())draw.drawTooltip(textRenderer,message,mouseX,mouseY);
        if(page.equals("joints"))renderJoints(draw,mouseX,mouseY);
    }
    private final class HoldButton extends ButtonWidget {
        final double forward,lateral,turn;
        boolean down;
        HoldButton(int x,int y,int width,Text label,double f,double l,double t){
            super(x,y,width,20,label,b->{},DEFAULT_NARRATION_SUPPLIER);forward=f;lateral=l;turn=t;
        }
        @Override public void onClick(double x,double y){down=true;heartbeat();}
        @Override public boolean mouseDragged(double x,double y,int button,double dx,double dy){
            if(!isMouseOver(x,y)&&down){down=false;heartbeat();}return true;
        }
        @Override public void renderWidget(DrawContext draw,int x,int y,float delta){
            super.renderWidget(draw,x,y,delta);
            if(down)draw.fill(getX()+2,getY()+height-3,getX()+width-2,getY()+height-1,0xff89d5b3);
        }
        @Override public boolean keyPressed(int key,int scan,int modifiers){return false;}
    }
    private final class RemoteSlider extends SliderWidget {
        private final String id;
        private final double min,max;
        private final DoubleConsumer changed;
        final boolean requiresConnection;
        RemoteSlider(int x,int y,int width,String id,double min,double max,double initial,DoubleConsumer changed,boolean connected){
            super(x,y,width,20,Text.empty(),max>min?Math.clamp((initial-min)/(max-min),0,1):0);
            this.id=id;this.min=min;this.max=max;this.changed=changed;this.requiresConnection=connected;updateMessage();
            if(id.equals("heading"))setTooltip(Tooltip.of(tr("heading_hint")));
            if(max<=min)active=false;
        }
        @Override protected void updateMessage(){
            if(id==null)return;
            double number=min+(max-min)*value;
            String display=id.equals("power")?String.format(Locale.ROOT,"%.0f%%",number*100):
                id.startsWith("head_")?String.format(Locale.ROOT,"%.0f",Math.toDegrees(number)):
                id.equals("heading")?String.format(Locale.ROOT,"%.0f",number):String.format(Locale.ROOT,"%.1f",number);
            setMessage(tr("value."+id,display));
        }
        @Override protected void applyValue(){if(changed!=null)changed.accept(min+(max-min)*value);}
    }
}
