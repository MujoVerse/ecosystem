package dev.robomuseum;

import com.google.gson.JsonParser;
import dev.mujobots.render.PoseTimeline;
import org.joml.Quaternionf;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** Baked link poses only. Loading this library never creates a policy or a physics world. */
public final class ReplayLibrary {
    private static final String PATH="assets/robomuseum/replays/";
    private static final Map<String,Clip> CLIPS=new LinkedHashMap<>();
    private static String[] bodies;
    private ReplayLibrary(){}
    private static byte[] bytes(String name) throws IOException {
        try(var in=ReplayLibrary.class.getClassLoader().getResourceAsStream(PATH+name)) {
            if(in==null)throw new IOException("Missing museum recording "+name);
            return in.readAllBytes();
        }
    }
    public static synchronized void load() {
        if(bodies!=null)return;
        try {
            var manifest=JsonParser.parseString(new String(bytes("manifest.json"),StandardCharsets.UTF_8)).getAsJsonObject();
            String[] names=manifest.getAsJsonArray("bodies").asList().stream().map(v->v.getAsString()).toArray(String[]::new);
            for(var item:manifest.getAsJsonObject("clips").entrySet()) {
                var description=item.getValue().getAsJsonObject();
                var buffer=ByteBuffer.wrap(bytes(description.get("resource").getAsString())).order(ByteOrder.LITTLE_ENDIAN);
                if(buffer.getInt()!=0x31524d52||buffer.getInt()!=1)throw new IOException("Unknown museum pose format");
                int links=buffer.getInt(),count=buffer.getInt();float fps=buffer.getFloat();
                if(links!=names.length)throw new IOException("Museum body layout changed");
                int width=3+links*7;float[][] frames=new float[count][width];
                for(float[] frame:frames)for(int i=0;i<width;i++)frame[i]=buffer.getFloat();
                CLIPS.put(item.getKey(),new Clip(item.getKey(),fps,frames));
            }
            bodies=names;
        }catch(IOException failure){throw new IllegalStateException("Cannot load museum recordings",failure);}
    }
    public static Clip clip(String key){load();var c=CLIPS.get(key);if(c==null)throw new IllegalArgumentException("Unknown museum clip "+key);return c;}
    public static int bodyIndex(String name){load();for(int i=0;i<bodies.length;i++)if(bodies[i].equals(name))return i;throw new IllegalArgumentException("Unknown museum body "+name);}
    public record Clip(String key,float fps,float[][] frames) {
        public double wrap(double frame){return Math.floorMod((long)Math.floor(frame),frames.length)+(frame-Math.floor(frame));}
        public PoseTimeline.Sample sample(double frame) {
            frame=wrap(frame);int first=(int)frame,next=Math.min(first+1,frames.length-1);float alpha=(float)(frame-first);
            float[] a=frames[first],b=frames[next],links=new float[a.length-3];
            for(int offset=0;offset<links.length;offset+=7){
                for(int axis=0;axis<3;axis++)links[offset+axis]=a[offset+3+axis]+alpha*(b[offset+3+axis]-a[offset+3+axis]);
                var rotation=new Quaternionf(a[offset+7],a[offset+8],a[offset+9],a[offset+6])
                    .slerp(new Quaternionf(b[offset+7],b[offset+8],b[offset+9],b[offset+6]),alpha).normalize();
                links[offset+3]=rotation.w;links[offset+4]=rotation.x;links[offset+5]=rotation.y;links[offset+6]=rotation.z;
            }
            return new PoseTimeline.Sample(frame,first,next,alpha,
                a[0]+alpha*(b[0]-a[0]),a[1]+alpha*(b[1]-a[1]),a[2]+alpha*(b[2]-a[2]),links);
        }
    }
}
