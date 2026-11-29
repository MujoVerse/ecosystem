package dev.mujobots.render;

/** One immutable physical instant: absolute Minecraft root and root-relative link poses. */
public record PhysicsPoseFrame(long step, double rootX, double rootY, double rootZ, float[] links) {
    public PhysicsPoseFrame { links=links.clone(); }
    /** Seven values/link: relative Minecraft XYZ, then world Minecraft quaternion WXYZ. */
    @Override public float[] links() { return links.clone(); }
    public int linkCount() { return links.length/7; }
}
