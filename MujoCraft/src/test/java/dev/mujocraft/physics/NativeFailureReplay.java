package dev.mujocraft.physics;

/** Explicit local diagnostic. Its private captured model/state are never packaged. */
public final class NativeFailureReplay {
    public static void main(String[] args) {
        try (var world = new NativePhysicsWorld()) {
            world.loadFixtureForTest(args[0]);
            double before = world.time();
            world.step(1);
            double[] after = world.diagnosticsForTest();
            if (Math.abs(after[0]-before-.002)>1e-12 || after[1]>20 || after[2]>20 || after[5]<1)
                throw new AssertionError(java.util.Arrays.toString(after));
            System.out.println("F10 exact failure replay PASS: time,max_velocity,max_contact_position,contacts,constraints,fallbacks="+java.util.Arrays.toString(after));
        }
    }
}
