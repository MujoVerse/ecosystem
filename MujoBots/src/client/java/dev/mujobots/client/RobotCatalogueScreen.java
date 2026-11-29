package dev.mujobots.client;

import dev.mujobots.api.RobotCatalogue;
import dev.mujobots.api.RobotDefinition;
import dev.mujobots.api.RobotRegistry;
import dev.mujobots.item.RobotItems;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.tooltip.Tooltip;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.CyclingButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.screen.ScreenTexts;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.Locale;

public final class RobotCatalogueScreen extends Screen {
    private final List<RobotDefinition> robots=RobotRegistry.creativeOrder();
    private RobotCatalogue.Kind kind=RobotCatalogue.Kind.ALL;
    private RobotCatalogue.Ability ability=RobotCatalogue.Ability.ALL;
    private List<RobotDefinition> filtered=List.of();
    private String query="",selected="";
    private Text feedback=Text.empty();
    private int page,left,listWidth,detailX,detailWidth,rows;
    private TextFieldWidget search;
    private CataloguePreview preview;
    private ButtonWidget obtain;

    public RobotCatalogueScreen(){super(tr("title"));}
    static Text tr(String key,Object... args){return Text.translatable("catalogue.mujobots."+key,args);}
    public static void install() {
        var key=KeyBindingHelper.registerKeyBinding(new KeyBinding("key.mujobots.catalogue",InputUtil.Type.KEYSYM,GLFW.GLFW_KEY_F7,"itemGroup.mujobots.robots"));
        ClientTickEvents.END_CLIENT_TICK.register(client->{while(key.wasPressed())if(client.player!=null)client.setScreen(new RobotCatalogueScreen());});
        ClientCommandRegistrationCallback.EVENT.register((dispatcher,access)->dispatcher.register(
            ClientCommandManager.literal("robotcatalogue").executes(context->{
                context.getSource().getClient().send(()->context.getSource().getClient().setScreen(new RobotCatalogueScreen()));return 1;
            })));
    }
    @Override public boolean shouldPause(){return false;}
    private RobotDefinition current(){return robots.stream().filter(r->r.id().equals(selected)).findFirst().orElse(null);}
    private void filter(){
        filtered=robots.stream().filter(r->{
            var c=r.capabilities();
            String category=r.category()+" "+Text.translatable("exhibit.mujobots.category."+r.category()).getString();
            return new RobotCatalogue.Entry(r.id(),r.name("en"),r.name("zh"),category,r.live(),c.walking(),c.shooting(),c.recovery()).matches(query,kind,ability);
        }).toList();
        if(filtered.stream().noneMatch(r->r.id().equals(selected)))select(filtered.isEmpty()?null:filtered.getFirst());
        page=Math.clamp(page,0,Math.max(0,(filtered.size()-1)/Math.max(1,rows)));
    }
    private void select(RobotDefinition r){
        selected=r==null?"":r.id();feedback=Text.empty();
        preview=r==null?null:new CataloguePreview(r);
    }
    @Override protected void init(){
        search=null;
        int content=Math.min(780,width-24);
        left=(width-content)/2;listWidth=Math.max(116,(content-12)*42/100);
        detailX=left+listWidth+12;detailWidth=content-listWidth-12;
        rows=Math.max(1,(height-143)/26);
        filter();buildControls();
    }
    private void rebuild(){clearChildren();buildControls();}
    private void buildControls(){
        if(search==null){
            search=new TextFieldWidget(textRenderer,left,36,listWidth,20,tr("search"));
            search.setMaxLength(100);search.setPlaceholder(tr("search"));search.setText(query);
            search.setChangedListener(value->{query=value;page=0;filter();rebuild();setFocused(search);});
        }
        addDrawableChild(search);
        int part=(listWidth-4)/3;
        for(var value:RobotCatalogue.Kind.values()){
            var button=addDrawableChild(ButtonWidget.builder(tr("kind."+value.name().toLowerCase(Locale.ROOT)),b->{kind=value;page=0;filter();rebuild();})
                .dimensions(left+value.ordinal()*(part+2),60,part,20).build());
            button.active=kind!=value;
        }
        addDrawableChild(CyclingButtonWidget.<RobotCatalogue.Ability>builder(v->tr("ability."+v.name().toLowerCase(Locale.ROOT)))
            .values(RobotCatalogue.Ability.values()).initially(ability).omitKeyText().build(left,84,listWidth,20,tr("ability"),
                (button,value)->{ability=value;page=0;filter();rebuild();}));
        for(int row=0;row<rows;row++){
            int index=page*rows+row;if(index>=filtered.size())break;
            var r=filtered.get(index);
            var button=addDrawableChild(ButtonWidget.builder(Text.literal(textRenderer.trimToWidth(r.displayName().getString(),listWidth-12)),
                b->{if(!r.id().equals(selected)){select(r);rebuild();}}).dimensions(left,110+row*26,listWidth,22).build());
            button.setTooltip(Tooltip.of(r.displayName().copy().append("\n"+r.id()).append("\n").append(tr(r.live()?"kind.live":"kind.exhibit"))));
        }
        int footer=height-27;
        var previous=addDrawableChild(ButtonWidget.builder(Text.literal("<"),b->{page--;rebuild();}).dimensions(left,footer,22,20).build());
        previous.active=page>0;previous.setTooltip(Tooltip.of(tr("previous")));
        var next=addDrawableChild(ButtonWidget.builder(Text.literal(">"),b->{page++;rebuild();}).dimensions(left+listWidth-22,footer,22,20).build());
        next.active=(page+1)*rows<filtered.size();next.setTooltip(Tooltip.of(tr("next")));
        var r=current();
        if(preview!=null&&preview.available()){
            addDrawableChild(ButtonWidget.builder(Text.literal(preview.playing?"||":">"),b->{preview.playing=!preview.playing;b.setMessage(Text.literal(preview.playing?"||":">"));})
                .dimensions(detailX,footer-26,24,20).tooltip(Tooltip.of(tr("playback"))).build());
            var clips=addDrawableChild(ButtonWidget.builder(tr("motion"),b->{preview.nextClip();}).dimensions(detailX+28,footer-26,detailWidth-84,20).build());
            clips.active=preview.robot.clips().size()>1;
            addDrawableChild(ButtonWidget.builder(Text.literal("-"),b->preview.zoom=Math.max(.5f,preview.zoom-.15f))
                .dimensions(detailX+detailWidth-52,footer-26,24,20).tooltip(Tooltip.of(tr("zoom_out"))).build());
            addDrawableChild(ButtonWidget.builder(Text.literal("+"),b->preview.zoom=Math.min(2f,preview.zoom+.15f))
                .dimensions(detailX+detailWidth-24,footer-26,24,20).tooltip(Tooltip.of(tr("zoom_in"))).build());
        }
        obtain=addDrawableChild(ButtonWidget.builder(tr("obtain"),b->obtain()).dimensions(detailX,footer,Math.max(40,detailWidth-54),20).build());
        obtain.active=r!=null&&client.player!=null&&client.player.getAbilities().creativeMode&&emptySlot()>=0;
        obtain.setTooltip(Tooltip.of(tr(client.player!=null&&!client.player.getAbilities().creativeMode?"creative_only":emptySlot()<0?"full":"obtain")));
        addDrawableChild(ButtonWidget.builder(ScreenTexts.DONE,b->close()).dimensions(detailX+detailWidth-50,footer,50,20).build());
    }
    private int emptySlot(){
        if(client.player==null)return -1;
        for(int i=0;i<36;i++)if(client.player.getInventory().getStack(i).isEmpty())return i;
        return -1;
    }
    private int previewTop(){return height<320?68:84;}
    private int previewHeight(){return Math.max(1,height-(height<320?162:190));}
    private void obtain(){
        var r=current();int slot=emptySlot();
        if(r==null||client.player==null||!client.player.getAbilities().creativeMode||slot<0||client.interactionManager==null)return;
        var stack=RobotItems.capsule(r.id());
        client.player.getInventory().setStack(slot,stack);
        client.interactionManager.clickCreativeStack(stack,RobotCatalogue.creativeSlot(slot));
        feedback=tr("obtained");obtain.active=emptySlot()>=0;
    }
    @Override public void tick(){
        if(obtain!=null)obtain.active=current()!=null&&client.player!=null&&client.player.getAbilities().creativeMode&&emptySlot()>=0;
    }
    @Override public boolean mouseDragged(double x,double y,int button,double dx,double dy){
        if(button==0&&preview!=null&&x>=detailX&&x<detailX+detailWidth&&y>=previewTop()&&y<previewTop()+previewHeight()){preview.yaw+=(float)dx;return true;}
        return super.mouseDragged(x,y,button,dx,dy);
    }
    @Override public boolean mouseScrolled(double x,double y,double horizontal,double vertical){
        if(preview!=null&&x>=detailX&&x<detailX+detailWidth&&y>=previewTop()&&y<previewTop()+previewHeight()){
            preview.zoom=Math.clamp(preview.zoom+(float)vertical*.1f,.5f,2f);return true;
        }
        if(x>=left&&x<left+listWidth){int next=Math.clamp(page-(int)Math.signum(vertical),0,Math.max(0,(filtered.size()-1)/rows));if(next!=page){page=next;rebuild();}return true;}
        return super.mouseScrolled(x,y,horizontal,vertical);
    }
    private void line(DrawContext draw,Text value,int x,int y,int max,int color){
        draw.drawTextWithShadow(textRenderer,net.minecraft.util.Language.getInstance().reorder(textRenderer.trimToWidth(value,max)),x,y,color);
    }
    @Override public void render(DrawContext draw,int mouseX,int mouseY,float delta){
        super.render(draw,mouseX,mouseY,delta);
        draw.drawCenteredTextWithShadow(textRenderer,title,width/2,15,0xffffff);
        draw.fill(detailX-7,35,detailX-6,height-7,0x607e8b88);
        draw.drawCenteredTextWithShadow(textRenderer,Text.literal((filtered.isEmpty()?0:page+1)+" / "+Math.max(1,(filtered.size()+rows-1)/rows)),left+listWidth/2,height-21,0xbccac6);
        var r=current();
        for(int row=0;row<rows;row++){
            int index=page*rows+row;if(index>=filtered.size())break;
            var entry=filtered.get(index);int y=110+row*26;
            draw.fill(left+2,y+3,left+4,y+19,entry.live()?0xff83d7b0:0xffebca7c);
            if(entry.id().equals(selected))draw.fill(left+5,y+20,left+listWidth-3,y+21,0xffd6e1db);
        }
        if(r==null){line(draw,tr("empty"),detailX,50,detailWidth,0xc4cfc9);return;}
        line(draw,r.displayName(),detailX,38,detailWidth,0xffffff);
        Text type=tr(r.live()?"kind.live":"kind.exhibit");
        line(draw,height<320?tr("preview_kind",type):type.copy().append("  ").append(Text.translatable("exhibit.mujobots.category."+r.category())),detailX,53,detailWidth,r.live()?0x83d7b0:0xebca7c);
        if(height>=320)line(draw,Text.literal(r.id()+" / "+r.packId()),detailX,68,detailWidth,0xaebdb7);
        if(preview!=null&&preview.available()){
            preview.render(draw,detailX,previewTop(),detailWidth,previewHeight());
            if(height>=320)line(draw,tr("replay"),detailX,height-101,detailWidth,0x9fafaa);
        } else line(draw,tr("no_preview"),detailX,104,detailWidth,0x9fafaa);
        var c=r.capabilities();
        String abilities=r.live()?String.join(" · ",List.of(c.walking()?"walking":"",c.shooting()?"shooting":"",c.recovery()?"recovery":"")
            .stream().filter(s->!s.isEmpty()).map(s->tr("ability."+s).getString()).toList()):tr("display_only").getString();
        line(draw,Text.literal(abilities),detailX,height-86,detailWidth,0xd6e1db);
        if(!feedback.getString().isEmpty())line(draw,feedback,detailX,height-74,detailWidth,0x83d7b0);
        else if(client.player!=null&&!client.player.getAbilities().creativeMode)line(draw,tr("creative_only"),detailX,height-74,detailWidth,0xebca7c);
    }
}
