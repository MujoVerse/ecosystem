package dev.minepilot.bridge;

import com.google.gson.JsonObject;
import dev.mujocraft.api.RobotModel;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.*;

/** MJCF identity/order, independent of policy/render/recording joint lists. */
public final class BodyModel {
    private final RobotModel model;
    private final String sha256,modelId;
    private final List<String> bodies=new ArrayList<>(),joints=new ArrayList<>();
    private final Map<String,String> inputs=new LinkedHashMap<>();
    public BodyModel(RobotModel model) {
        this.model=model;
        try {
            sha256=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(model.mjcf())));
            Document document=parse(model.mjcf().toAbsolutePath().normalize(),new HashSet<>());
            modelId=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
                inputs.entrySet().stream().map(e->e.getKey()+"\0"+e.getValue()+"\n").collect(java.util.stream.Collectors.joining()).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            Element root=null;
            NodeList list=document.getElementsByTagName("body");
            for(int i=0;i<list.getLength();i++) if(((Element)list.item(i)).getAttribute("name").equals(model.rootBody())) {root=(Element)list.item(i);break;}
            if(root==null) throw new IllegalArgumentException("MJCF root body missing: "+model.rootBody());
            visit(root);
        } catch(Exception error) {throw new IllegalArgumentException("Cannot describe MJCF "+model.mjcf()+": "+error.getMessage(),error);}
    }
    private Document parse(Path path,Set<Path> includes) throws Exception {
        if(!includes.add(path))throw new IllegalArgumentException("Recursive MJCF include: "+path);
        inputs.put(model.mjcf().toAbsolutePath().normalize().getParent().relativize(path).toString().replace('\\','/'),
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))));
        var factory=DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
        Document doc=factory.newDocumentBuilder().parse(path.toFile());
        // MuJoCo include wrapper contents are spliced in-place, preserving MJCF tree order.
        while(doc.getElementsByTagName("include").getLength()>0) {
            Element include=(Element)doc.getElementsByTagName("include").item(0);
            Document child=parse(path.getParent().resolve(include.getAttribute("file")).normalize(),includes);
            Node parent=include.getParentNode();
            for(Node item=child.getDocumentElement().getFirstChild();item!=null;item=item.getNextSibling()) parent.insertBefore(doc.importNode(item,true),include);
            parent.removeChild(include);
        }
        includes.remove(path);return doc;
    }
    private void visit(Element element) {
        switch(element.getTagName()) {
            case "body" -> {String name=element.getAttribute("name");if(name.isEmpty())throw new IllegalArgumentException("Body stream needs named MJCF bodies");bodies.add(name);}
            case "joint","freejoint" -> {
                String name=element.getAttribute("name");if(name.isEmpty())throw new IllegalArgumentException("Model description needs named MJCF joints");
                joints.add(name);
            }
            case "composite","replicate","flexcomp","attach" -> throw new IllegalArgumentException("Generated MJCF bodies need a compiled-model name API: "+element.getTagName());
            default -> { }
        }
        for(Node child=element.getFirstChild();child!=null;child=child.getNextSibling()) if(child instanceof Element e)visit(e);
    }
    public List<String> bodyNames() {return List.copyOf(bodies);}
    public List<String> jointNames() {return List.copyOf(joints);}
    public String[] qualifiedBodies() {return bodies.stream().map(model::qualified).toArray(String[]::new);}
    public String id() {return modelId;}
    public boolean matches(RobotModel current) {return model.equals(current);}
    public JsonObject describe(String robot,String assetId) {
        return BridgeJson.object("robot",robot,"asset_id",assetId,"model_id",modelId,"mjcf_path",model.mjcf().toAbsolutePath().normalize().toString(),
            "mjcf_sha256",sha256,"mjcf_inputs",inputs,"root_body",model.rootBody(),"body_names",bodies,"joint_names",joints,
            "name_order","mjcf_depth_first","frame","mujoco_world_z_up","quaternion_order","wxyz",
            "body_pose_phase","before_physics_step","physics_dt",.002,"body_pose_hz",500);
    }
}
