package dev.mujocraft.physics;

/** A MuJoCo fatal callback caught before it can terminate the JVM. */
public final class NativePhysicsException extends RuntimeException {
    public NativePhysicsException(String message) { super(message); }
}
