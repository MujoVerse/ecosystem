package dev.mujocraft.physics;

import dev.mujocraft.api.RobotModel;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.*;
import org.xml.sax.InputSource;

/** Fingerprints of named integration scopes, independent of unrelated terrain and spawn poses. */
final class ModelVersions {
    private final Map<String, String> signatures;
    private ModelVersions(Map<String, String> signatures) { this.signatures = signatures; }
    Map<String, String> all() { return signatures; }
    Map<String, String> select(String prefix) {
        Map<String, String> result = new TreeMap<>();
        signatures.forEach((key, version) -> { if (key.substring(key.indexOf(':') + 1).startsWith(prefix)) result.put(key, version); });
        return result;
    }
    static ModelVersions read(String xml, RobotModel[] attachments) {
        Element scene = MjcfLayout.scene(xml);
        MjcfLayout layout = MjcfLayout.read(xml, new RobotModel[0]);
        Map<String, String> signatures = new TreeMap<>();
        StringBuilder shared = new StringBuilder();
        for (Element child : children(scene)) if (!Set.of("worldbody", "keyframe").contains(child.getTagName()))
            shared.append(canonical(child));
        for (Element child : children(scene)) if (child.getTagName().equals("worldbody"))
            collectBodies(child, "", shared.toString(), layout, signatures);
        for (Element child : children(scene)) if (!Set.of("worldbody", "keyframe", "default", "asset", "option", "compiler").contains(child.getTagName())) {
            String version = BackendSnapshot.hash(shared + signatures.toString());
            objectKeys(child, "").forEach(key -> signatures.put(key, version));
        }
        // Native full snapshots also include global userdata, which has no object name.
        for (Element child : children(scene)) if (child.getTagName().equals("size") && child.hasAttribute("nuserdata"))
            signatures.put("global:", BackendSnapshot.hash(shared.toString()));
        for (RobotModel attachment : attachments) {
            String content = source(attachment.mjcf(), new HashSet<>());
            String version = BackendSnapshot.hash(attachment.rootBody() + "\n" + content);
            Set<String> objects = objectKeys(MjcfLayout.load(attachment.mjcf(), new HashSet<>()), attachment.prefix());
            objects.forEach(key -> signatures.put(key, version));
        }
        return new ModelVersions(signatures);
    }
    private static String source(Path file, Set<Path> seen) {
        Path path = file.toAbsolutePath().normalize();
        if (!seen.add(path)) return "";
        String text = readFile(path); StringBuilder result = new StringBuilder(text);
        NodeList includes = parse(text).getElementsByTagName("include");
        for (int i = 0; i < includes.getLength(); i++) {
            Element include = (Element) includes.item(i);
            result.append(source(path.getParent().resolve(include.getAttribute("file")), seen));
        }
        return result.toString();
    }
    private static String readFile(Path file) {
        try { return Files.readString(file); }
        catch (IOException error) { throw new IllegalArgumentException("Cannot fingerprint MJCF " + file, error); }
    }
    static Element parse(String xml) {
        try {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            return factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml))).getDocumentElement();
        } catch (Exception error) { throw new IllegalArgumentException("Cannot parse MJCF model", error); }
    }
    static List<Element> children(Element parent) {
        List<Element> result = new ArrayList<>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling())
            if (node instanceof Element element) result.add(element);
        return result;
    }
    private static void collectBodies(Element parent, String frames, String shared, MjcfLayout layout, Map<String,String> signatures) {
        for (Element body : children(parent)) {
            if (body.getTagName().equals("frame")) {
                Element frame = (Element) body.cloneNode(false);
                collectBodies(body, frames + canonical(frame), shared, layout, signatures);
            } else if (body.getTagName().equals("body")) {
                Element definition = (Element) body.cloneNode(true);
                boolean free = children(body).stream().anyMatch(joint -> joint.getTagName().equals("freejoint")
                    || joint.getTagName().equals("joint") && (joint.getAttribute("type").equals("free")
                        || joint.hasAttribute("name") && layout.joints(new String[]{joint.getAttribute("name")}).get(0).type() == PhysicsBackend.JointType.FREE));
                if (free) { definition.removeAttribute("pos"); definition.removeAttribute("quat"); }
                String version = BackendSnapshot.hash(shared + frames + canonical(definition));
                objectKeys(body, "").forEach(key -> signatures.put(key, version));
            }
        }
    }
    private static Set<String> objectKeys(Element element, String prefix) {
        Set<String> result = new HashSet<>();
        String kind = element.getTagName().equals("freejoint") ? "joint" : element.getTagName();
        if (element.getParentNode() instanceof Element parent && Set.of("actuator", "sensor", "equality", "plugin").contains(parent.getTagName())) kind = parent.getTagName();
        if (element.hasAttribute("name")) result.add(kind + ":" + prefix + element.getAttribute("name"));
        for (Element child : children(element)) result.addAll(objectKeys(child, prefix));
        return result;
    }
    private static String canonical(Element element) {
        StringBuilder value = new StringBuilder("<").append(element.getTagName());
        var attributes = element.getAttributes(); Map<String, String> sorted = new TreeMap<>();
        for (int i = 0; i < attributes.getLength(); i++) sorted.put(attributes.item(i).getNodeName(), attributes.item(i).getNodeValue());
        sorted.forEach((key, text) -> value.append(' ').append(key).append('=').append(text.length()).append(':').append(text));
        value.append('>');
        for (Element child : children(element)) value.append(canonical(child));
        return value.append("</").append(element.getTagName()).append('>').toString();
    }
}
