package dev.minearena.football;

import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class FootballPlayerSourceTest {
    @Test
    void fivePlayerLanesConvergeBeforeTheShootContactRadius() {
        Vec3d ball = Vec3d.ZERO;
        Vec3d farRobot = new Vec3d(-8, 0, 0);
        Vec3d nearRobot = new Vec3d(-.4, 0, .8);
        for (int number = 1; number <= 5; number++) {
            Vec3d farTarget = FootballPlayerSource.ballTarget(ball, farRobot, 1, number);
            assertEquals((number - 3) * 1.05, farTarget.z, 1e-12,
                "player " + number + " keeps its lane while crossing the field");

            Vec3d nearTarget = FootballPlayerSource.ballTarget(ball, nearRobot, 1, number);
            assertEquals(0, nearTarget.z, .201,
                "player " + number + " must converge to the ball before SHOOT");
        }
    }
}
