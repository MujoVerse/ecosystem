package dev.mujobots.testing;

import dev.mujobots.pack.RobotPacks;
import net.minecraft.test.*;
import java.util.*;

/** Fabric's runner has no skipped state: omit unavailable tests and emit explicit reasons. */
public final class PackGameTests {
    private PackGameTests() {}
    public static boolean offersShooting() {
        return dev.mujobots.api.RobotRegistry.all().stream().filter(dev.mujobots.api.RobotDefinition::live).anyMatch(r->r.capabilities().shooting());
    }
    public static boolean offersShooting(String robots) {
        if(robots.isEmpty())return offersShooting();
        return Arrays.stream(robots.split(",")).allMatch(id->{
            var robot=dev.mujobots.api.RobotRegistry.get(id);
            return robot!=null&&robot.live()&&robot.capabilities().shooting();
        });
    }
    public static Collection<TestFunction> installed(Object owner) {
        RobotPacks.discover();
        List<TestFunction> tests=new ArrayList<>();
        if(!System.getProperty("mujobots.packPersistencePhase", "").isEmpty())return tests; // isolated saved-world fixture

        for(var method:owner.getClass().getDeclaredMethods()) {
            var spec=method.getAnnotation(RobotGameTest.class);if(spec==null)continue;
            String name=(owner.getClass().getSimpleName()+"."+method.getName()).toLowerCase(Locale.ROOT);
            String reason=spec.shooting()&&!offersShooting(spec.pack()) ? "no installed pack offers shooting"
                : !spec.pack().isEmpty()&&!Arrays.stream(spec.pack().split(",")).allMatch(RobotPacks::hasRobot) ? "missing MujoBots "+spec.pack()+" pack"
                : !spec.optIn().isEmpty()&&!Boolean.getBoolean(spec.optIn()) ? "opt-in property "+spec.optIn()+" is false" : null;
            if(reason!=null){dev.mujobots.MujoBots.LOGGER.info("SKIP GameTest {}: {}",name,reason);continue;}
            tests.add(new TestFunction(spec.batchId(),name,spec.templateName(),net.minecraft.util.BlockRotation.NONE,
                spec.tickLimit(),0L,true,spec.manualOnly(),1,1,false,context->{
                try{method.invoke(owner,context);}catch(java.lang.reflect.InvocationTargetException error){
                    if(error.getCause() instanceof RuntimeException runtime)throw runtime;
                    if(error.getCause() instanceof Error fatal)throw fatal;
                    throw new RuntimeException(error.getCause());
                }catch(ReflectiveOperationException error){throw new RuntimeException(error);}
            }));
        }
        return tests;
    }
}
