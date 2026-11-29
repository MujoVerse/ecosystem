package dev.mujocraft.physics;

/** Axis-aligned box in Minecraft's coordinate basis, local or world as documented by its caller. */
public record CollisionBox(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
    public double min(int axis) { return axis == 0 ? minX : axis == 1 ? minY : minZ; }
    public double max(int axis) { return axis == 0 ? maxX : axis == 1 ? maxY : maxZ; }
    public CollisionBox offset(double x, double y, double z) {
        return new CollisionBox(minX + x, minY + y, minZ + z, maxX + x, maxY + y, maxZ + z);
    }
    public CollisionBox extend(int axis, double end) {
        return new CollisionBox(minX, minY, minZ, axis == 0 ? end : maxX, axis == 1 ? end : maxY, axis == 2 ? end : maxZ);
    }
    public String geomXml(boolean dynamic) {
        double[] p = Frames.toMujoco((minX + maxX) / 2, (minY + maxY) / 2, (minZ + maxZ) / 2);
        return "<geom type=\"box\" pos=\"" + p[0] + " " + p[1] + " " + p[2]
            + "\" size=\"" + (maxX - minX) / 2 + " " + (maxZ - minZ) / 2 + " " + (maxY - minY) / 2
            + "\" contype=\"" + (dynamic ? 2 : 1) + "\" conaffinity=\"" + (dynamic ? 3 : 2) + "\"/>";
    }
}
