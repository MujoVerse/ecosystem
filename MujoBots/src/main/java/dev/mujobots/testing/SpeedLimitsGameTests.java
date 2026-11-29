package dev.mujobots.testing;

import com.google.gson.*;
import dev.mujobots.api.*;
import dev.mujobots.entity.RobotEntity;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.test.*;
import java.nio.file.*;
import java.util.*;

/** Live controller admission, reload and save/restore checks for every installed motion profile. */
public final class SpeedLimitsGameTests implements FabricGameTest {
    @CustomTestProvider public Collection<TestFunction> installedTests() { return PackGameTests.installed(this); }
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=40,batchId="zz_speed_limits",
        optIn="mujobots.speedLimitsAcceptance")
    public void editsReachExistingControllersAndSurviveReload(TestContext context)throws Exception {
        Path path=RobotSpeedLimits.path();byte[] original=Files.readAllBytes(path);
        int checked=0;
        try {
            var source=context.getWorld().getServer().getCommandSource();
            var dispatcher=context.getWorld().getServer().getCommandManager().getDispatcher();
            context.assertTrue(dispatcher.execute("mujobots speeds",source)>0,"Actual speed query command is registered");
            var document=JsonParser.parseString(new String(original,java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
            var rows=new JsonArray();
            for(var definition:RobotRegistry.all())if(definition.live())for(var profile:RobotMotionProfiles.profiles(definition)) {
                var robot=RobotRegistry.create(context.getWorld(),definition.id(),profile.id());
                var selected=RobotMotionProfiles.select(definition,profile.id());
                String key=RobotSpeedLimits.profile(selected);
                var before=robot.capabilities();
                var wide=new RobotSpeedLimits.Envelope(Math.min(-2,before.minimumForward()-1),before.maximumForward()+1,
                    Math.max(1.1,before.maximumLateral()+.5),Math.max(2.2,before.maximumYawRate()+.5));
                document.getAsJsonObject("robots").getAsJsonObject(definition.id()).add(key,wide.json());
                Files.writeString(path,new Gson().toJson(document));
                context.assertTrue(dispatcher.execute("mujobots speeds reload",source)>0,"Actual reload dispatcher accepts the configuration");
                context.assertTrue(robot.capabilities().maximumForward()==wide.maximumForward(),"Existing controller publishes edited speed");
                context.assertTrue(robot.capabilities().recovery()==before.recovery()
                    &&robot.capabilities().maximumShotSpeed()==before.maximumShotSpeed(),"WALK edit preserves other capabilities");
                robot.walk(100,-100,100);
                double[] applied=robot.walkCommand();
                context.assertTrue(applied[0]==wide.maximumForward()&&Math.abs(applied[1])<=wide.maximumLateral()
                    &&applied[2]==wide.maximumYawRate(),"Controller clamps to edited, not packaged, limits");
                NbtCompound saved=new NbtCompound();robot.controller().save(saved);
                var restored=RobotRegistry.create(context.getWorld(),definition.id(),profile.id());
                restored.controller().restore(saved);
                context.assertTrue(restored.walkCommand()[0]==wide.maximumForward(),"Above-default edited command survives controller restore");
                var narrow=new RobotSpeedLimits.Envelope(-.2,.3,.1,.4);
                document.getAsJsonObject("robots").getAsJsonObject(definition.id()).add(key,narrow.json());
                Files.writeString(path,new Gson().toJson(document));
                context.assertTrue(dispatcher.execute("mujobots speeds reload",source)>0,"Actual reload dispatcher applies lower limits");
                robot.walk(100,-100,100);
                applied=robot.walkCommand();
                context.assertTrue(applied[0]==.3&&Math.abs(applied[1])<=.1&&applied[2]==.4,"Live reload lowers the actual execution envelope");
                var row=new JsonObject();row.addProperty("robot",definition.id());row.addProperty("profile",key);
                row.addProperty("existing_controller_updated",true);row.addProperty("above_default_save_restored",true);
                row.addProperty("lower_limit_enforced",true);rows.add(row);checked++;
                robot.discard();restored.discard();
            }
            Path evidence=Path.of(System.getProperty("mujobots.speedLimitsEvidenceDir","build/reports/speed-limits"));
            Files.createDirectories(evidence);
            Files.writeString(evidence.resolve("live-reload.json"),new GsonBuilder().setPrettyPrinting().create().toJson(rows)+"\n");
            context.assertTrue(checked>0,"At least one live profile checked");
        } finally {
            Files.write(path,original);RobotSpeedLimits.reload(RobotRegistry.all());
        }
        context.complete();
    }
}
