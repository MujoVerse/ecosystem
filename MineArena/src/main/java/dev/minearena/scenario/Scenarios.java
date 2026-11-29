package dev.minearena.scenario;
import net.minecraft.util.Identifier;
import java.util.LinkedHashMap;
import java.util.Map;
public final class Scenarios {
    private static final Map<Identifier,ScenarioType> TYPES=new LinkedHashMap<>();
    private Scenarios(){}
    public static void register(ScenarioType type){if(TYPES.putIfAbsent(type.id(),type)!=null)throw new IllegalArgumentException("Duplicate scenario "+type.id());}
    public static ScenarioType get(Identifier id){var type=TYPES.get(id);if(type==null)throw new IllegalArgumentException("Unknown scenario "+id);return type;}
    public static java.util.Collection<ScenarioType> all(){return java.util.List.copyOf(TYPES.values());}
}
