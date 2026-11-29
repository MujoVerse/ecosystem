package dev.mujocraft.physics;

import dev.mujocraft.api.RobotModel;
import java.io.*;
import java.util.*;
import org.w3c.dom.Element;

/** Deterministic test double: independent joint kinematics, no dynamics or contacts. Never a runtime fallback. */
public final class FakeBackend implements PhysicsBackend {
    private record Joint(double[] q, double[] v) {}
    private record Body(String parent, double[] pose, String free) {}
    private record Sensor(SensorType type, String joint) {}
    private final Map<String, Joint> joints = new LinkedHashMap<>();
    private final Map<String, Body> bodies = new LinkedHashMap<>();
    private final Map<String, Double> controls = new LinkedHashMap<>();
    private final Map<String, Sensor> sensors = new LinkedHashMap<>();
    private MjcfLayout layout;
    private ModelVersions models;
    private double time, timestep = .002;
    private boolean closed;
    @Override public String id() { return "fake"; }
    @Override public String engineVersion() { return "1"; }
    @Override public Set<Capability> capabilities() { return Set.of(); }
    @Override public Set<SensorType> sensorTypes() { return Set.of(SensorType.JOINT_POSITION, SensorType.JOINT_VELOCITY); }
    private void open() { if (closed) throw new IllegalStateException("Fake world has been closed"); }
    private void compiled() { open(); if (layout == null) throw new IllegalStateException("Fake world has no compiled scene"); }
    @Override public SensorType sensorType(String name) { compiled(); return layout.sensorType(name); }
    @Override public List<JointLayout> jointLayout(String[] names) { compiled(); return layout.joints(names); }
    @Override public void rebuild(String xml, RobotModel[] attachments) {
        open();
        if (attachments.length != 0) throw unsupported("MJCF attachments in this minimal test double");
        MjcfLayout nextLayout = MjcfLayout.read(xml, attachments);
        ModelVersions nextModels = ModelVersions.read(xml, attachments);
        Map<String, Joint> old = new LinkedHashMap<>(joints);
        joints.clear(); bodies.clear(); controls.clear(); sensors.clear();
        layout = nextLayout; models = nextModels;
        for (JointLayout joint : layout.joints(layout.jointNames())) {
            double[] q = new double[joint.qposDimension()], v = new double[joint.qvelDimension()];
            if (joint.type() == JointType.FREE) q[3] = 1;
            if (joint.type() == JointType.BALL) q[0] = 1;
            joints.put(joint.name(), new Joint(q, v));
        }
        Element scene = ModelVersions.parse(xml);
        bodies.put("world", new Body(null, new double[]{0,0,0,1,0,0,0}, null));
        for (Element section : ModelVersions.children(scene)) {
            switch (section.getTagName()) {
                case "option" -> { if (section.hasAttribute("timestep")) timestep(Double.parseDouble(section.getAttribute("timestep"))); }
                case "worldbody" -> { for (Element body : ModelVersions.children(section)) if (body.getTagName().equals("body")) body(body, "world"); }
                case "actuator" -> { for (Element actuator : ModelVersions.children(section)) controls.put(actuator.getAttribute("name"), 0.); }
                case "sensor" -> { for (Element sensor : ModelVersions.children(section)) {
                    String name = sensor.getAttribute("name"); sensors.put(name, new Sensor(layout.sensorType(name), sensor.getAttribute("joint")));
                } }
            }
        }
        old.forEach((name, value) -> { if (joints.containsKey(name) && joints.get(name).q.length == value.q.length) joints.put(name, value); });
    }
    private void body(Element element, String parent) {
        String name = element.getAttribute("name"), free = null;
        double[] pose = {0,0,0,1,0,0,0}; numbers(element, "pos", pose, 0); numbers(element, "quat", pose, 3);
        for (Element child : ModelVersions.children(element)) if (Set.of("joint", "freejoint").contains(child.getTagName())) {
            String joint = child.getAttribute("name");
            if (layout.joints(new String[]{joint}).getFirst().type() == JointType.FREE) {
                free = joint; System.arraycopy(pose, 0, joints.get(joint).q, 0, 7);
            }
        }
        bodies.put(name, new Body(parent, pose, free));
        for (Element child : ModelVersions.children(element)) if (child.getTagName().equals("body")) body(child, name);
    }
    private static void numbers(Element element, String attribute, double[] values, int offset) {
        if (!element.hasAttribute(attribute)) return;
        String[] parts = element.getAttribute(attribute).trim().split("\\s+");
        for (int i = 0; i < parts.length; i++) values[offset+i] = Double.parseDouble(parts[i]);
    }
    private static <T> T named(Map<String,T> map, String name) {
        T value = map.get(name); if (value == null) throw new IllegalArgumentException("Unknown fake object: " + name); return value;
    }
    @Override public void step(int count) {
        compiled(); if (count < 0) throw new IllegalArgumentException("Negative steps");
        for (int step = 0; step < count; step++) {
            for (JointLayout joint : layout.joints(layout.jointNames())) {
                Joint state = joints.get(joint.name());
                int width = joint.type() == JointType.FREE ? 3 : joint.qposDimension() == 1 ? 1 : 0;
                for (int i = 0; i < width; i++) state.q[i] += state.v[i] * timestep;
            }
            time += timestep;
        }
    }
    @Override public double time() { compiled(); return time; }
    @Override public void time(double value) { compiled(); time = value; }
    @Override public double timestep() { compiled(); return timestep; }
    @Override public void timestep(double value) { compiled(); if (!Double.isFinite(value) || value <= 0) throw new IllegalArgumentException("Positive timestep required"); timestep = value; }
    private double[] values(String[] names, boolean velocity) {
        compiled(); return Arrays.stream(names).flatMapToDouble(name -> Arrays.stream(velocity ? named(joints,name).v : named(joints,name).q)).toArray();
    }
    private void values(String[] names, double[] values, boolean velocity) {
        if (values.length != values(names, velocity).length || Arrays.stream(values).anyMatch(x -> !Double.isFinite(x)))
            throw new IllegalArgumentException("Incorrect joint values");
        int at = 0;
        for (String name : names) {
            Joint joint = named(joints,name); double[] target = velocity ? joint.v : joint.q;
            System.arraycopy(values, at, target, 0, target.length); at += target.length;
            if (!velocity && target.length > 1) normalize(target, target.length == 7 ? 3 : 0);
        }
    }
    private static void normalize(double[] q, int start) {
        double length = 0; for (int i = start; i < start+4; i++) length += q[i]*q[i];
        length = Math.sqrt(length);
        if (length == 0) { q[start] = 1; return; }
        for (int i = start; i < start+4; i++) q[i] /= length;
    }
    @Override public double[] jointPositions(String[] names) { return values(names,false); }
    @Override public void jointPositions(String[] names,double[] values) { values(names,values,false); }
    @Override public double[] jointVelocities(String[] names) { return values(names,true); }
    @Override public void jointVelocities(String[] names,double[] values) { values(names,values,true); }
    @Override public double[] controls(String[] names) { compiled(); return Arrays.stream(names).mapToDouble(name -> named(controls,name)).toArray(); }
    @Override public void controls(String[] names,double[] values) {
        controls(names); if (names.length != values.length) throw new IllegalArgumentException("Incorrect control count");
        for (int i=0;i<names.length;i++) controls.put(names[i],values[i]);
    }
    @Override public double[] sensor(String name) {
        compiled(); Sensor sensor = named(sensors,name);
        if (!sensorTypes().contains(sensor.type)) throw unsupported("sensor type " + sensor.type);
        return sensor.type == SensorType.JOINT_POSITION ? jointPositions(new String[]{sensor.joint}) : jointVelocities(new String[]{sensor.joint});
    }
    private double[] pose(String name) {
        Body body = named(bodies,name);
        if (body.free != null) return named(joints,body.free).q.clone();
        double[] result = body.pose.clone();
        if (body.parent != null) { double[] parent = pose(body.parent); for (int i=0;i<3;i++) result[i] += parent[i]; }
        return result;
    }
    @Override public double[] bodyPoses(String[] names) { compiled(); return Arrays.stream(names).flatMapToDouble(name -> Arrays.stream(pose(name))).toArray(); }
    @Override public double[] bodyVelocity(String name) { compiled(); Body body = named(bodies,name); return body.free == null ? new double[6] : named(joints,body.free).v.clone(); }
    @Override public double[] state(String name) {
        compiled(); Body body = named(bodies,name); if (body.free == null) throw new IllegalArgumentException("Not a free body: " + name);
        double[] result = Arrays.copyOf(pose(name),13); System.arraycopy(named(joints,body.free).v,0,result,7,6); return result;
    }
    @Override public void setState(String name,double[] state) {
        state(name); if (state.length != 13) throw new IllegalArgumentException("Free state width is 13");
        String free = bodies.get(name).free; jointPositions(new String[]{free},Arrays.copyOf(state,7));
        jointVelocities(new String[]{free},Arrays.copyOfRange(state,7,13));
    }
    @Override public byte[] snapshot(String prefix) {
        compiled();
        try {
            var bytes = new ByteArrayOutputStream(); var out = new DataOutputStream(bytes);
            List<String> selected = joints.keySet().stream().filter(name -> name.startsWith(prefix)).toList();
            out.writeInt(selected.size());
            for (String name : selected) {
                out.writeUTF(name); Joint joint = joints.get(name);
                out.writeInt(joint.q.length); for (double value : joint.q) out.writeDouble(value);
                out.writeInt(joint.v.length); for (double value : joint.v) out.writeDouble(value);
            }
            var selectedControls = controls.keySet().stream().filter(name -> name.startsWith(prefix)).toList();
            out.writeInt(selectedControls.size()); for (String name : selectedControls) { out.writeUTF(name); out.writeDouble(controls.get(name)); }
            return BackendSnapshot.encode(id(),models.select(prefix),bytes.toByteArray());
        } catch (IOException impossible) { throw new UncheckedIOException(impossible); }
    }
    @Override public void restore(byte[] snapshot) {
        compiled(); byte[] payload = BackendSnapshot.decode(snapshot,id(),models.all());
        try {
            var in = new DataInputStream(new ByteArrayInputStream(payload));
            Map<String,Joint> saved = new LinkedHashMap<>(); Map<String,Double> commands = new LinkedHashMap<>();
            int count = in.readInt();
            for (int i=0;i<count;i++) {
                String name = in.readUTF(); Joint current = named(joints,name);
                int nq = in.readInt(); if (nq != current.q.length) throw new IllegalArgumentException("Joint width mismatch");
                double[] q = new double[nq]; for(int j=0;j<nq;j++)q[j]=in.readDouble();
                int nv = in.readInt(); if (nv != current.v.length) throw new IllegalArgumentException("Joint width mismatch");
                double[] v = new double[nv]; for(int j=0;j<nv;j++)v[j]=in.readDouble();
                saved.put(name,new Joint(q,v));
            }
            count=in.readInt(); for(int i=0;i<count;i++) {String name=in.readUTF();named(controls,name);commands.put(name,in.readDouble());}
            if(in.available()!=0)throw new IllegalArgumentException("Trailing fake snapshot data");
            joints.putAll(saved);controls.putAll(commands);
        } catch(IOException error) {throw new IllegalArgumentException("Invalid fake snapshot",error);}
    }
    @Override public void close() { closed=true; }
}
