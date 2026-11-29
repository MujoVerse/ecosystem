package dev.mujobots.item;

import com.mojang.serialization.Codec;
import dev.mujobots.api.RobotRegistry;
import dev.mujobots.entity.RobotEntity;
import dev.mujobots.exhibit.ExhibitContent;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup;
import net.minecraft.component.ComponentType;
import net.minecraft.item.*;
import net.minecraft.item.tooltip.TooltipType;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.*;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import java.util.List;

public final class RobotItems {
    public static final ComponentType<String> ROBOT_ID=Registry.register(Registries.DATA_COMPONENT_TYPE,Identifier.of("mujobots","robot_id"),
        ComponentType.<String>builder().codec(Codec.STRING).packetCodec(PacketCodecs.STRING).build());
    public static final ComponentType<String> PACK_ID=Registry.register(Registries.DATA_COMPONENT_TYPE,Identifier.of("mujobots","robot_pack"),
        ComponentType.<String>builder().codec(Codec.STRING).packetCodec(PacketCodecs.STRING).build());
    public static final Item CAPSULE=Registry.register(Registries.ITEM,Identifier.of("mujobots","robot_capsule"),new Capsule(new Item.Settings().maxCount(16)));
    public static final Item REMOTE=Registry.register(Registries.ITEM,Identifier.of("mujobots","robot_remote"),new Item(new Item.Settings().maxCount(1)){
        @Override public TypedActionResult<ItemStack> use(net.minecraft.world.World world,net.minecraft.entity.player.PlayerEntity player,Hand hand){
            if(!world.isClient&&player instanceof net.minecraft.server.network.ServerPlayerEntity server
                &&!dev.mujobots.remote.RobotRemote.reopen(server))player.sendMessage(Text.translatable("remote.mujobots.select"),true);
            return TypedActionResult.success(player.getStackInHand(hand),world.isClient);
        }
    });
    public static final ItemGroup TAB=Registry.register(Registries.ITEM_GROUP,Identifier.of("mujobots","robots"),
        FabricItemGroup.builder().displayName(Text.translatable("itemGroup.mujobots.robots"))
            .icon(()->RobotRegistry.all().isEmpty()?new ItemStack(ExhibitContent.PEDESTAL_ITEM):capsule(RobotRegistry.creativeOrder().getFirst().id()))
            .entries((context,entries)->{
                RobotRegistry.creativeOrder().forEach(robot->entries.add(capsule(robot.id())));
                entries.add(REMOTE);entries.add(ExhibitContent.PEDESTAL_ITEM);
            }).build());
    private RobotItems() {}
    public static void init() {
        UseEntityCallback.EVENT.register((player,world,hand,entity,hit)->{
            boolean remote=player.getStackInHand(hand).isOf(REMOTE)
                ||hand==Hand.MAIN_HAND&&player.getMainHandStack().isEmpty()&&player.getOffHandStack().isOf(REMOTE);
            if(!remote||!(entity instanceof RobotEntity robot)||!robot.packAvailable())return ActionResult.PASS;
            if(world.isClient)return ActionResult.SUCCESS;
            return useRemote(player,robot);
        });
    }
    public static ActionResult useRemote(net.minecraft.entity.player.PlayerEntity player,RobotEntity robot) {
        if(player instanceof net.minecraft.server.network.ServerPlayerEntity server)
            return dev.mujobots.remote.RobotRemote.open(server,robot)?ActionResult.SUCCESS:ActionResult.FAIL;
        return ActionResult.PASS;
    }
    public static ItemStack capsule(String id) {
        var stack=new ItemStack(CAPSULE);stack.set(ROBOT_ID,id);stack.set(PACK_ID,RobotRegistry.packFor(id));return stack;
    }
    private static Text missing(ItemStack stack) {
        String id=stack.getOrDefault(ROBOT_ID,"");
        return RobotRegistry.missingMessage(id,stack.getOrDefault(PACK_ID,RobotRegistry.packFor(id)));
    }
    private static final class Capsule extends Item {
        Capsule(Settings settings) {super(settings);}
        @Override public Text getName(ItemStack stack) {
            String id=stack.getOrDefault(ROBOT_ID,"");var robot=RobotRegistry.get(id);
            return id.isEmpty()?super.getName(stack):Text.translatable("item.mujobots.robot_capsule.named",robot==null?Text.literal(id):robot.displayName());
        }
        @Override public void appendTooltip(ItemStack stack,TooltipContext context,List<Text> tooltip,TooltipType type) {
            String id=stack.getOrDefault(ROBOT_ID,"");var robot=RobotRegistry.get(id);
            if(robot==null)tooltip.add(missing(stack).copy().formatted(Formatting.RED));
            else {
                tooltip.add(Text.translatable("item.mujobots.robot_capsule.pack",robot.packId(),
                    Text.translatable("exhibit.mujobots.category."+robot.category())).formatted(Formatting.GRAY));
                tooltip.add(Text.translatable("catalogue.mujobots.kind."+(robot.live()?"live":"exhibit")).formatted(robot.live()?Formatting.GREEN:Formatting.GOLD));
            }
        }
        @Override public ActionResult useOnBlock(ItemUsageContext context) {
            var stack=context.getStack();String id=stack.getOrDefault(ROBOT_ID,"");
            if(RobotRegistry.get(id)==null) {
                if(!context.getWorld().isClient&&context.getPlayer()!=null)context.getPlayer().sendMessage(missing(stack),false);
                return ActionResult.FAIL;
            }
            if(context.getWorld() instanceof ServerWorld world) {
                var feet=Vec3d.ofBottomCenter(context.getBlockPos().offset(context.getSide()));
                float yaw=context.getPlayer()==null?0:MathHelper.wrapDegrees(context.getPlayer().getYaw()+180);
                try {RobotRegistry.spawn(world,id,feet,yaw);}
                catch(IllegalStateException error) {
                    if(context.getPlayer()!=null)context.getPlayer().sendMessage(Text.translatable("message.mujobots.runtime",id,error.getMessage()),false);
                    return ActionResult.FAIL;
                }
                if(context.getPlayer()!=null&&!context.getPlayer().getAbilities().creativeMode)stack.decrement(1);
            }
            return ActionResult.success(context.getWorld().isClient);
        }
    }
}
