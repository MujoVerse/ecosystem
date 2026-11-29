package dev.minearena.arena;

import net.minecraft.block.Blocks;
import net.minecraft.block.SlabBlock;
import net.minecraft.block.StairsBlock;
import net.minecraft.block.enums.SlabType;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.state.property.Properties;
import net.minecraft.world.GameRules;

/** Rasterizes logical metre dimensions to ordinary saved vanilla blocks. */
final class CompactFieldScene {
    private CompactFieldScene() {}
    static ArenaLayout build(ServerWorld world,ArenaLayout layout) {
        BlockPos c=layout.center();var d=layout.dimensions();
        int hx=(int)Math.ceil(d.length()/2)+3,hz=(int)Math.ceil(d.width()/2)+5;
        long cells=(2L*hx+1)*(2L*hz+1)*6;
        if(cells>world.getGameRules().getInt(GameRules.COMMAND_MODIFICATION_BLOCK_LIMIT))
            throw new IllegalArgumentException("Field exceeds commandModificationBlockLimit");
        if(c.getY()-1<world.getBottomY()||c.getY()+4>=world.getTopY())throw new IllegalArgumentException("Field exceeds build height");
        for(BlockPos pos:BlockPos.iterate(c.add(-hx,-1,-hz),c.add(hx,4,hz)))
            if(world.getBlockState(pos).hasBlockEntity()||world.getBlockEntity(pos)!=null)
                throw new IllegalArgumentException("Field would replace a block entity at "+pos.toShortString());
        for(int x=-hx;x<=hx;x++)for(int z=-hz;z<=hz;z++) {
            for(int y=0;y<=4;y++)world.setBlockState(c.add(x,y,z),Blocks.AIR.getDefaultState(),3);
            double px=c.getX()+x+.5-layout.centerTop().x,pz=c.getZ()+z+.5-layout.centerTop().z;
            boolean turf=Math.abs(px)<=d.length()/2+2&&Math.abs(pz)<=d.width()/2+2;
            var block=turf?(Math.floorMod(Math.floorDiv(x,2),2)==0?Blocks.GREEN_CONCRETE:Blocks.GREEN_WOOL):Blocks.BLUE_TERRACOTTA;
            boolean inside=Math.abs(px)<=d.length()/2+.5&&Math.abs(pz)<=d.width()/2+.5;
            boolean paint=inside&&(near(Math.abs(px),d.length()/2)||near(Math.abs(pz),d.width()/2)||near(px,0)
                ||near(Math.hypot(px,pz),d.circleRadius()));
            for(int sign:new int[]{-1,1}) {
                double fromEnd=d.length()/2-sign*px;
                paint|=fromEnd>=-.1&&fromEnd<=d.penaltyDepth()+.45&&Math.abs(pz)<=d.penaltyWidth()/2+.45
                    &&(near(fromEnd,d.penaltyDepth())||sideEdge(Math.abs(pz),d.penaltyWidth()/2));
                paint|=fromEnd>=-.1&&fromEnd<=d.goalAreaDepth()+.45&&Math.abs(pz)<=d.goalAreaWidth()/2+.45
                    &&(near(fromEnd,d.goalAreaDepth())||sideEdge(Math.abs(pz),d.goalAreaWidth()/2));
                paint|=near(fromEnd,d.penaltyDistance())&&Math.abs(pz)<.51;
            }
            world.setBlockState(c.add(x,-1,z),(paint?Blocks.WHITE_CONCRETE:block).getDefaultState(),3);
        }
        for(int sign:new int[]{-1,1}) {
            int x=(int)Math.round(sign*d.length()/2),back=x+sign;
            int low=(int)Math.floor(layout.centerTop().z-c.getZ()-d.goalWidth()/2-.2);
            int high=(int)Math.floor(layout.centerTop().z-c.getZ()+d.goalWidth()/2+.2);
            for(int z=low;z<=high;z++) {
                if(z==low||z==high)for(int y=0;y<=1;y++)world.setBlockState(c.add(x,y,z),Blocks.IRON_BARS.getDefaultState().with(sign>0?Properties.EAST:Properties.WEST,true),3);
                else world.setBlockState(c.add(x,1,z),Blocks.QUARTZ_SLAB.getDefaultState().with(SlabBlock.TYPE,SlabType.TOP),3);
                var net=Blocks.IRON_BARS.getDefaultState().with(Properties.NORTH,z>low).with(Properties.SOUTH,z<high)
                    .with(Properties.WEST,sign>0&&(z==low||z==high)).with(Properties.EAST,sign<0&&(z==low||z==high));
                for(int y=0;y<=1;y++)world.setBlockState(c.add(back,y,z),net,3);
            }
            // Three shallow spectator rows, clear of the two-metre runoff.
            for(int row=0;row<3;row++)for(int sx=-hx+1;sx<hx;sx++) {
                int z=sign*((int)Math.ceil(d.width()/2)+3+row);
                for(int y=0;y<row;y++)world.setBlockState(c.add(sx,y,z),Blocks.LIGHT_GRAY_CONCRETE.getDefaultState(),3);
                world.setBlockState(c.add(sx,row,z),Blocks.OAK_STAIRS.getDefaultState().with(StairsBlock.FACING,sign<0?Direction.SOUTH:Direction.NORTH),3);
            }
        }
        return layout;
    }
    private static boolean near(double a,double b){return Math.abs(a-b)<.46;}
    private static boolean sideEdge(double a,double b){return a<=b+.000001&&a>=b-.500001;}
}
