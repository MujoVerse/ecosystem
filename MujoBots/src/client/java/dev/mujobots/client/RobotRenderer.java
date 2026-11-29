package dev.mujobots.client;

import com.google.gson.*;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.mujobots.api.*;
import dev.mujobots.entity.RobotEntity;
import dev.mujobots.pack.RobotPacks;
import dev.mujobots.render.PoseTimeline;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.*;
import net.minecraft.client.render.*;
import net.minecraft.client.render.entity.*;
import net.minecraft.client.util.BufferAllocator;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.MathHelper;
import org.joml.Matrix4f;
import org.lwjgl.opengl.*;
import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.ToIntFunction;

/** Pack mesh/material attachments on live body poses, shared by native and Iris paths. */
public final class RobotRenderer extends EntityRenderer<RobotEntity> {
    public static ShaderProgram shader;
    private static final Identifier WHITE=Identifier.of("minecraft","textures/misc/white.png");
    private static final Map<String,Visuals> CACHE=new LinkedHashMap<>();
    private static final Set<String> MISSING_VISUALS=new HashSet<>();
    private record Mesh(String body,String name,JsonObject material,VertexBuffer buffer) {}
    public RobotRenderer(EntityRendererFactory.Context context) {super(context);shadowRadius=0;}
    private static JsonObject json(String resource) {
        try(var input=RobotPacks.resource(resource)) {
            if(input==null)throw new IOException("Missing "+resource);
            return JsonParser.parseReader(new InputStreamReader(input,StandardCharsets.UTF_8)).getAsJsonObject();
        } catch(IOException error){throw new IllegalStateException(error);}
    }
    private static Visuals visuals(String id) {
        var definition=RobotRegistry.get(id);
        if(definition==null||definition.visual()==null) {
            if(MISSING_VISUALS.add(id))dev.mujobots.MujoBots.LOGGER.warn("Skipping robot {}: missing visual data",id);
            return null;
        }
        return CACHE.computeIfAbsent(id,key->new Visuals(definition));
    }
    public static void clearMeshes() {CACHE.values().forEach(Visuals::close);CACHE.clear();}
    public static void preloadMeshes() {RobotRegistry.all().stream().filter(RobotDefinition::live).forEach(r->{var v=visuals(r.id());if(v!=null)v.ensureMeshes();});}
    public static int loadedMeshCount(String id) {var v=visuals(id);return v==null?0:v.meshes.size();}

