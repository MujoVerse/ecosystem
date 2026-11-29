package dev.minearena.client;

import dev.minearena.MatchUiActionPayload;
import dev.minearena.MatchUiPolicy;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ConfirmScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.tooltip.Tooltip;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.CyclingButtonWidget;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtList;
import net.minecraft.screen.ScreenTexts;
import net.minecraft.text.Text;
import java.util.Locale;
import java.util.List;

/** Server-authoritative management. Closing the view never implies that a request was cancelled. */
public final class ArenaManagementScreen extends Screen {
    private static int sequence;
    private enum Tab { MATCH, TEAMS, REFEREE }
    private Tab tab=Tab.MATCH;
    private int count=1,page,refPage,left,content,column;
    private String robot="",signature="";
    private int pending;
    private long sent;
    private Text feedback=Text.empty();
    private boolean failed;
    public ArenaManagementScreen(){super(tr("title"));}
    static Text tr(String key,Object... args){return Text.translatable("ui.minearena."+key,args);}
    private NbtCompound status(){return MineArenaClient.status;}
    private boolean manage(){return status().getBoolean("canManage")&&pending==0&&ClientPlayNetworking.canSend(MatchUiActionPayload.ID);}
    private boolean active(){return status().getBoolean("active");}
    @Override public boolean shouldPause(){return false;}
    @Override protected void init(){
        content=Math.min(640,width-24);left=(width-content)/2;column=(content-10)/2;
        signature=signature();build();
    }
    private String signature(){
        var s=status();
        return s.getBoolean("active")+":"+s.getBoolean("canManage")+":"+s.getString("state")+":"+s.getBoolean("stopped")+":"+s.getList("choices",10)+":"+s.getList("roster",10);
    }
    public void receive(NbtCompound n){
        if(pending!=0&&n.contains("uiRequest")&&n.getInt("uiRequest")==pending){
            pending=0;failed=!n.getBoolean("uiSuccess");feedback=tr("result."+n.getString("uiResult"));
            if(!n.getString("uiDetail").isEmpty())feedback=feedback.copy().append(" ").append(n.getString("uiDetail"));
            rebuild();
        } else if(!signature.equals(signature()))rebuild();
    }
    @Override public void tick(){
        if(pending!=0&&System.nanoTime()-sent>8_000_000_000L){pending=0;failed=true;feedback=tr("result.timeout");rebuild();}
        if(!signature.equals(signature()))rebuild();
    }
    private void rebuild(){signature=signature();clearChildren();build();}
    private void send(String action,String id,int value,int side,int other){
        if(!manage())return;
        pending=++sequence;sent=System.nanoTime();feedback=tr("pending");failed=false;
        ClientPlayNetworking.send(new MatchUiActionPayload(pending,action,id,value,side,other));rebuild();
    }
    private void action(String action){send(action,"",0,0,0);}
    private void confirm(String action,Runnable accepted){
        client.setScreen(new ConfirmScreen(ok->{client.setScreen(this);if(ok)accepted.run();},
            tr("confirm."+action+".title"),tr("confirm."+action),tr("confirm"),ScreenTexts.CANCEL){
            @Override public boolean shouldPause(){return false;}
        });
    }
    private ButtonWidget button(Text label,int x,int y,int w,Runnable run,boolean enabled){
        var b=addDrawableChild(ButtonWidget.builder(label,unused->run.run()).dimensions(x,y,w,20).build());
        b.active=enabled;return b;
    }
    private void command(String action,int x,int y,int w,boolean confirmation){
        button(tr("action."+action),x,y,w,()->{if(confirmation)confirm(action,()->action(action));else action(action);},manage()&&active());
    }
    private void build(){
        int tabWidth=(content-8)/3;
        for(var value:Tab.values())button(tr("tab."+value.name().toLowerCase(Locale.ROOT)),left+value.ordinal()*(tabWidth+4),35,tabWidth,
            ()->{tab=value;rebuild();},tab!=value);
        if(tab==Tab.MATCH)buildMatch();
        else if(tab==Tab.TEAMS)buildTeams();
        else buildReferee();
        button(ScreenTexts.DONE,left+content-60,height-26,60,this::close,true);
    }
    private void buildMatch(){
        if(!active()){
            var choices=status().getList("choices",10);
            List<String> ids=java.util.stream.IntStream.range(0,choices.size()).mapToObj(i->choices.getCompound(i).getString("id")).toList();
            if(!ids.contains(robot))robot=ids.isEmpty()?"":ids.getFirst();
            if(!ids.isEmpty())addDrawableChild(CyclingButtonWidget.<String>builder(id->{
                var choice=java.util.stream.IntStream.range(0,choices.size()).mapToObj(choices::getCompound).filter(n->n.getString("id").equals(id)).findFirst().orElse(new NbtCompound());
                boolean zh=client.options.language.startsWith("zh");
                return Text.literal(textRenderer.trimToWidth(choice.getString(zh?"zh":"en"),column-16));
            }).values(ids).initially(robot).omitKeyText().build(left,99,column,20,tr("robot"),(b,v)->robot=v)).active=manage();
            addDrawableChild(CyclingButtonWidget.<Integer>builder(v->Text.literal(v+" v "+v)).values(1,2,3,4,5).initially(count).omitKeyText()
                .build(left+column+10,99,column,20,tr("size"),(b,v)->count=v)).active=manage();
            button(tr("action.create"),left,129,content,()->confirm("create",()->send("create",robot,count,0,0)),manage()&&!ids.isEmpty());
            return;
        }
        String next=MatchUiPolicy.next(status().getString("state"),status().getBoolean("stopped"));
        if(!next.isEmpty())command(next,left,103,content,false);
        else button(tr("in_progress"),left,103,content,()->{},false);
        command("stop",left,130,column,false);
        command("finish",left+column+10,130,column,true);
        command("clear",left,157,content,true);
    }
    private int teamRows(){return Math.max(1,(height-133)/39);}
    private void buildTeams(){
        if(!active())return;
        var roster=status().getList("roster",10);
        int rows=teamRows();
        int[] counts=new int[3];
        for(int i=0;i<roster.size();i++){
            int side=roster.getCompound(i).getInt("team");
            if(side>=1&&side<=2)counts[side]++;
        }
        int pages=Math.max(1,(Math.max(counts[1],counts[2])+rows-1)/rows);
        page=Math.clamp(page,0,pages-1);
        for(int side=1;side<=2;side++){
            final int team=side;
            List<NbtCompound> entries=java.util.stream.IntStream.range(0,roster.size()).mapToObj(roster::getCompound).filter(n->n.getInt("team")==team).toList();
            for(int row=0;row<rows;row++){
                int index=page*rows+row;if(index>=entries.size())break;
                var p=entries.get(index);int x=left+(side-1)*(column+10),y=86+row*39;
                var controller=addDrawableChild(CyclingButtonWidget.<String>builder(v->tr("slot."+v.toLowerCase(Locale.ROOT)))
                    .values("BUILTIN","CHAMPION","PLAYER").initially(p.getString("slot")).omitKeyText()
                    .build(x,y+13,column,20,tr("controller"),(b,v)->send("slot","",p.getInt("number"),team,
                        List.of("BUILTIN","CHAMPION","PLAYER").indexOf(v))));
                controller.active=manage();
                controller.setTooltip(Tooltip.of(Text.literal("#"+p.getInt("number")+" "+p.getString("model")+"\n")
                    .append(tr("slot."+p.getString("slot").toLowerCase(Locale.ROOT)))
                    .append("\n").append(tr("penalty",p.getInt("penalty")))));
            }
        }
        button(Text.literal("<"),left,height-54,22,()->{page--;rebuild();},page>0).setTooltip(Tooltip.of(tr("previous")));
        button(Text.literal(">"),left+content-22,height-54,22,()->{page++;rebuild();},page+1<pages).setTooltip(Tooltip.of(tr("next")));
    }
    private void buildReferee(){
        if(!active())return;
        String[] actions={"goal_home","goal_away","half","extra","shootout","refereetimeout","finishplay","stuck","waitshot","freeshot","finishshot","additional"};
        int rows=Math.max(1,(height-137)/27),perPage=rows*2;
        refPage=Math.clamp(refPage,0,(actions.length-1)/perPage);
        for(int row=0;row<perPage;row++){
            int index=refPage*perPage+row;if(index>=actions.length)break;
            String action=actions[index];int x=left+(row%2)*(column+10),y=85+(row/2)*27;
            if(action.startsWith("goal"))button(tr("action."+action),x,y,column,()->send("goal","",0,action.equals("goal_home")?0:1,0),manage());
            else command(action,x,y,column,action.equals("half")||action.equals("extra")||action.equals("shootout"));
        }
        button(Text.literal("<"),left,height-54,22,()->{refPage--;rebuild();},refPage>0);
        button(Text.literal(">"),left+content-22,height-54,22,()->{refPage++;rebuild();},(refPage+1)*perPage<actions.length);
    }
    private void line(DrawContext draw,Text text,int x,int y,int max,int color){
        draw.drawTextWithShadow(textRenderer,net.minecraft.util.Language.getInstance().reorder(textRenderer.trimToWidth(text,Math.max(1,max))),x,y,color);
    }
    @Override public void render(DrawContext draw,int mouseX,int mouseY,float delta){
        super.render(draw,mouseX,mouseY,delta);
        draw.drawCenteredTextWithShadow(textRenderer,title,width/2,15,0xffffff);
        if(tab==Tab.MATCH){
            if(active()){
                int seconds=status().getInt("seconds"),abs=Math.abs(seconds);
                line(draw,tr("score",status().getInt("home"),status().getInt("away")),left,66,column,0xffffff);
                String clock=(seconds<0?"+":"")+String.format(Locale.ROOT,"%02d:%02d",abs/60,abs%60);
                line(draw,tr(status().getBoolean("firstHalf")?"first":"second").copy().append("  "+clock),left+column+10,66,column,0xdfded1);
                line(draw,tr("phase."+status().getString("state").toLowerCase(Locale.ROOT)).copy().append(status().getBoolean("stopped")?"  "+tr("stopped").getString():""),
                    left,82,content,0x85d8b6);
                if(height>=290){
                    var roster=status().getList("roster",10);int connected=0,present=0;
                    for(int i=0;i<roster.size();i++){
                        if(roster.getCompound(i).getBoolean("controlled"))connected++;
                        if(roster.getCompound(i).getBoolean("present"))present++;
                    }
                    draw.fill(left,190,left+content,191,0x608b9d92);
                    line(draw,tr("robots",present,roster.size(),connected),left,202,content,0xc4d3cb);
                    line(draw,tr("center",status().getInt("centerX"),status().getInt("centerY"),status().getInt("centerZ")),left,218,content,0xa5b8ad);
                    if(status().getBoolean("waiting"))line(draw,tr("waiting"),left,234,content,0xebca7c);
                    else if(!status().getString("state").equals(status().getString("robotState")))
                        line(draw,tr("observation",tr("phase."+status().getString("robotState").toLowerCase(Locale.ROOT))),left,234,content,0xebca7c);
                }
            }else line(draw,tr(status().getList("choices",10).isEmpty()?"no_robots":"new_match"),left,73,content,0xc4d3cb);
        } else if(tab==Tab.TEAMS&&active()){
            var roster=status().getList("roster",10);int rows=teamRows();
            for(int side=1;side<=2;side++){
                int x=left+(side-1)*(column+10),index=0;
                line(draw,Text.translatable(side==1?"team.minearena.home":"team.minearena.away"),x,67,column,side==1?0x77bdf0:0xf28e88);
                for(int i=0;i<roster.size();i++){
                    var p=roster.getCompound(i);if(p.getInt("team")!=side)continue;
                    int row=index++-page*rows;if(row<0||row>=rows)continue;
                    String connection=p.getBoolean("controlled")?(p.getBoolean("passenger")?"driving":"connected"):"idle";
                    if(!p.getBoolean("present"))connection="missing";
                    line(draw,Text.literal("#"+p.getInt("number")+" "+p.getString("model")+" · ").append(tr(connection)),
                        x,86+row*39,column,p.getInt("penalty")==0?0xd7e5dd:0xf3c87d);
                }
            }
        } else if(tab==Tab.REFEREE&&active())line(draw,tr("referee"),left,67,content,0xe4cd91);
        else line(draw,tr("no_match"),left,75,content,0xb7c6bf);
        Text message=feedback;
        if(message.getString().isEmpty()&&!status().getBoolean("canManage"))message=tr(status().getInt("uiVersion")==0?"unavailable":"read_only");
        line(draw,message,left,height-20,content-70,failed?0xf09487:0xd9c684);
        if(mouseY>=height-30&&mouseX<left+content-65&&!message.getString().isEmpty())draw.drawTooltip(textRenderer,message,mouseX,mouseY);
    }
}
