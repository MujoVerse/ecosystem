package dev.mujobots.controller.g1;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;

/** Explicit root+29-joint reference; positions remain conditioning, never root writes. */
public final class G1Reference {
    public final String name;
    public final double fps, nominalSpeed, nominalYawRate;
    public final int loopStart,loopEnd;
    private final double[][] frames;
    public final double initialHeading;

    private G1Reference(String name,double fps,double speed,Double yawRate,int start,int end,double[][] frames) {
        this.name=name;this.fps=fps;nominalSpeed=Math.abs(speed);loopStart=start;loopEnd=end;this.frames=frames;
        initialHeading=G1Math.yaw(Arrays.copyOfRange(frames[0],3,7));
        if(yawRate!=null)nominalYawRate=yawRate;
        else {
            double change=0,previous=G1Math.yaw(Arrays.copyOfRange(frames[start],3,7));
            for(int i=start+1;i<end;i++) {
                double current=G1Math.yaw(Arrays.copyOfRange(frames[i],3,7));
                change+=Math.atan2(Math.sin(current-previous),Math.cos(current-previous));previous=current;
            }
            nominalYawRate=end-start>1?change*fps/(end-start-1):0;
        }
    }
    static G1Reference read(String name,JsonObject description,InputStream input) throws IOException {
        var rows=new ArrayList<double[]>();
        for(String line:new String(input.readAllBytes(),StandardCharsets.UTF_8).lines().toList()) {
            if(line.isBlank())continue;
            String[] cells=line.trim().split(",");
            if(rows.isEmpty()) {try {Double.parseDouble(cells[0]);}catch(NumberFormatException header){continue;}}
            if(cells.length!=36)throw new IllegalArgumentException("G1 reference must have36 qpos columns: "+name);
            double[] row=new double[36];for(int i=0;i<36;i++)row[i]=Double.parseDouble(cells[i]);rows.add(row);
        }
        if(rows.size()<2)throw new IllegalArgumentException("G1 reference has fewer than2 frames: "+name);
        int start=description.has("loopStart")?description.get("loopStart").getAsInt():0;
        int end=description.has("loopEnd")?description.get("loopEnd").getAsInt():rows.size();
        if(start<0||end>rows.size()||end<=start)throw new IllegalArgumentException("Invalid G1 loop interval: "+name);
        return new G1Reference(name,description.get("fps").getAsDouble(),description.get("nominalSpeed").getAsDouble(),
            description.has("nominalYawRate")?description.get("nominalYawRate").getAsDouble():null,start,end,rows.toArray(double[][]::new));
    }
    public int frameCount(){return frames.length;}
    private double mapped(double frame,boolean loop) {
        if(loop&&frame>=loopEnd)frame=loopStart+(frame-loopStart)%(loopEnd-loopStart);
        return Math.clamp(frame,0,frames.length-1);
    }
    public double[] sample(double frame,boolean loop) {
        double position=mapped(frame,loop);int first=(int)Math.floor(position);
        int next=loop&&first+1>=loopEnd?loopStart:Math.min(first+1,frames.length-1);
        double alpha=position-first;double[] result=new double[36];
        for(int i=0;i<36;i++)result[i]=frames[first][i]+alpha*(frames[next][i]-frames[first][i]);
        double[] q=G1Math.slerp(Arrays.copyOfRange(frames[first],3,7),Arrays.copyOfRange(frames[next],3,7),alpha);
        System.arraycopy(q,0,result,3,4);return result;
    }
}