    static final class Visuals {
        final RobotDefinition definition;
        final JsonObject config,manifest,namedMaterials;
        final List<Mesh> meshes=new ArrayList<>();
        final List<String> bodies=new ArrayList<>(),materials=new ArrayList<>();
        final List<JsonObject> materialData=new ArrayList<>();
        final List<float[]> textured=new ArrayList<>();
        final List<Identifier> textures=new ArrayList<>();
        final Set<String> heads, tints, repeats;
        final List<float[]> corners=new ArrayList<>();
        final Map<List<Integer>,PoseGeometry> layouts=new HashMap<>();
        boolean geometryLoaded;
        boolean texturesConfigured;
        Visuals(RobotDefinition definition) {
            this(definition,json("assets/mujobots/"+definition.root()+definition.visual().get("file").getAsString()));
        }
        Visuals(RobotDefinition definition,JsonObject manifest) {
            this.definition=definition;config=definition.visual();this.manifest=manifest;
            var table=manifest.get("materials");
            namedMaterials=table!=null&&table.isJsonObject()?table.getAsJsonObject():new JsonObject();
            heads=names(config,"headBodies");tints=names(config,"tintMaterials");repeats=names(config,"repeatMaterials");
        }
        private static Set<String> names(JsonObject data,String key) {
            return data.has(key)?new HashSet<>(data.getAsJsonArray(key).asList().stream().map(JsonElement::getAsString).toList()):Set.of();
        }
        JsonObject material(JsonObject mesh) {
            return mesh.has("material")&&namedMaterials.has(mesh.get("material").getAsString())
                ?namedMaterials.getAsJsonObject(mesh.get("material").getAsString()):mesh;
        }
        String resource(JsonObject mesh) {
            String path=mesh.get("resource").getAsString();
            return path.startsWith("assets/mujobots/")?path:"assets/mujobots/"+definition.root()+path;
        }
        void ensureCpuGeometry() {
            if(geometryLoaded)return;
            try {
                for(var value:manifest.getAsJsonArray("meshes")) {
                    var mesh=value.getAsJsonObject();var mat=material(mesh);
                    float[] uv=RvMesh.texturedCorners(resource(mesh)),plain=new float[uv.length/8*6];
                    for(int i=0,j=0;i<uv.length;i+=8,j+=6)System.arraycopy(uv,i,plain,j,6);
                    corners.add(plain);textured.add(uv);bodies.add(mesh.get("body").getAsString());
                    materials.add(mesh.has("material")?mesh.get("material").getAsString():"");
                    materialData.add(mat);textures.add(mat.has("texture")?Identifier.of(mat.get("texture").getAsString()):null);
                }
                geometryLoaded=true;
            } catch(IOException error){throw new IllegalStateException("Cannot load robot geometry "+definition.id(),error);}
        }
        PoseGeometry geometry(ToIntFunction<String> index) {
            ensureCpuGeometry();
            // Geometry/textures are shared; attachments belong to the caller's pose layout.
            List<Integer> layout=bodies.stream().map(index::applyAsInt).toList();
            return layouts.computeIfAbsent(layout,key->{
                int[] indices=key.stream().mapToInt(Integer::intValue).toArray();
                return new PoseGeometry(indices,SilhouetteShadow.proxies(corners,indices,12000));
            });
        }
        /** Parse texture bindings without touching Minecraft or GL. */
        void forEachTexturedMaterial(BiConsumer<String,JsonObject> configure) {
            for(var entry:namedMaterials.entrySet()) {
                var material=entry.getValue().getAsJsonObject();if(!material.has("texture"))continue;
                configure.accept(entry.getKey(),material);
            }
        }
        void configureTextures() {
            if(texturesConfigured)return;
            forEachTexturedMaterial((name,material)->{
                for(String key:new String[]{"texture","metallicSmoothness"}) {
                    if(!material.has(key))continue;
                    RenderSystem.activeTexture(GL13.GL_TEXTURE0);
                    var texture=MinecraftClient.getInstance().getTextureManager().getTexture(Identifier.of(material.get(key).getAsString()));
                    texture.bindTexture();texture.setFilter(true,false);
                    GL11.glTexParameteri(GL11.GL_TEXTURE_2D,GL11.GL_TEXTURE_WRAP_S,repeats.contains(name)?GL11.GL_REPEAT:GL12.GL_CLAMP_TO_EDGE);
                    GL11.glTexParameteri(GL11.GL_TEXTURE_2D,GL11.GL_TEXTURE_WRAP_T,GL12.GL_CLAMP_TO_EDGE);
                }
            });
            texturesConfigured=true;
        }
        List<float[]> colors(RobotEntity robot) {
            boolean hide=robot!=null&&dev.mujobots.api.client.RobotViewHooks.hideHead(robot);
            var colors=new ArrayList<float[]>();
            for(int i=0;i<bodies.size();i++) {
                if(hide&&heads.contains(bodies.get(i))){colors.add(null);continue;}
                var mat=materialData.get(i);var c=mat.getAsJsonArray("color");
                int tint=robot!=null&&tints.contains(materials.get(i))?robot.bodyColor():0xffffff;
                float scale=mat.has("texture")?.5f:1f;
                colors.add(PortableRender.appearance(c.get(0).getAsFloat()*((tint>>16&255)/255f),
                    c.get(1).getAsFloat()*((tint>>8&255)/255f),c.get(2).getAsFloat()*((tint&255)/255f),
                    mat.get("metallic").getAsFloat()*scale,mat.get("smoothness").getAsFloat()*scale));
            }
            return colors;
        }
        void ensureMeshes() {
            if(!meshes.isEmpty())return;
            configureTextures();
            try {
                for(var value:manifest.getAsJsonArray("meshes")) {
                    var mesh=value.getAsJsonObject();
                    try(var input=RobotPacks.resource(resource(mesh))) {
                        if(input==null)throw new IOException("Missing visual mesh");
                        var data=ByteBuffer.wrap(input.readAllBytes()).order(ByteOrder.LITTLE_ENDIAN);
                        if(data.getInt()!=0x314D5652||data.getInt()!=1)throw new IOException("Unsupported mesh format");
                        int count=data.getInt(),indices=data.getInt();float[] values=new float[count*8];
                        for(int i=0;i<values.length;i++)values[i]=data.getFloat();
                        try(var allocator=new BufferAllocator(indices*VertexFormats.POSITION_TEXTURE_COLOR_NORMAL.getVertexSizeByte())) {
                            var builder=new BufferBuilder(allocator,VertexFormat.DrawMode.TRIANGLES,VertexFormats.POSITION_TEXTURE_COLOR_NORMAL);
                            for(int i=0;i<indices;i++) {
                                int offset=data.getInt()*8;
                                builder.vertex(values[offset],values[offset+1],values[offset+2]).texture(values[offset+6],values[offset+7]).color(-1)
                                    .normal(values[offset+3],values[offset+4],values[offset+5]);
                            }
                            var buffer=new VertexBuffer(VertexBuffer.Usage.STATIC);buffer.bind();
                            try(var built=builder.end()){buffer.upload(built);}VertexBuffer.unbind();
                            meshes.add(new Mesh(mesh.get("body").getAsString(),mesh.has("material")?mesh.get("material").getAsString():"",material(mesh),buffer));
                        }
                    }
                }
            } catch(IOException error){close();throw new IllegalStateException("Cannot load robot visual assets "+definition.id(),error);}
        }
        void close() {meshes.forEach(m->m.buffer.close());meshes.clear();}
    }
    private record PoseGeometry(int[] bodyIndices,List<SilhouetteShadow.Part> shadowParts) {}

