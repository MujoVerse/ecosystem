package dev.mujobots.testing;

import dev.mujobots.api.*;
import dev.mujobots.controller.policy.*;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.block.Blocks;
import net.minecraft.nbt.*;
import net.minecraft.test.*;
import net.minecraft.util.math.*;
import java.util.*;

/** Real native scenes keep stepping after model faults and incompatible saves. */
public final class PolicyFailureGameTests implements FabricGameTest {
    @CustomTestProvider public Collection<TestFunction> installedTests(){return PackGameTests.installed(this);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=100,batchId="policy_failure_shape",pack="unitree_go1")
    public void wrongShapeOnnxHoldsDefaults(TestContext context){run(context,0);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=100,batchId="policy_failure_nan",pack="unitree_go1")
    public void nanActionHoldsDefaults(TestContext context){run(context,1);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=100,batchId="policy_failure_width",pack="unitree_go1")
    public void wrongActionWidthHoldsDefaults(TestContext context){run(context,2);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=100,batchId="policy_restore_history",pack="unitree_go1")
    public void incompatibleHistoryNbtResetsWithoutThrowing(TestContext context){run(context,3);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=100,batchId="policy_restore_command",pack="unitree_go1")
    public void oldCommandEnvelopeNbtResetsWithoutThrowing(TestContext context){run(context,4);}
    @RobotGameTest(templateName="mujocraft:test_room",tickLimit=100,batchId="policy_restore_action",pack="unitree_go1")
    public void overflowingActionNbtResetsWithoutThrowing(TestContext context){run(context,5);}
    private void run(TestContext context,int fault) {
        var world=context.getWorld();BlockPos origin=context.getAbsolutePos(BlockPos.ORIGIN).add(96,0,0);
        for(int x=0;x<20;x++)for(int z=0;z<16;z++)world.setBlockState(origin.add(x,3,z),Blocks.STONE.getDefaultState());
        var feet=Vec3d.ofBottomCenter(origin.add(5,4,6));
        var centre=new ChunkPos(BlockPos.ofFloored(feet));var forced=new ArrayList<ChunkPos>();
        for(int x=centre.x-1;x<=centre.x+1;x++)for(int z=centre.z-1;z<=centre.z+1;z++)
            if(!world.getForcedChunks().contains(ChunkPos.toLong(x,z))) {
                world.setChunkForced(x,z,true);forced.add(new ChunkPos(x,z));
            }
        world.getServer().runTasks(()->{world.getChunkManager().executeQueuedTasks();return world.shouldTickEntity(BlockPos.ofFloored(feet));});
        var robot=RobotRegistry.create(world,"unitree_go1");robot.spawnAt(feet,-90);
        var policy=(PolicyController)robot.controller();var spec=policy.spec();boolean[] released={false};
        context.assertTrue(robot.claimControl(new RobotControlSource(){
            @Override public void beforeStep(RobotControlContext control){}
            @Override public void released(String reason){released[0]=true;}
        }),"Fault fixture claims control before initialization");
        if(fault==0) {
            var wrong=spec.data.deepCopy();
            wrong.getAsJsonObject("observation").getAsJsonArray("terms").remove(0);
            wrong.getAsJsonArray("models").get(0).getAsJsonObject().add("input_shape",
                com.google.gson.JsonParser.parseString("[1,45]"));
            // Use the real installed ONNX with a structurally valid, wrong-width ABI.
            policy.initializeInferenceWith(()->{
                var pack=PolicyControllerKind.pack(robot.definition());
                try(var input=pack.resource(PolicySpec.text(spec.network,"file"))) {
                    OnnxSignature.validate(input.readAllBytes(),new PolicySpec(wrong));
                }catch(java.io.IOException error){throw new IllegalStateException(error);}
                throw new AssertionError("Wrong shape must fail during initialize");
            });
        }
        else if(fault<3)policy.initializeInferenceWith(()->observation->{
            if(fault==2)return new float[1];
            var action=new float[spec.actionJoints.length];action[0]=Float.NaN;return action;
        });
        else {
            var saved=robot.writeNbt(new NbtCompound());
            // Exercise Entity.readNbt -> readCustomDataFromNbt, not a direct history helper.
            var state=saved.getCompound("controller");
            saved.putBoolean("externalControlled",false);
            state.putLong("policySteps",17);
            state.getList("targets",NbtElement.DOUBLE_TYPE).set(0,NbtDouble.of(spec.defaults[0]+.1));
            if(fault==3) {
                var frames=new NbtList();frames.add(NbtFloat.of(1));
                state.getCompound("observation").put("frames",frames);
            } else if(fault==4)state.getList("command",NbtElement.DOUBLE_TYPE).set(2,NbtDouble.of(2*Math.PI));
            else state.getList("lastAction",NbtElement.DOUBLE_TYPE).set(0,NbtDouble.of(1e300));
            robot.releaseControl("NBT fixture");released[0]=false;
            robot.readNbt(saved);
            context.assertTrue(policy.policySteps()==0&&Arrays.equals(policy.walkCommand(),new double[3]),"Incompatible history resets locomotion");
            context.assertTrue(Arrays.equals(policy.controlTargets(),spec.defaults),"Invalid saved locomotion resets default targets");
        }
        final var accepted=policy;
        world.spawnEntity(robot);
        context.waitAndRun(40,()->{
            try {
                context.assertTrue(robot.physicsSteps()>=250,"Server and native scene keep ticking after policy/NBT failure");
                if(fault<3) {
                    context.assertTrue(robot.recoveryStatus().state()==RobotRecoveryStatus.State.FAILED,"Fault is reported as FAILED");
                    context.assertTrue(robot.controlSource()==null&&released[0],"Failure releases the source");
                    context.assertTrue(Arrays.equals(accepted.controlTargets(),spec.defaults),"Failed robot holds default position targets");
                    context.assertTrue(Arrays.equals(robot.walkCommand(),new double[3]),"Failed robot clears motion");
                    context.assertTrue(!robot.claimControl(control->{}),"Failed policy refuses new control");
                    context.assertTrue(accepted.policySteps()==0,"Failed policy is not retried each tick");
                } else context.assertTrue(robot.recoveryStatus().state()==RobotRecoveryStatus.State.READY&&robot.uprightCosine()>.9,
                    "Repaired history resumes a standing policy");
                context.complete();
            }finally{robot.discard();for(var chunk:forced)world.setChunkForced(chunk.x,chunk.z,false);}
        });
    }
}
