package dev.minearena.arena;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.LightBlock;
import net.minecraft.block.SlabBlock;
import net.minecraft.block.StairsBlock;
import net.minecraft.block.enums.SlabType;
import net.minecraft.state.property.Properties;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.GameRules;

/** A normal Minecraft stadium stored entirely as vanilla blocks in the world save. */
public final class ArenaScene {
    public static final int MIN_X = -23, MAX_X = 23, MIN_Z = -19, MAX_Z = 19, CEILING = 11;
    private static final BlockState TURF = Blocks.GREEN_CONCRETE.getDefaultState();
    private static final BlockState TURF_STRIPE = Blocks.GREEN_WOOL.getDefaultState();
    private static final BlockState LINE = Blocks.WHITE_CONCRETE.getDefaultState();
    private static final BlockState POST = Blocks.QUARTZ_BLOCK.getDefaultState();
    private static final BlockState TOP_BAR = Blocks.QUARTZ_SLAB.getDefaultState().with(SlabBlock.TYPE,SlabType.TOP);
    private static final BlockState BOARD = Blocks.QUARTZ_SLAB.getDefaultState();
    private ArenaScene() {}

    /** Replaces the explicitly selected stadium region only after complete preflight. */
    public static ArenaLayout build(ServerWorld world, BlockPos centerTop) {
        centerTop = centerTop.toImmutable();
        preflight(world,centerTop);
        for (int x=MIN_X; x<=MAX_X; x++) for (int z=MIN_Z; z<=MAX_Z; z++) {
            set(world,centerTop,x,-1,z,Blocks.BLUE_TERRACOTTA.getDefaultState());
            for (int y=0; y<=CEILING+1; y++) set(world,centerTop,x,y,z,Blocks.AIR.getDefaultState());
        }
        // All paint is flush with the full-block turf. No carpet or extra floor.
        for (int x=-13; x<=13; x++) for (int z=-9; z<=9; z++) {
            set(world,centerTop,x,-1,z,Math.floorMod(Math.floorDiv(x,2),2)==0 ? TURF : TURF_STRIPE);
        }
        lineX(world,centerTop,-11,11,-7); lineX(world,centerTop,-11,11,7);
        lineZ(world,centerTop,-7,7,-11); lineZ(world,centerTop,-7,7,11);
        lineZ(world,centerTop,-7,7,0);
        for (int x=-3; x<=3; x++) for (int z=-3; z<=3; z++) {
            if (Math.abs(Math.hypot(x,z)-ArenaLayout.CIRCLE_RADIUS) <= .45) set(world,centerTop,x,-1,z,LINE);
        }
        set(world,centerTop,0,-1,0,LINE);
        for (int sign : new int[]{-1,1}) {
            int end = sign*11, penalty = sign*6, goalArea = sign*9;
            rectangleOpen(world,centerTop,end,penalty,4);
            rectangleOpen(world,centerTop,end,goalArea,2);
            set(world,centerTop,sign*7,-1,0,LINE);
            for (int widthSign : new int[]{-1,1}) set(world,centerTop,sign*10,-1,widthSign*6,LINE);
            goal(world,centerTop,sign);
            for (int x=-13; x<=13; x++) set(world,centerTop,x,0,sign*9,BOARD);
            for (int z=-9; z<=9; z++) set(world,centerTop,sign*14,0,z,BOARD);
        }
        buildStands(world,centerTop);
        buildHall(world,centerTop);
        return new ArenaLayout(centerTop);
    }

    /** A dimensioned, inexpensive outdoor pitch; the original indoor field remains the default. */
    public static ArenaLayout build(ServerWorld world,BlockPos center,ArenaLayout.Dimensions dimensions) {
        return dimensions.equals(ArenaLayout.STANDARD)?build(world,center):CompactFieldScene.build(world,new ArenaLayout(center,dimensions));
    }

    private static void preflight(ServerWorld world, BlockPos center) {
        long volume = (long)(MAX_X-MIN_X+1)*(MAX_Z-MIN_Z+1)*(CEILING+3);
        int limit = world.getGameRules().getInt(GameRules.COMMAND_MODIFICATION_BLOCK_LIMIT);
        if (volume > limit) throw new IllegalArgumentException("Arena needs " + volume + " selected blocks; commandModificationBlockLimit=" + limit);
        if (center.getY()-1 < world.getBottomY() || center.getY()+CEILING+1 >= world.getTopY()) {
            throw new IllegalArgumentException("Arena must fit inside Minecraft's build height");
        }
        for (int x=Math.floorDiv(center.getX()+MIN_X,16); x<=Math.floorDiv(center.getX()+MAX_X,16); x++) {
            for (int z=Math.floorDiv(center.getZ()+MIN_Z,16); z<=Math.floorDiv(center.getZ()+MAX_Z,16); z++) world.getChunk(x,z);
        }
        // Validate all selected cells before the first edit, including loaded inventories.
        for (BlockPos pos : BlockPos.iterate(center.add(MIN_X,-1,MIN_Z),center.add(MAX_X,CEILING+1,MAX_Z))) {
            if (world.getBlockState(pos).hasBlockEntity() || world.getBlockEntity(pos) != null) {
                throw new IllegalArgumentException("Arena construction would replace a block entity at " + pos.toShortString());
            }
        }
    }