    public static List<SilhouetteShadow.Part> shadowParts(String id,ToIntFunction<String> index) {
        return visuals(id).geometry(index).shadowParts();
    }

    /** GUI previews always use vanilla layers, independently of the world's shader choice. */
    static void drawPreview(String id,PoseTimeline.Sample sample,ToIntFunction<String> index,
                            MatrixStack matrices,VertexConsumerProvider vertices,int light) {
        var visuals=visuals(id);if(visuals==null)return;
        var geometry=visuals.geometry(index);visuals.configureTextures();
        PortableRender.drawTextured(visuals.textured,geometry.bodyIndices(),visuals.textures,visuals.colors(null),
            sample,matrices,vertices,light);
    }

    static RobotCapsuleRenderer.Geometry prepareCapsule(RobotDefinition definition,PoseTimeline.Sample sample,
                                                        ToIntFunction<String> index,int light) {
        // The worker owns a temporary CPU-only model, outside the live renderer's cache.
        var visuals=new Visuals(definition);
        var geometry=visuals.geometry(index);
        var colors=visuals.colors(null);
        return new RobotCapsuleRenderer.Geometry(geometry.shadowParts(),(matrices,vertices)->{
            visuals.configureTextures();
            PortableRender.drawTextured(visuals.textured,geometry.bodyIndices(),visuals.textures,colors,
                sample,matrices,vertices,light);
        });
    }

