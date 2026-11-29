package dev.mujobots.api;

import net.fabricmc.loader.api.FabricLoader;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Controller-kind ids are independent of robot ids and entity registrations. */
public final class RobotControllerKinds {
    private static Map<String, RobotControllerKind> kinds;
    private RobotControllerKinds() {}
    public static synchronized Map<String, RobotControllerKind> all() {
        if (kinds == null) {
            var loaded = new LinkedHashMap<String, RobotControllerKind>();
            for (var kind : FabricLoader.getInstance().getEntrypoints("mujobots:controller_kind", RobotControllerKind.class))
                if (loaded.putIfAbsent(kind.id(), kind) != null)
                    throw new IllegalStateException("Duplicate robot controller kind " + kind.id());
            kinds = Collections.unmodifiableMap(loaded);
        }
        return kinds;
    }
    public static RobotControllerKind get(String id) {
        var kind = all().get(id);
        if (kind == null) throw new IllegalArgumentException("Unknown robot controller kind " + id);
        return kind;
    }
}
