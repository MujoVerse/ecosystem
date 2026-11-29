package dev.mujocraft.physics;

import dev.mujocraft.api.RobotModel;
import dev.mujocraft.physics.PhysicsBackend.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.w3c.dom.Element;

/** Java metadata for the MJCF supplied to the backend. Uses no additional JNI symbols. */
public final class MjcfLayout {
    private final Map<String, JointType> joints = new LinkedHashMap<>();
    private final Map<String, JointRange> ranges = new HashMap<>();
    private final Map<String, SensorType> sensors = new LinkedHashMap<>();
    /** Declared limits in radians for hinges, metres for slides. */
    public record JointRange(double minimum,double maximum) {}
    private record JointDefaults(JointType type,String limited,String range) {
        JointDefaults overlay(Element joint) {
            return new JointDefaults(joint.hasAttribute("type")?MjcfLayout.type(joint.getAttribute("type")):type,
                joint.hasAttribute("limited")?joint.getAttribute("limited"):limited,
                joint.hasAttribute("range")?joint.getAttribute("range"):range);
        }
    }
    private record Compiler(boolean radians,boolean autolimits) {}
    private MjcfLayout() {}

    public static MjcfLayout read(String scene, RobotModel[] attachments) {
        MjcfLayout layout = new MjcfLayout();
        layout.add(scene(scene), "", null);
        for (RobotModel model : attachments) layout.add(load(model.mjcf(), new HashSet<>()), model.prefix(), model.rootBody());
        return layout;
    }
    public String[] jointNames() { return joints.keySet().toArray(String[]::new); }
    public JointRange jointRange(String name) { return ranges.get(name); }
    public SensorType sensorType(String name) {
        SensorType type = sensors.get(Objects.requireNonNull(name));
        if (type == null) throw new IllegalArgumentException("Unknown physics sensor: " + name);
        return type;
    }
    public List<JointLayout> joints(String[] names) {
        List<JointLayout> result = new ArrayList<>(); int q = 0, v = 0;
        for (String name : names) {
            JointType type = joints.get(name);
            if (type == null) throw new IllegalArgumentException("Unknown physics joint: " + name);
            int nq = type == JointType.FREE ? 7 : type == JointType.BALL ? 4 : 1;
            int nv = type == JointType.FREE ? 6 : type == JointType.BALL ? 3 : 1;
            result.add(new JointLayout(name, type, nq, nv, q, v)); q += nq; v += nv;
        }
        return List.copyOf(result);
    }
    /** Existing named JNI reads report actual widths; check every joint and the packed totals. */
    public void crossCheck(PhysicsBackend backend) {
        int nq = 0, nv = 0;
        for (JointLayout joint : joints(jointNames())) {
            int actualQ = backend.jointPositions(new String[]{joint.name()}).length;
            int actualV = backend.jointVelocities(new String[]{joint.name()}).length;
            if (actualQ != joint.qposDimension() || actualV != joint.qvelDimension())
                throw new IllegalStateException("MJCF/native joint layout mismatch for '" + joint.name()
                    + "': derived " + joint.qposDimension() + "/" + joint.qvelDimension() + ", native " + actualQ + "/" + actualV);
            nq += joint.qposDimension(); nv += joint.qvelDimension();
        }
        if (backend.jointPositions(jointNames()).length != nq || backend.jointVelocities(jointNames()).length != nv)
            throw new IllegalStateException("MJCF/native packed qpos/qvel layout totals differ");
    }
    private void add(Element model, String prefix, String rootName) {
        var builtin = new JointDefaults(JointType.HINGE,"auto","");
        Map<String, JointDefaults> defaults = new HashMap<>(); defaults.put("", builtin); defaults.put("main", builtin);
        Compiler compiler=new Compiler(false,true);
        for (Element child : ModelVersions.children(model)) {
            if(child.getTagName().equals("default"))defaults(child,builtin,defaults);
            if(child.getTagName().equals("compiler"))compiler=new Compiler("radian".equals(child.getAttribute("angle")),
                !"false".equals(child.getAttribute("autolimits")));
        }
        Set<String> objects = new HashSet<>();
        boolean foundRoot = rootName == null;
        for (Element child : ModelVersions.children(model)) if (child.getTagName().equals("worldbody")) {
            if (rootName == null) visit(child, "", prefix, defaults, compiler, objects);
            else {
                Element root = findBody(child, rootName);
                if (root == null) continue;
                foundRoot = true;
                // childclass is inherited even when an attached subtree starts below the source's root.
                String inherited = "";
                for (var parent = root.getParentNode(); parent instanceof Element element; parent = parent.getParentNode())
                    if (element.hasAttribute("childclass")) { inherited = element.getAttribute("childclass"); break; }
                visit(root, inherited, prefix, defaults, compiler, objects);
            }
        }
        if (!foundRoot) throw new IllegalArgumentException("Unknown MJCF root body: " + rootName);
        for (Element child : ModelVersions.children(model)) if (child.getTagName().equals("sensor"))
            for (Element sensor : ModelVersions.children(child)) if (sensor.hasAttribute("name")) {
                boolean attached = true;
                for (String ref : List.of("joint", "site", "body", "tendon", "actuator", "objname"))
                    if (sensor.hasAttribute(ref) && rootName != null && !objects.contains(sensor.getAttribute(ref))
                        && Set.of("joint", "site", "body", "objname").contains(ref)) attached = false;
                if (attached) sensors.put(prefix + sensor.getAttribute("name"), switch (sensor.getTagName()) {
                    case "jointpos" -> SensorType.JOINT_POSITION;
                    case "jointvel" -> SensorType.JOINT_VELOCITY;
                    case "gyro" -> SensorType.GYROSCOPE;
                    case "accelerometer" -> SensorType.ACCELEROMETER;
                    default -> SensorType.OTHER;
                });
            }
    }
    private static void defaults(Element element, JointDefaults inherited, Map<String, JointDefaults> result) {
        var spec = inherited;
        for (Element child : ModelVersions.children(element)) if (child.getTagName().equals("joint")) spec=spec.overlay(child);
        result.put(element.getAttribute("class"), spec);
        if (!element.hasAttribute("class") || element.getAttribute("class").equals("main")) {
            result.put("", spec); result.put("main", spec);
        }
        for (Element child : ModelVersions.children(element)) if (child.getTagName().equals("default")) defaults(child, spec, result);
    }
    private void visit(Element element, String inherited, String prefix, Map<String, JointDefaults> defaults, Compiler compiler, Set<String> objects) {
        String childClass = element.hasAttribute("childclass") ? element.getAttribute("childclass") : inherited;
        if (element.hasAttribute("name")) objects.add(element.getAttribute("name"));
        if (Set.of("joint", "freejoint").contains(element.getTagName()) && element.hasAttribute("name")) {
            String name = prefix + element.getAttribute("name");
            String effectiveClass = element.hasAttribute("class") ? element.getAttribute("class") : inherited;
            var spec=defaults.get(effectiveClass);
            JointType type;
            if(element.getTagName().equals("freejoint"))type=JointType.FREE;
            else {
                if(spec==null&&!element.hasAttribute("type"))throw new IllegalArgumentException("Unknown MJCF default class: " + effectiveClass);
                spec=(spec==null?defaults.get(""):spec).overlay(element);type=spec.type();
                var range=range(spec,compiler);
                if(range!=null)ranges.put(name,range);
            }
            if (joints.putIfAbsent(name, type) != null) throw new IllegalArgumentException("Duplicate MJCF joint: " + name);
        }
        for (Element child : ModelVersions.children(element)) visit(child, childClass, prefix, defaults, compiler, objects);
    }
    private static JointRange range(JointDefaults spec,Compiler compiler) {
        if(spec.type()!=JointType.HINGE&&spec.type()!=JointType.SLIDE)return null;
        if(!"true".equals(spec.limited())&&!("auto".equals(spec.limited())&&compiler.autolimits()))return null;
        if(spec.range().isBlank())return null;
        var bounds=spec.range().trim().split("\\s+");
        if(bounds.length!=2)return null;
        try {
            double min=Double.parseDouble(bounds[0]),max=Double.parseDouble(bounds[1]);
            if(!compiler.radians()&&spec.type()==JointType.HINGE){min=Math.toRadians(min);max=Math.toRadians(max);}
            return Double.isFinite(min)&&Double.isFinite(max)&&min<max?new JointRange(min,max):null;
        } catch(NumberFormatException ignored){return null;}
    }
    private static JointType type(String text) {
        return switch (text) {
            case "free" -> JointType.FREE; case "ball" -> JointType.BALL;
            case "slide" -> JointType.SLIDE; case "hinge" -> JointType.HINGE;
            default -> throw new IllegalArgumentException("Unknown MJCF joint type: " + text);
        };
    }
    private static Element findBody(Element parent, String name) {
        if (parent.getTagName().equals("body") && parent.getAttribute("name").equals(name)) return parent;
        for (Element child : ModelVersions.children(parent)) { Element found = findBody(child, name); if (found != null) return found; }
        return null;
    }
    static Element scene(String xml) {
        Element root = ModelVersions.parse(xml);
        expand(root, Path.of("").toAbsolutePath(), new HashSet<>()); return root;
    }
    static Element load(Path path, Set<Path> chain) {
        Path file = path.toAbsolutePath().normalize();
        if (!chain.add(file)) throw new IllegalArgumentException("Cyclic MJCF include: " + file);
        try {
            Element root = ModelVersions.parse(Files.readString(file));
            expand(root, file.getParent(), chain); return root;
        } catch (IOException error) { throw new IllegalArgumentException("Cannot load MJCF metadata " + file, error); }
        finally { chain.remove(file); }
    }
    private static void expand(Element parent, Path directory, Set<Path> chain) {
        for (Element child : ModelVersions.children(parent)) {
            if (!child.getTagName().equals("include")) { expand(child, directory, chain); continue; }
            Element included = load(directory.resolve(child.getAttribute("file")), chain);
            for (Element element : ModelVersions.children(included))
                parent.insertBefore(parent.getOwnerDocument().importNode(element, true), child);
            parent.removeChild(child);
        }
    }
}
