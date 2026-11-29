package dev.mujocraft.physics;

/** Compiled MuJoCo collision geometry. Sizes and mesh vertices use the native local frame. */
public record ColliderGeometry(int id, int body, int type, double x, double y, double z, float[] vertices, String key) {
    public ColliderGeometry(int id, int body, int type, double x, double y, double z, float[] vertices) {
        this(id,body,type,x,y,z,vertices,"geometry_"+id);
    }
    public ColliderGeometry {
        vertices = vertices.clone();
        if (id < 0 || body <= 0 || type < 2 || type > 7
            || !Double.isFinite(x + y + z) || x <= 0 || y < 0 || z < 0 || vertices.length % 3 != 0
            || key == null || key.isEmpty() || key.length() > 1024) {
            throw new IllegalArgumentException("Invalid compiled entity collider");
        }
        for (float value : vertices) if (!Float.isFinite(value)) throw new IllegalArgumentException("Non-finite collider vertex");
    }

    @Override public float[] vertices() { return vertices.clone(); }
}
