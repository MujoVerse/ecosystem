package dev.minepilot.client;

/** All dimensions are Minecraft GUI units, not framebuffer pixels. */
record DriveHudLayout(int x, int y, int width, int height) {
    static DriveHudLayout place(int screenWidth, int screenHeight, int desiredWidth, int desiredHeight,
                                DriveHudOptions.Position position) {
        int margin = Math.min(8, Math.min(screenWidth, screenHeight) / 8);
        int width = Math.max(1, Math.min(desiredWidth, screenWidth - margin * 2));
        int height = Math.max(1, Math.min(desiredHeight, screenHeight - margin * 2));
        int x = switch (position) {
            case TOP_LEFT, BOTTOM_LEFT -> margin;
            case TOP_RIGHT, BOTTOM_RIGHT -> screenWidth - width - margin;
            default -> (screenWidth - width) / 2;
        };
        int y = switch (position) {
            case TOP_LEFT, TOP_RIGHT, TOP_CENTER -> margin;
            default -> screenHeight - height - margin;
        };
        return new DriveHudLayout(x, y, width, height);
    }
}
