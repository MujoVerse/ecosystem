package dev.minepilot.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Properties;

final class DriveHudOptions {
    enum Position {
        BOTTOM_CENTER, TOP_CENTER, BOTTOM_LEFT, BOTTOM_RIGHT, TOP_LEFT, TOP_RIGHT;
        String key() { return "hud.minepilot.position." + name().toLowerCase(Locale.ROOT); }
    }

    Position position = Position.BOTTOM_CENTER;
    boolean debug;
    boolean markers = true;
    boolean toggleCommand;

    void reset() { position = Position.BOTTOM_CENTER; debug = false; markers = true; toggleCommand = false; }

    void load(Path path) throws IOException {
        reset();
        if (!Files.isRegularFile(path)) return;
        Properties properties = new Properties();
        try (var reader = Files.newBufferedReader(path)) { properties.load(reader); }
        try { position = Position.valueOf(properties.getProperty("position", position.name())); }
        catch (IllegalArgumentException ignored) { position = Position.BOTTOM_CENTER; }
        debug = Boolean.parseBoolean(properties.getProperty("debug", "false"));
        markers = Boolean.parseBoolean(properties.getProperty("markers", "true"));
        toggleCommand = Boolean.parseBoolean(properties.getProperty("toggleCommand", "false"));
    }

    void save(Path path) throws IOException {
        Properties properties = new Properties();
        properties.setProperty("position", position.name());
        properties.setProperty("debug", Boolean.toString(debug));
        properties.setProperty("markers", Boolean.toString(markers));
        properties.setProperty("toggleCommand", Boolean.toString(toggleCommand));
        Files.createDirectories(path.getParent());
        try (var writer = Files.newBufferedWriter(path)) { properties.store(writer, "MinePilot HUD"); }
    }
}
