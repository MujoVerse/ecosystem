package dev.mujobots.robot;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** The exported Torch float32 normalizer and ELU network; no external inference runtime. */
public final class DensePolicy {
    private record Layer(int input, int output, float[] weights, float[] bias) {}
    private final float[] mean, std;
    private final float normalizerEpsilon;
    private final Layer[] layers;

    private DensePolicy(float[] mean, float[] std, Layer[] layers,float normalizerEpsilon) {
        this.mean = mean; this.std = std; this.layers = layers;
        this.normalizerEpsilon=normalizerEpsilon;
    }

    public static DensePolicy load(InputStream stream) {
        try (stream) {
            ByteBuffer input = ByteBuffer.wrap(stream.readAllBytes()).order(ByteOrder.LITTLE_ENDIAN);
            if(input.getInt()!=0x31564D52)throw new IllegalArgumentException("Unsupported robot policy format");
            int version=input.getInt();
            if(version!=1&&version!=2)throw new IllegalArgumentException("Unsupported robot policy version");
            int inputs = input.getInt(), outputs = input.getInt(), count = input.getInt();
            float epsilon=version==2?input.getFloat():1e-8f;
            float[] mean = floats(input, inputs), std = floats(input, inputs);
            Layer[] layers = new Layer[count];
            int previous = inputs;
            for (int i = 0; i < count; i++) {
                int width = input.getInt(), height = input.getInt();
                if (width != previous) throw new IllegalArgumentException("Disconnected network layer");
                layers[i] = new Layer(width, height, floats(input, width * height), floats(input, height));
                previous = height;
            }
            if (previous != outputs || input.hasRemaining()) throw new IllegalArgumentException("Policy shape does not match its header");
            return new DensePolicy(mean, std, layers,epsilon);
        } catch (IOException failure) { throw new IllegalStateException("Cannot load robot policy", failure); }
    }

    private static float[] floats(ByteBuffer input, int count) {
        float[] result = new float[count];
        for (int i = 0; i < count; i++) result[i] = input.getFloat();
        return result;
    }

    public float[] predict(double[] observation) {
        long start = dev.mujocraft.physics.PhysicsTimings.start();
        try {
        if (observation.length != mean.length) throw new IllegalArgumentException("Policy observation size mismatch");
        float[] current = new float[mean.length];
        for (int i = 0; i < current.length; i++) current[i] = ((float) observation[i] - mean[i]) / (std[i] + normalizerEpsilon);
        for (int l = 0; l < layers.length; l++) {
            Layer layer = layers[l];
            float[] next = new float[layer.output];
            for (int row = 0; row < next.length; row++) {
                float value = layer.bias[row];
                int offset = row * layer.input;
                for (int column = 0; column < layer.input; column++) value += layer.weights[offset + column] * current[column];
                next[row] = l + 1 < layers.length && value < 0 ? (float) Math.expm1(value) : value;
            }
            current = next;
        }
        return current;
        } finally { dev.mujocraft.physics.PhysicsTimings.finish(dev.mujocraft.physics.PhysicsTimings.INFERENCE, start); }
    }
}
