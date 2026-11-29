package dev.mujobots.client;

import dev.mujobots.entity.RobotEntity;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import static dev.mujobots.remote.RemoteDepthProjection.*;

/** One local raycast image, sampled only while the depth tab is visible. */
final class RemoteDepthView {
    private final int[] pixels=new int[WIDTH*HEIGHT];
    private boolean available;

    void clear(){available=false;}
    boolean available(){return available;}
    int center(){return pixels[HEIGHT/2*WIDTH+WIDTH/2];}

    void capture(RobotEntity robot) {
        clear();
        if(robot==null||!robot.packAvailable())return;
        var sample=robot.renderSample(1);
        int mount=robot.bodyIndex(robot.viewBody());
        if(sample==null||mount<0||mount>=sample.linkCount())return;
        var rotation=sample.rotation(mount);
        var offset=robot.viewOffset();
        var link=sample.linkPosition(mount);
        var origin=new Vec3d(sample.rootX()+link[0],sample.rootY()+link[1],sample.rootZ()+link[2])
            .add(transform(rotation,new Vec3d(offset[0],offset[1],offset[2])));
        var world=robot.getWorld();
        var forward=transform(rotation,new Vec3d(1,0,0)).normalize();
        var boxes=world.getOtherEntities(robot,new Box(origin,origin).expand(2*FAR),
            entity->!entity.isSpectator()&&entity.canHit()).stream()
            .map(entity->entity.getBoundingBox()).filter(box->!box.contains(origin)).toList();
        for(int y=0;y<HEIGHT;y++)for(int x=0;x<WIDTH;x++){
            var direction=transform(rotation,ray(x,y));
            var start=origin.add(direction.multiply(NEAR));
            var end=origin.add(direction.multiply(FAR));
            var block=world.raycast(new RaycastContext(start,end,RaycastContext.ShapeType.OUTLINE,RaycastContext.FluidHandling.NONE,robot));
            Vec3d hit=block.getType()==HitResult.Type.MISS?null:block.getPos();
            if(hit!=null)end=hit;
            for(var box:boxes){
                if(box.contains(start)){hit=start;break;}
                var candidate=box.raycast(start,end);
                if(candidate.isPresent()){hit=candidate.get();end=hit;}
            }
            pixels[y*WIDTH+x]=hit==null?0:encode(hit.subtract(origin).dotProduct(forward));
        }
        available=true;
    }

    private static Vec3d transform(Quaternionf rotation,Vec3d direction) {
        var v=rotation.transform(new Vector3f((float)direction.x,(float)direction.y,(float)direction.z));
        return new Vec3d(v.x,v.y,v.z);
    }

    static int color(int code) {
        if(code==0)return 0xff10161b;
        int gray=248-(code-1)*208/254;
        return 0xff000000|gray<<16|gray<<8|gray;
    }

    void draw(DrawContext draw,int x,int y,int w,int h) {
        for(int row=0;row<HEIGHT;row++){
            int top=y+row*h/HEIGHT,bottom=y+(row+1)*h/HEIGHT;
            for(int col=0;col<WIDTH;){
                int code=pixels[row*WIDTH+col],end=col+1;
                while(end<WIDTH&&pixels[row*WIDTH+end]==code)end++;
                draw.fill(x+col*w/WIDTH,top,x+end*w/WIDTH,bottom,color(code));
                col=end;
            }
        }
        int cx=x+w/2,cy=y+h/2;
        draw.fill(cx-6,cy,cx-2,cy+1,0xff7ce0c4);
        draw.fill(cx+3,cy,cx+7,cy+1,0xff7ce0c4);
        draw.fill(cx,cy-6,cx+1,cy-2,0xff7ce0c4);
        draw.fill(cx,cy+3,cx+1,cy+7,0xff7ce0c4);
        draw.drawBorder(x-1,y-1,w+2,h+2,0xff536864);
    }
}
