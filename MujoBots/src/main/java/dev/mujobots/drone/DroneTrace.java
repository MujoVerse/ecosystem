package dev.mujobots.drone;

import com.google.gson.GsonBuilder;
import net.minecraft.util.math.Vec3d;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;

/** Pre-integration samples plus the actual control about to be applied to that step. */
final class DroneTrace {
    static final int STRIDE = 5;
    static final int MAX_ROWS = 6000;
    private static final String HEADER = "step,sim_time_s,mode,east_m,north_m,up_m,qw,qx,qy,qz,"
        + "ve_mps,vn_mps,vu_mps,body_wx_radps,body_wy_radps,body_wz_radps,"
        + "fl_target_radps,fr_target_radps,rr_target_radps,rl_target_radps,"
        + "fl_radps,fr_radps,rr_radps,rl_radps,fl_thrust_n,fr_thrust_n,rr_thrust_n,rl_thrust_n\n";
    private final StringBuilder csv = new StringBuilder(HEADER);
    private final Path path;
    private final UUID drone;
    private final String dimension;
    private final Instant started = Instant.now();
    private String engine;
    private double stepSeconds;
    private int rows;

    DroneTrace(Path directory, UUID drone, String dimension) {
        this.drone = drone;
        this.dimension = dimension;
        path = directory.resolve("flight-" + drone + "-" + UUID.randomUUID());
    }

    boolean append(long step, double time, double timestep, String engineVersion, double[] state,
                   Vec3d anchor, Quadrotor flight) {
        if (rows == MAX_ROWS) return true;
        if (rows++ == 0) {
            engine = engineVersion;
            stepSeconds = timestep;
        }
        csv.append(step).append(',').append(time).append(',').append(flight.mode());
        csv.append(',').append(anchor.x + state[0]).append(',').append(-anchor.z + state[1])
            .append(',').append(anchor.y + state[2]);
        for (int i = 3; i < state.length; i++) csv.append(',').append(state[i]);
        for (int i = 0; i < DroneModel.MOTORS; i++) csv.append(',').append(flight.rotorTarget(i));
        for (int i = 0; i < DroneModel.MOTORS; i++) csv.append(',').append(flight.rotorSpeed(i));
        for (int i = 0; i < DroneModel.MOTORS; i++) csv.append(',').append(flight.rotorThrust(i));
        csv.append('\n');
        return rows == MAX_ROWS;
    }

    Path write() throws IOException {
        Files.createDirectories(path.getParent());
        var meta = new Metadata(1, drone.toString(), dimension, started.toString(), rows, engine,
            stepSeconds, STRIDE, DroneModel.active());
        Files.writeString(path.resolveSibling(path.getFileName() + ".json"),
            new GsonBuilder().setPrettyPrinting().create().toJson(meta));
        Path result = path.resolveSibling(path.getFileName() + ".csv");
        Files.writeString(result, csv);
        return result;
    }

    private record Metadata(int schema, String drone, String dimension, String startedUtc, int samples,
                            String mujocoVersion, double stepSeconds, int stride, DroneModel.Profile profile) {}
}