    /** The same pack visuals on any compatible pose layout, including display-only clips. */
    public static void drawVisualPose(String id,PoseTimeline.Sample sample,ToIntFunction<String> index,
                                     MatrixStack matrices,VertexConsumerProvider vertices,int light) {
        var visuals=visuals(id);if(visuals==null)return;
        if(PortableRender.active()) {
            var geometry=visuals.geometry(index);visuals.configureTextures();
            PortableRender.drawTextured(visuals.textured,geometry.bodyIndices(),visuals.textures,visuals.colors(null),sample,matrices,vertices,light);
        } else drawPose(id,sample,index,matrices,light);
    }
    @Override public void render(RobotEntity robot,float yaw,float delta,MatrixStack matrices,VertexConsumerProvider vertices,int light) {
        if(!robot.packAvailable()) {
            MissingPackRenderer.draw(matrices,vertices);renderLabelIfPresent(robot,robot.getName(),matrices,vertices,light,delta);return;
        }
        boolean portable=PortableRender.active();if(shader==null&&!portable)return;
        var sample=robot.renderSample(delta);if(sample==null)return;
        var visuals=visuals(robot.robotId());if(visuals==null)return;var geometry=visuals.geometry(robot::bodyIndex);
        var origin=new net.minecraft.util.math.Vec3d(MathHelper.lerp(delta,robot.lastRenderX,robot.getX()),
            MathHelper.lerp(delta,robot.lastRenderY,robot.getY()),MathHelper.lerp(delta,robot.lastRenderZ,robot.getZ()));
        if(!portable)SilhouetteShadow.draw(robot,origin,sample,origin.negate(),geometry.shadowParts(),-90f,1f,
            SilhouetteShadow.liveKey(robot),delta,matrices,vertices);
        matrices.push();matrices.translate(sample.rootX()-origin.x,sample.rootY()-origin.y,sample.rootZ()-origin.z);
        if(portable) {
            visuals.configureTextures();
            PortableRender.drawTextured(visuals.textured,geometry.bodyIndices(),visuals.textures,visuals.colors(robot),sample,matrices,vertices,light);
        } else drawPose(robot.robotId(),sample,robot::bodyIndex,robot,matrices,light);
        if(robot.playerNumber()>0&&visuals.config.has("number"))drawNumber(robot,sample,visuals.config.getAsJsonObject("number"),matrices,vertices,light);
        matrices.pop();super.render(robot,yaw,delta,matrices,vertices,light);
    }
    public static void drawPose(String id,PoseTimeline.Sample sample,ToIntFunction<String> index,MatrixStack matrices,int light) {
        drawPose(id,sample,index,null,matrices,light);
    }
    private static void drawPose(String id,PoseTimeline.Sample sample,ToIntFunction<String> index,RobotEntity robot,MatrixStack matrices,int light) {
        if(shader==null)return;
        var visuals=visuals(id);if(visuals==null)return;visuals.ensureMeshes();
        RenderSystem.enableDepthTest();RenderSystem.disableBlend();RenderSystem.enableCull();RenderSystem.setShader(()->shader);
        float brightness=Math.max((light&0xffff)/240f,(light>>>16)/240f);
        shader.getUniformOrDefault("LightLevel").set(Math.max(.12f,brightness));
        for(var mesh:visuals.meshes) {
            if(robot!=null&&dev.mujobots.api.client.RobotViewHooks.hideHead(robot)&&visuals.heads.contains(mesh.body))continue;
            int body=index.applyAsInt(mesh.body);float[] p=sample.linkPosition(body);
            matrices.push();matrices.translate(p[0],p[1],p[2]);matrices.multiply(sample.rotation(body));
            var c=mesh.material.getAsJsonArray("color");int tint=robot!=null&&visuals.tints.contains(mesh.name)?robot.bodyColor():0xffffff;
            shader.getUniformOrDefault("BaseColor").set(c.get(0).getAsFloat()*((tint>>16&255)/255f),
                c.get(1).getAsFloat()*((tint>>8&255)/255f),c.get(2).getAsFloat()*((tint&255)/255f),c.get(3).getAsFloat());
            shader.getUniformOrDefault("Metallic").set(mesh.material.get("metallic").getAsFloat());
            shader.getUniformOrDefault("Smoothness").set(mesh.material.get("smoothness").getAsFloat());
            boolean textured=mesh.material.has("texture");shader.getUniformOrDefault("HasTexture").set(textured?1f:0f);
            RenderSystem.setShaderTexture(0,textured?Identifier.of(mesh.material.get("texture").getAsString()):WHITE);
            RenderSystem.setShaderTexture(3,textured?Identifier.of(mesh.material.get("metallicSmoothness").getAsString()):WHITE);
            mesh.buffer.bind();mesh.buffer.draw(new Matrix4f(RenderSystem.getModelViewMatrix()).mul(matrices.peek().getPositionMatrix()),RenderSystem.getProjectionMatrix(),shader);
            matrices.pop();
        }
        VertexBuffer.unbind();
    }
    private static void drawNumber(RobotEntity robot,PoseTimeline.Sample sample,JsonObject config,MatrixStack matrices,VertexConsumerProvider vertices,int light) {
        int body=robot.bodyIndex(config.get("body").getAsString());var p=sample.linkPosition(body);
        var text=MinecraftClient.getInstance().textRenderer;String number=Integer.toString(robot.playerNumber());
        matrices.push();matrices.translate(p[0],p[1],p[2]);matrices.multiply(sample.rotation(body));
        for(boolean front:new boolean[]{true,false}) {
            matrices.push();matrices.translate(config.get(front?"front":"back").getAsDouble(),config.get("height").getAsDouble(),0);
            matrices.multiply(net.minecraft.util.math.RotationAxis.POSITIVE_Y.rotationDegrees(front?90:-90));
            float scale=config.get("scale").getAsFloat();matrices.scale(scale,-scale,scale);
            text.draw(number,-text.getWidth(number)/2f,-text.fontHeight/2f,0xffffffff,true,matrices.peek().getPositionMatrix(),vertices,
                net.minecraft.client.font.TextRenderer.TextLayerType.NORMAL,0x88061116,light);matrices.pop();
        }
        matrices.pop();
    }
    @Override public Identifier getTexture(RobotEntity entity){return WHITE;}
}
