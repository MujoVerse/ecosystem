package dev.mujobots.recording;

import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.stream.IntStream;

/** Unqualified model names; joint and action columns share this joint order. Server only. */
public record RecordingLayout(JsonObject manifest, String[] joints, String[] bodies, double controlRate) {
    public RecordingLayout(JsonObject manifest,String[] joints,String[] bodies) {this(manifest,joints,bodies,50);}
    /** Portable path below assets/mujobots, independent of the user's extraction directory. */
    public String modelAssetPath(String robotType) {
        return "robots/" + robotType + "/" + manifest.get("model").getAsString();
    }

    /** Scene XYZ -> absolute Z-up world XYZ. Orientations and other columns stay unchanged. */
    public static double[] absolutePoses(double[] scenePoses, double anchorX, double anchorY, double anchorZ) {
        double[] absolute = scenePoses.clone();
        for (int offset = 0; offset < absolute.length; offset += 7) {
            absolute[offset] += anchorX;
            absolute[offset + 1] -= anchorZ;
            absolute[offset + 2] += anchorY;
        }
        return absolute;
    }
    /** Locale-independent, unsigned UTF-8 byte order, also for supplementary Unicode names. */
    public static int[] nameOrder(String[] names) {
        return IntStream.range(0, names.length).boxed().sorted((a, b) -> Arrays.compareUnsigned(
            names[a].getBytes(StandardCharsets.UTF_8), names[b].getBytes(StandardCharsets.UTF_8)))
            .mapToInt(Integer::intValue).toArray();
    }

    public static String[] orderedNames(String[] names, int[] order) {
        return Arrays.stream(order).mapToObj(i -> names[i]).toArray(String[]::new);
    }

    public static double[] orderedValues(double[] values, int[] order) {
        return Arrays.stream(order).mapToDouble(i -> values[i]).toArray();
    }
}
