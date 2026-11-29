package dev.mujocraft.physics;

/** A proper rotation: Minecraft (X,Y,Z) -> MuJoCo (X,-Z,Y). */
public final class Frames {
    private Frames() {}
    public static double[] toMujoco(double x, double y, double z) { return new double[] {x, -z, y}; }
    public static double[] toMinecraft(double x, double y, double z) { return new double[] {x, z, -y}; }
    public static double[] quaternionToMujoco(double w, double x, double y, double z) {
        return new double[] {w, x, -z, y};
    }
    public static double[] quaternionToMinecraft(double w, double x, double y, double z) {
        return new double[] {w, x, z, -y};
    }
}
