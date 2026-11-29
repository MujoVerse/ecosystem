package dev.mujobots.api;

import java.util.List;
import java.util.Locale;

/** Search metadata only: opening a catalogue must not start a controller or physics world. */
public final class RobotCatalogue {
    public enum Kind { ALL, LIVE, EXHIBIT }
    public enum Ability { ALL, WALKING, SHOOTING, RECOVERY }
    public record Entry(String id, String english, String chinese, String category, boolean live,
                        boolean walking, boolean shooting, boolean recovery) {
        public boolean matches(String query, Kind kind, Ability ability) {
            if (kind == Kind.LIVE && !live || kind == Kind.EXHIBIT && live) return false;
            if (ability == Ability.WALKING && !walking || ability == Ability.SHOOTING && !shooting
                || ability == Ability.RECOVERY && !recovery) return false;
            String searchable = (id + " " + english + " " + chinese + " " + category).toLowerCase(Locale.ROOT);
            return List.of(query.strip().toLowerCase(Locale.ROOT).split("\\s+")).stream().allMatch(searchable::contains);
        }
    }
    private RobotCatalogue() {}
    public static int creativeSlot(int inventorySlot) {
        if (inventorySlot < 0 || inventorySlot >= 36) throw new IllegalArgumentException("Not a main inventory slot");
        return inventorySlot < 9 ? inventorySlot + 36 : inventorySlot;
    }
}
