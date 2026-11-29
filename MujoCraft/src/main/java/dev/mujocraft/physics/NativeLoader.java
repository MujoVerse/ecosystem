package dev.mujocraft.physics;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Properties;

final class NativeLoader {
    private static boolean loaded;

    private NativeLoader() {}

    static synchronized void load() {
        if (loaded) return;
        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        String platform = os.contains("mac") ? "macos" : os.contains("win") ? "windows" : "linux";
        String arch = switch (System.getProperty("os.arch")) {
            case "aarch64", "arm64" -> "arm64";
            case "amd64", "x86_64" -> "x86_64";
            default -> throw new IllegalStateException("Unsupported native architecture");
        };
        String resource = "natives/" + platform + "-" + arch + "/";
        String development = System.getProperty("mujocraft.nativeDir");
        try {
            Properties manifest = new Properties();
            Path directory;
            if (development != null) {
                directory = Path.of(development).resolve(resource);
                try (InputStream in = Files.newInputStream(directory.resolve("manifest.properties"))) {
                    manifest.load(in);
                }
            } else {
                try (InputStream in = NativeLoader.class.getClassLoader().getResourceAsStream(resource + "manifest.properties")) {
                    if (in == null) throw new IOException("The mod does not bundle natives for " + platform + "-" + arch);
                    manifest.load(in);
                }
                directory = Files.createTempDirectory("mujocraft-native-");
                directory.toFile().deleteOnExit();
                for (String key : new String[] {"mujoco", "bridge"}) {
                    String name = manifest.getProperty(key);
                    try (InputStream in = NativeLoader.class.getClassLoader().getResourceAsStream(resource + name)) {
                        if (in == null) throw new IOException("Missing bundled native: " + name);
                        Path file = directory.resolve(name);
                        Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
                        file.toFile().deleteOnExit();
                    }
                }
            }
            if (!"3".equals(manifest.getProperty("bridgeApi")))
                throw new IOException("Native bridge needs rebuilding for the current Java API on " + platform + "-" + arch);
            System.load(directory.resolve(manifest.getProperty("mujoco")).toAbsolutePath().toString());
            System.load(directory.resolve(manifest.getProperty("bridge")).toAbsolutePath().toString());
            loaded = true;
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load the bundled MuJoCo runtime", e);
        }
    }
}
