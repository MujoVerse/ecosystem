package dev.minepilot.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class DriveInputFocusTest {
    @Test void focusedPlayerCanDrive() {
        assertTrue(DriveInputFocus.accepts(true, false));
    }

    @Test void unfocusedPlayerReleasesInput() {
        assertFalse(DriveInputFocus.accepts(false, false));
    }

    @Test void inputScriptCanDriveWithoutWindowFocus() {
        assertTrue(DriveInputFocus.accepts(false, true));
        assertTrue(DriveInputFocus.accepts(true, true));
    }

}
