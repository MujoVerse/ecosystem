package dev.mujobots.pack;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import org.slf4j.LoggerFactory;
import java.util.*;
import java.nio.file.Path;
import java.nio.file.Files;

/** Discovery is exclusively through Fabric metadata, never classpath enumeration. */
public final class RobotPacks {
    private static final Map<String,PackValidator.Entry> ROBOTS=new LinkedHashMap<>(),EXHIBITS=new LinkedHashMap<>();
    private static final Set<String> PACKS=new LinkedHashSet<>();
    private static final Map<String,String> OWNERS=new LinkedHashMap<>();
    private static boolean discovered;
    private static final PackAssets ASSET_FILES=new PackAssets();
    private RobotPacks() {}
    public static synchronized void discover() {
        if(discovered)return;discovered=true;
        var logger=LoggerFactory.getLogger("MujoBots/Packs");
        for(ModContainer mod:FabricLoader.getInstance().getAllMods().stream().sorted(Comparator.comparing(m->m.getMetadata().getId())).toList()) {
            var pointer=mod.getMetadata().getCustomValue("mujobots:pack");if(pointer==null)continue;
            try {
                String name=PackValidator.path(pointer.getAsString());
                Path manifest=mod.findPath(name).orElseThrow(()->new IllegalArgumentException("schema: missing manifest "+name));
                Path root=manifest;for(String ignored:name.split("/"))root=root.getParent();
                var all=new HashSet<>(ROBOTS.keySet());all.addAll(EXHIBITS.keySet());
                var pack=PackValidator.validate(root,name,all,PACKS);
                for(var entry:pack.robots()) {
                    try(var input=Files.newBufferedReader(root.resolve("assets/mujobots/"+entry.root()+"robot.json"))) {
                        var data=com.google.gson.JsonParser.parseReader(input).getAsJsonObject();
                        dev.mujobots.api.RobotControllerKinds.get(entry.kind()).validatePack(root,
                            new dev.mujobots.api.RobotDefinition(entry.id(),entry.kind(),pack.id(),entry.root(),data));
                    }
                }
                ASSET_FILES.add(root);
                PACKS.add(pack.id());
                pack.robots().forEach(e->{ROBOTS.put(e.id(),e);OWNERS.put(e.id(),pack.id());});
                pack.exhibits().forEach(e->{EXHIBITS.put(e.id(),e);OWNERS.put(e.id(),pack.id());});
                logger.info("Installed robot pack {} ({} robots, {} exhibits)",pack.id(),pack.robots().size(),pack.exhibits().size());
            } catch(Exception error) {logger.error("Disabled robot pack {}: {}",mod.getMetadata().getId(),error.toString());}
        }
        if(PACKS.isEmpty())logger.warn("No MujoBots robot pack is installed. Install a robot pack to use robots; saved robots are preserved.");
    }
    public static java.io.InputStream resource(String name) {
        if(!discovered)return RobotPacks.class.getClassLoader().getResourceAsStream(name); // non-Fabric parity tests
        return ASSET_FILES.open(name);
    }
    public static boolean hasResource(String name) {
        return discovered ? ASSET_FILES.contains(name) : RobotPacks.class.getClassLoader().getResource(name)!=null;
    }
    public static boolean hasRobot(String id){return ROBOTS.containsKey(id);}
    public static Set<String> exhibits(){return Collections.unmodifiableSet(EXHIBITS.keySet());}
    public static Set<String> installed(){return Collections.unmodifiableSet(PACKS);}
    public static Collection<PackValidator.Entry> entries(){
        var entries=new ArrayList<>(ROBOTS.values());entries.addAll(EXHIBITS.values());return List.copyOf(entries);
    }
    public static String owner(String id){return OWNERS.get(id);}
    public static String exhibitRoot(String id){var e=EXHIBITS.get(id);return e==null?null:e.root();}
    public static void requireRobot(String id){if(!hasRobot(id))throw new IllegalStateException("needs MujoBots "+id.toUpperCase(Locale.ROOT)+" pack");}
}
