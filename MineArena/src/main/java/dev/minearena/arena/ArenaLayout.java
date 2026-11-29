package dev.minearena.arena;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

/** Arena reference size with a vanilla-block goal opening; markings use one-block resolution. */
public record ArenaLayout(BlockPos center, Dimensions dimensions) {
    public static final double LENGTH = 22, WIDTH = 14;
    public static final double GOAL_WIDTH = 3, GOAL_HEIGHT = 1.5, GOAL_DEPTH = 1, POST_RADIUS = .05;
    public static final double LINE_WIDTH = 1, SOURCE_LINE_WIDTH = .08, CIRCLE_RADIUS = 2;
    public static final double PENALTY_DEPTH = 5, PENALTY_WIDTH = 8;
    public static final double GOAL_AREA_DEPTH = 2, GOAL_AREA_WIDTH = 5, PENALTY_DISTANCE = 3.5;
    public static final double CORNER_RADIUS = .7, RUNOFF = 2, BOARD_HEIGHT = .5;

    public record Dimensions(double length, double width, double goalWidth, double circleRadius,
            double penaltyDepth, double penaltyWidth, double goalAreaDepth, double goalAreaWidth,
            double penaltyDistance) {
        public Dimensions {
            for(double v:new double[]{length,width,goalWidth,circleRadius,penaltyDepth,penaltyWidth,goalAreaDepth,goalAreaWidth,penaltyDistance})
                if(!Double.isFinite(v)||v<=0)throw new IllegalArgumentException("Field dimensions must be positive and finite");
            if(goalWidth>=width||penaltyWidth>width||penaltyDepth>=length/2)
                throw new IllegalArgumentException("Field markings must fit inside the field");
        }
    }
    public static final Dimensions STANDARD=new Dimensions(LENGTH,WIDTH,GOAL_WIDTH,CIRCLE_RADIUS,
        PENALTY_DEPTH,PENALTY_WIDTH,GOAL_AREA_DEPTH,GOAL_AREA_WIDTH,PENALTY_DISTANCE);
    // sim-3v3-simple-framework b67be8d, src/framework/types.py: ADULT_FIELD_DIMENSIONS (MIT).
    public static final Dimensions ADULT=new Dimensions(14,9,2.6,1.5,3,6,1,4,2.1);
    public ArenaLayout(BlockPos center){this(center,STANDARD);}
    public ArenaLayout { center = center.toImmutable(); }
    public double length(){return dimensions.length();}
    public double width(){return dimensions.width();}
    public double goalWidth(){return dimensions.goalWidth();}
    public double penaltyDistance(){return dimensions.penaltyDistance();}
    public net.minecraft.nbt.NbtCompound save(){
        var n=new net.minecraft.nbt.NbtCompound();n.putLong("center",center.asLong());
        double[] values={length(),width(),goalWidth(),dimensions.circleRadius(),dimensions.penaltyDepth(),dimensions.penaltyWidth(),dimensions.goalAreaDepth(),dimensions.goalAreaWidth(),penaltyDistance()};
        for(int i=0;i<values.length;i++)n.putDouble("d"+i,values[i]);return n;
    }
    public static ArenaLayout restore(net.minecraft.nbt.NbtCompound n){
        return new ArenaLayout(BlockPos.fromLong(n.getLong("center")),new Dimensions(n.getDouble("d0"),n.getDouble("d1"),n.getDouble("d2"),n.getDouble("d3"),n.getDouble("d4"),n.getDouble("d5"),n.getDouble("d6"),n.getDouble("d7"),n.getDouble("d8")));
    }

    /** Center is the actual floor top. Positive Minecraft X attacks the opposite goal. */
    public Vec3d centerTop() { return new Vec3d(center.getX()+.5, center.getY(), center.getZ()+(Math.round(width())%2==0?.5:0)); }
    public Vec3d fieldPosition(double x, double z) { return centerTop().add(x, 0, z); }
    public Vec3d corner() { return fieldPosition(-length() / 2, -width() / 2); }
    public Vec3d ballCenter(double radius) { return centerTop().add(0, radius, 0); }
    public Vec3d opponentGoal() { return fieldPosition(length() / 2, 0); }
    public double opponentGoalLineX() { return centerTop().x + length() / 2; }
}