    private static void goal(ServerWorld world, BlockPos origin, int sign) {
        int x = sign*11, back = sign*12;
        // Inner post faces are centerZ±1.5. Top slabs occupy y1.5..2, so the
        // actual open mouth is precisely 3m wide and 1.5m high.
        for (int z : new int[]{-2,2}) for (int y=0; y<=1; y++) set(world,origin,x,y,z,POST);
        for (int z=-1; z<=1; z++) set(world,origin,x,1,z,TOP_BAR);
        for (int z=-2; z<=2; z++) for (int y=0; y<=1; y++) {
            BlockState net = Blocks.IRON_BARS.getDefaultState()
                .with(Properties.NORTH,z>-2).with(Properties.SOUTH,z<2)
                .with(Properties.WEST,sign>0 && Math.abs(z)==2)
                .with(Properties.EAST,sign<0 && Math.abs(z)==2);
            set(world,origin,back,y,z,net);
        }
    }

    private static void buildStands(ServerWorld world, BlockPos origin) {
        for (int sign : new int[]{-1,1}) {
            Direction facing = sign < 0 ? Direction.SOUTH : Direction.NORTH;
            for (int row=0; row<7; row++) {
                int z = sign*(11+row);
                for (int x=-14; x<=14; x++) {
                    for (int y=0; y<row; y++) set(world,origin,x,y,z,Blocks.LIGHT_GRAY_CONCRETE.getDefaultState());
                    if (Math.abs(x)<=1) set(world,origin,x,row,z,Blocks.SMOOTH_STONE.getDefaultState());
                    else set(world,origin,x,row,z,(row%2==0?Blocks.WARPED_STAIRS:Blocks.PRISMARINE_BRICK_STAIRS).getDefaultState().with(StairsBlock.FACING,facing));
                }
            }
            for (int x=-14; x<=14; x++) set(world,origin,x,1,sign*10,Blocks.IRON_BARS.getDefaultState());
            Direction endFacing = sign < 0 ? Direction.EAST : Direction.WEST;
            for (int row=0; row<5; row++) for (int z=-9; z<=9; z++) {
                int x = sign*(16+row);
                for (int y=0; y<row; y++) set(world,origin,x,y,z,Blocks.LIGHT_GRAY_CONCRETE.getDefaultState());
                set(world,origin,x,row,z,Blocks.WARPED_STAIRS.getDefaultState().with(StairsBlock.FACING,endFacing));
            }
        }
    }

    private static void buildHall(ServerWorld world, BlockPos origin) {
        for (int x=MIN_X; x<=MAX_X; x++) for (int z=MIN_Z; z<=MAX_Z; z++) {
            set(world,origin,x,CEILING,z,Blocks.LIGHT_GRAY_CONCRETE.getDefaultState());
        }
        for (int y=0; y<CEILING; y++) {
            BlockState wall = (y==5 || y==6 ? Blocks.CYAN_CONCRETE : Blocks.BLUE_CONCRETE).getDefaultState();
            for (int x=MIN_X; x<=MAX_X; x++) {
                set(world,origin,x,y,MIN_Z,wall); set(world,origin,x,y,MAX_Z,wall);
            }
            for (int z=MIN_Z; z<=MAX_Z; z++) {
                set(world,origin,MIN_X,y,z,wall); set(world,origin,MAX_X,y,z,wall);
            }
        }
        for (int x=-10; x<=10; x+=5) for (int z=-5; z<=5; z+=5) {
            set(world,origin,x,8,z,Blocks.SEA_LANTERN.getDefaultState());
            for (int y=9; y<CEILING; y++) set(world,origin,x,y,z,Blocks.CHAIN.getDefaultState());
            // Vanilla invisible light has an empty collision shape. Low fill
            // light keeps the real indoor map legible without changing physics.
            set(world,origin,x,2,z,Blocks.LIGHT.getDefaultState().with(LightBlock.LEVEL_15,15));
        }
        // Three-block-high openings keep the ordinary map accessible to players.
        for (int sign : new int[]{-1,1}) for (int z=-1; z<=1; z++) for (int y=0; y<3; y++) {
            set(world,origin,sign*MAX_X,y,z,Blocks.AIR.getDefaultState());
        }
    }

    private static void rectangleOpen(ServerWorld world, BlockPos origin, int end, int inner, int halfWidth) {
        lineX(world,origin,Math.min(end,inner),Math.max(end,inner),-halfWidth);
        lineX(world,origin,Math.min(end,inner),Math.max(end,inner),halfWidth);
        lineZ(world,origin,-halfWidth,halfWidth,inner);
    }
    private static void lineX(ServerWorld world, BlockPos origin, int start, int end, int z) {
        for (int x=start; x<=end; x++) set(world,origin,x,-1,z,LINE);
    }
    private static void lineZ(ServerWorld world, BlockPos origin, int start, int end, int x) {
        for (int z=start; z<=end; z++) set(world,origin,x,-1,z,LINE);
    }
    private static void set(ServerWorld world, BlockPos origin, int x, int y, int z, BlockState state) {
        world.setBlockState(origin.add(x,y,z),state,3);
    }
}
