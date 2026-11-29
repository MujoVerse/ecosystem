package dev.mujocraft.physics;

import java.util.List;

/** Describes a single shared contact scene. Values are numeric; IDs are generated UUID names. */
public final class SceneXml {
    public record Body(String name, double[] pose, List<CollisionBox> localBoxes) {}
    private SceneXml() {}

    public static String build(List<CollisionBox> terrain, List<Body> bodies) {
        StringBuilder out = new StringBuilder("<mujoco model=\"MujoCraft\"><option timestep=\"0.002\" gravity=\"0 0 -9.81\" integrator=\"implicitfast\"/>"
            + "<default><geom density=\"700\" friction=\"0.8 0.005 0.0001\"/></default><worldbody>");
        for (CollisionBox box : terrain) out.append(box.geomXml(false));
        for (Body body : bodies) {
            double[] p = body.pose;
            out.append("<body name=\"").append(body.name).append("\" pos=\"")
                .append(p[0]).append(' ').append(p[1]).append(' ').append(p[2])
                .append("\" quat=\"").append(p[3]).append(' ').append(p[4]).append(' ').append(p[5]).append(' ').append(p[6])
                .append("\"><freejoint name=\"joint_").append(body.name).append("\"/>");
            for (CollisionBox box : body.localBoxes) out.append(box.geomXml(true));
            out.append("</body>");
        }
        return out.append("</worldbody></mujoco>").toString();
    }
}
