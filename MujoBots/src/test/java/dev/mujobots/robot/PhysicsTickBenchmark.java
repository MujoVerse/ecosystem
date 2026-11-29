package dev.mujobots.robot;
import dev.mujobots.controller.t2.T2WalkController;
import dev.mujobots.controller.t2.T2Pack;

import com.google.gson.GsonBuilder;
import dev.mujocraft.api.RobotModel;
import dev.mujocraft.physics.*;
import java.nio.file.*;
import java.util.*;

/** Opt-in microbenchmark. Measures 25 physics/control substeps, excluding Minecraft and rebuild work. */
public final class PhysicsTickBenchmark {
    public static void main(String[] args) throws Exception {
        var rows=new ArrayList<Map<String,Object>>();
        for(int robots:new int[]{1,5,10})rows.add(measure(robots,0));
        for(int bodies:new int[]{1,10,100})rows.add(measure(0,bodies));
        var report=Map.of("scope","25 x 2 ms physics steps with T2 WALK control; excludes Minecraft ticks, terrain capture and rebuilds",
            "backend","mujoco","engine_version",PhysicsBackends.version("mujoco"),"warmup_ticks",40,"measured_ticks",100,"rows",rows);
        Path output=Path.of("build/reports/physics-tick-benchmark.json");Files.createDirectories(output.getParent());
        String json=new GsonBuilder().setPrettyPrinting().create().toJson(report);Files.writeString(output,json+"\n");System.out.println(json);
    }
    private static Map<String,Object> measure(int count,int rigid) throws Exception {
        T2Pack pack=T2Pack.instance();
        Path xml=Path.of(PhysicsTickBenchmark.class.getClassLoader().getResource(T2Pack.RESOURCE+pack.manifest.get("model").getAsString()).toURI());
        RobotModel[] models=new RobotModel[count];T2WalkController[] controllers=new T2WalkController[count];String[][] joints=new String[count][];
        for(int i=0;i<count;i++){models[i]=new RobotModel("t"+i+"_",xml,"trunk");controllers[i]=new T2WalkController(pack);joints[i]=pack.qualify(models[i].prefix(),pack.joints);}
        List<SceneXml.Body> bodies=new ArrayList<>();
        for(int i=0;i<rigid;i++)bodies.add(new SceneXml.Body("cube_"+i,new double[]{(i%10)*3,(i/10)*3,.5,1,0,0,0},List.of(new CollisionBox(-.2,-.2,-.2,.2,.2,.2))));
        double[] milliseconds=new double[100];
        try(PhysicsBackend physics=PhysicsBackends.create("mujoco")) {
            physics.rebuild(SceneXml.build(List.of(new CollisionBox(-100,-1,-100,100,0,100)),bodies),models);
            for(int i=0;i<count;i++){physics.jointPositions(joints[i],pack.defaults);physics.setState(models[i].qualified("trunk"),new double[]{i*3,0,.98,1,0,0,0,0,0,0,0,0,0});}
            for(int tick=-40;tick<100;tick++) {
                long start=System.nanoTime();
                for(int step=0;step<25;step++) {
                    for(int i=0;i<count;i++) {
                        double[] root=physics.state(models[i].qualified("trunk"));
                        double[] torque=controllers[i].substep(physics.jointPositions(joints[i]),physics.jointVelocities(joints[i]),Arrays.copyOfRange(root,3,7),physics.sensor(models[i].qualified("angular-velocity")));
                        physics.controls(joints[i],torque);
                    }
                    physics.step(1);
                }
                if(tick>=0)milliseconds[tick]=(System.nanoTime()-start)/1_000_000.;
            }
        }
        Arrays.sort(milliseconds);
        return Map.of("t2_robots",count,"rigid_bodies",rigid,"mean_ms_per_physics_tick",Arrays.stream(milliseconds).average().orElseThrow(),
            "median_ms",milliseconds[50],"p95_ms",milliseconds[95]);
    }
}
