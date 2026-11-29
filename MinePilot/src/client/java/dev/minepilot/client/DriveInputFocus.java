package dev.minepilot.client;

/** Shared focus rule for driving and head input, independent of a native window. */
final class DriveInputFocus {
    private DriveInputFocus() {}

    static boolean accepts(boolean windowFocused, boolean scriptedInput) {
        return windowFocused || scriptedInput;
    }
}
