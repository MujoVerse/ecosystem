package dev.mujobots.render;

import org.joml.Quaternionf;

import java.util.ArrayList;
import java.util.List;

/** Small ordered native-pose history. Sampling never extrapolates physical motion. */
public final class PoseTimeline {
    public static final int CAPACITY=32;
    private final List<PhysicsPoseFrame> frames=new ArrayList<>(CAPACITY);

    public void add(PhysicsPoseFrame frame) {
        if (!frames.isEmpty()) {
            if(frame.links().length!=frames.getLast().links().length)return;
            long last=frames.getLast().step();
            if (frame.step()<last) return;
            if (frame.step()==last) { frames.set(frames.size()-1,frame); return; }
        }
        frames.add(frame);
        if (frames.size()>CAPACITY) frames.removeFirst();
    }

    public boolean isEmpty() { return frames.isEmpty(); }
    public long oldestStep() { return frames.getFirst().step(); }
    public long latestStep() { return frames.getLast().step(); }
    public List<PhysicsPoseFrame> frames() { return List.copyOf(frames); }

    public Sample sample(double requestedStep) {
        if (frames.isEmpty()) return null;
        if (requestedStep<=oldestStep()) return Sample.at(frames.getFirst());
        if (requestedStep>=latestStep()) return Sample.at(frames.getLast());
        for (int i=1;i<frames.size();i++) {
            PhysicsPoseFrame next=frames.get(i);
            if (requestedStep>next.step()) continue;
            if (requestedStep==next.step()) return Sample.at(next);
            PhysicsPoseFrame previous=frames.get(i-1);
            double alpha=(requestedStep-previous.step())/(next.step()-previous.step());
            float[] from=previous.links(),to=next.links(),links=new float[from.length];
            for (int offset=0;offset<links.length;offset+=7) {
                for (int axis=0;axis<3;axis++) links[offset+axis]=(float)(from[offset+axis]+(to[offset+axis]-from[offset+axis])*alpha);
                Quaternionf rotation=rotation(from,offset).slerp(rotation(to,offset),(float)alpha).normalize();
                links[offset+3]=rotation.w; links[offset+4]=rotation.x;
                links[offset+5]=rotation.y; links[offset+6]=rotation.z;
            }
            return new Sample(requestedStep,previous.step(),next.step(),alpha,
                previous.rootX()+(next.rootX()-previous.rootX())*alpha,
                previous.rootY()+(next.rootY()-previous.rootY())*alpha,
                previous.rootZ()+(next.rootZ()-previous.rootZ())*alpha,links);
        }
        throw new IllegalStateException("No bracket for a pose within its history");
    }

    private static Quaternionf rotation(float[] values,int offset) {
        return new Quaternionf(values[offset+4],values[offset+5],values[offset+6],values[offset+3]).normalize();
    }

    /** Selected instant plus the physical sample bracket used to produce it. */
    public record Sample(double step,long fromStep,long toStep,double alpha,
                         double rootX,double rootY,double rootZ,float[] links) {
        public Sample { links=links.clone(); }
        private static Sample at(PhysicsPoseFrame frame) {
            return new Sample(frame.step(),frame.step(),frame.step(),0,frame.rootX(),frame.rootY(),frame.rootZ(),frame.links());
        }
        @Override public float[] links() { return links.clone(); }
        public int linkCount() { return links.length/7; }
        public float[] linkPosition(int link) {
            int offset=link*7;
            return new float[]{links[offset],links[offset+1],links[offset+2]};
        }
        public Quaternionf rotation(int link) { return PoseTimeline.rotation(links,link*7); }
    }
}
