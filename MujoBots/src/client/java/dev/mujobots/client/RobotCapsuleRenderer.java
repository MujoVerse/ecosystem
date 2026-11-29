package dev.mujobots.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.VertexSorter;
import dev.mujobots.api.RobotDefinition;
import dev.mujobots.api.RobotRegistry;
import dev.mujobots.exhibit.ExhibitLibrary;
import dev.mujobots.item.RobotItems;
import dev.mujobots.render.PoseTimeline;
import dev.mujobots.render.RobotItemPose;
import net.fabricmc.fabric.api.client.rendering.v1.BuiltinItemRendererRegistry;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.fabricmc.fabric.api.resource.SimpleSynchronousResourceReloadListener;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.SimpleFramebuffer;
import net.minecraft.client.render.DiffuseLighting;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.model.json.ModelTransformationMode;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.client.util.BufferAllocator;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.item.ItemStack;
import net.minecraft.resource.ResourceManager;
import net.minecraft.resource.ResourceType;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.RotationAxis;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL11;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;

/** Each inventory miniature is rendered once into a texture, never per item per frame. */
public final class RobotCapsuleRenderer {
    private static final int SIZE=64, FULL_LIGHT=0xf000f0;
    private static final Identifier FALLBACK=Identifier.of("mujobots","item/robot_capsule_fallback");
    private static final Map<String,Identifier> ICONS=new HashMap<>();
    private static final Set<String> PENDING=new LinkedHashSet<>();
    private static final Set<String> FAILED=new HashSet<>();
    private static final ExecutorService PREVIEW_WORKER=Executors.newSingleThreadExecutor(task->{
        var thread=new Thread(task,"MujoBots capsule previews");
        thread.setDaemon(true);
        return thread;
    });
    private static Preparation preparing;
    private record Preparation(String id,CompletableFuture<Model> model) {}
    record Geometry(List<SilhouetteShadow.Part> bounds,BiConsumer<MatrixStack,VertexConsumerProvider> draw) {}
    private record Model(Geometry geometry,Vector3f center,float scale) {
        void render(MatrixStack matrices,VertexConsumerProvider vertices){
            matrices.push();
            matrices.multiply(RotationAxis.POSITIVE_X.rotationDegrees(12));
            matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(-40));
            matrices.scale(scale,scale,scale);
            matrices.translate(-center.x,-center.y,-center.z);
            geometry.draw.accept(matrices,vertices);
            matrices.pop();
        }
    }
    private RobotCapsuleRenderer(){}
    public static void install(){
        net.fabricmc.fabric.api.client.model.loading.v1.ModelLoadingPlugin.register(context->context.addModels(FALLBACK));
        BuiltinItemRendererRegistry.INSTANCE.register(RobotItems.CAPSULE,RobotCapsuleRenderer::render);
        ResourceManagerHelper.get(ResourceType.CLIENT_RESOURCES).registerReloadListener(new SimpleSynchronousResourceReloadListener(){
            @Override public Identifier getFabricId(){return Identifier.of("mujobots","capsule_models");}
            @Override public void reload(ResourceManager manager){clear(MinecraftClient.getInstance());}
        });
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents.CLIENT_STOPPING.register(client->{
            PREVIEW_WORKER.shutdownNow();
            preparing=null;
            clear(client);
        });
    }
    private static void clear(MinecraftClient client){
        ICONS.values().forEach(client.getTextureManager()::destroyTexture);
        ICONS.clear();PENDING.clear();FAILED.clear();
    }
    private static RobotItemPose preparePose(RobotDefinition definition) {
        try{
            return RobotItemPose.load(definition);
        }catch(IOException failure){
            throw new UncheckedIOException(failure);
        }
    }

    private static Model prepare(RobotDefinition definition) {
        PoseTimeline.Sample pose;
        Geometry geometry;
        if(!definition.live()){
            var exhibit=ExhibitLibrary.robot(definition.id());
            if(exhibit==null)return null;
            pose=exhibit.clip(exhibit.defaultClip()).sample(0);
            geometry=ExhibitRenderer.prepareCapsule(exhibit,pose,FULL_LIGHT);
        }else{
            var rest=preparePose(definition);
            pose=rest.sample();
            geometry=RobotRenderer.prepareCapsule(definition,pose,rest.bodies()::indexOf,FULL_LIGHT);
        }
        if(geometry.bounds.isEmpty())return null;
        var min=new Vector3f(Float.POSITIVE_INFINITY);var max=new Vector3f(Float.NEGATIVE_INFINITY);
        var v=new Vector3f();
        for(var part:geometry.bounds){
            var p=pose.linkPosition(part.body());var q=pose.rotation(part.body());float[] c=part.corners();
            for(int i=0;i<c.length;i+=6){
                v.set(c[i],c[i+1],c[i+2]).rotate(q).add(p[0],p[1],p[2]);min.min(v);max.max(v);
            }
        }
        if(!Float.isFinite(min.x)||min.distance(max)<=0)return null;
        var center=new Vector3f(min).add(max).mul(.5f);
        return new Model(geometry,center,1.80f/min.distance(max));
    }

    /** Called after the frame's buffers have flushed. Spread cold catalogue work across frames. */
    public static void bakeNext(MinecraftClient client){
        var ready=preparing;
        if(ready!=null&&!ready.model.isDone())return;
        if(ready!=null)preparing=null;
        boolean requested=ready!=null&&PENDING.remove(ready.id);
        startPreparation();
        if(!requested)return;
        try{
            var model=ready.model.join();
            if(model==null)FAILED.add(ready.id);
            else ICONS.put(ready.id,bake(client,ready.id,model));
        }catch(RuntimeException|LinkageError failure){
            FAILED.add(ready.id);dev.mujobots.MujoBots.LOGGER.warn("Cannot bake robot capsule {}: {}",ready.id,failure.toString());
        }
    }

    private static void startPreparation(){
        if(PENDING.isEmpty())return;
        var it=PENDING.iterator();
        while(it.hasNext()){
            String id=it.next();
            var definition=RobotRegistry.get(id);
            if(definition==null||definition.live()&&definition.visual()==null){
                it.remove();FAILED.add(id);continue;
            }
            // Only the current and next model can retain temporary CPU geometry.
            preparing=new Preparation(id,CompletableFuture.supplyAsync(()->prepare(definition),PREVIEW_WORKER));
            return;
        }
    }

    private static Identifier bake(MinecraftClient client,String id,Model model){
        var projection=new Matrix4f(RenderSystem.getProjectionMatrix());
        var sorting=RenderSystem.getVertexSorting();
        var modelView=RenderSystem.getModelViewStack();
        var framebuffer=new SimpleFramebuffer(SIZE,SIZE,true,MinecraftClient.IS_SYSTEM_MAC);
        Identifier key=Identifier.of("mujobots","dynamic/capsule/"+id);
        var texture=new NativeImageBackedTexture(SIZE,SIZE,false);
        boolean registered=false;
        modelView.pushMatrix();
        try(var allocator=new BufferAllocator(786432)){
            framebuffer.setClearColor(0,0,0,0);
            framebuffer.clear(MinecraftClient.IS_SYSTEM_MAC);
            framebuffer.beginWrite(true);
            RenderSystem.setProjectionMatrix(new Matrix4f().setOrtho(-1,1,-1,1,-4,4),VertexSorter.BY_Z);
            modelView.identity();RenderSystem.applyModelViewMatrix();
            DiffuseLighting.enableGuiDepthLighting();
            var vertices=VertexConsumerProvider.immediate(allocator);
            model.render(new MatrixStack(),vertices);
            vertices.draw();
            // Copy on the GPU; no readback or per-frame copy on the inventory path.
            texture.bindTexture();texture.setFilter(true,false);
            GL11.glCopyTexSubImage2D(GL11.GL_TEXTURE_2D,0,0,0,0,0,SIZE,SIZE);
            client.getTextureManager().registerTexture(key,texture);
            registered=true;
            return key;
        }finally{
            if(!registered)texture.close();
            modelView.popMatrix();RenderSystem.applyModelViewMatrix();
            RenderSystem.setProjectionMatrix(projection,sorting);
            framebuffer.delete();
            client.getFramebuffer().endWrite();
            RenderSystem.viewport(0,0,client.getWindow().getFramebufferWidth(),client.getWindow().getFramebufferHeight());
            DiffuseLighting.disableGuiDepthLighting();
        }
    }

    private static void render(ItemStack stack,ModelTransformationMode mode,MatrixStack matrices,
                               VertexConsumerProvider vertices,int light,int overlay){
        if(mode==ModelTransformationMode.GUI){
            String id=stack.getOrDefault(RobotItems.ROBOT_ID,"");
            var icon=ICONS.get(id);
            if(icon!=null){
                var buffer=vertices.getBuffer(RenderLayer.getEntityCutoutNoCull(icon));
                var entry=matrices.peek();
                buffer.vertex(entry,0,0,.5f).color(-1).texture(0,0).overlay(OverlayTexture.DEFAULT_UV).light(FULL_LIGHT).normal(entry,0,0,1);
                buffer.vertex(entry,1,0,.5f).color(-1).texture(1,0).overlay(OverlayTexture.DEFAULT_UV).light(FULL_LIGHT).normal(entry,0,0,1);
                buffer.vertex(entry,1,1,.5f).color(-1).texture(1,1).overlay(OverlayTexture.DEFAULT_UV).light(FULL_LIGHT).normal(entry,0,0,1);
                buffer.vertex(entry,0,1,.5f).color(-1).texture(0,1).overlay(OverlayTexture.DEFAULT_UV).light(FULL_LIGHT).normal(entry,0,0,1);
                return;
            }
            if(!id.isEmpty()&&!FAILED.contains(id)&&RobotRegistry.get(id)!=null)PENDING.add(id);
        }
        var client=MinecraftClient.getInstance();
        var fallback=client.getBakedModelManager().getModel(FALLBACK);
        matrices.push();
        // The dynamic model has identity transforms; undo vanilla's centering before drawing the original model.
        matrices.translate(.5,.5,.5);
        boolean left=mode==ModelTransformationMode.FIRST_PERSON_LEFT_HAND||mode==ModelTransformationMode.THIRD_PERSON_LEFT_HAND;
        client.getItemRenderer().renderItem(stack,mode,left,matrices,vertices,light,overlay,fallback);
        matrices.pop();
    }
}
