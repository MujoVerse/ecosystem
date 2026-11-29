package dev.minearena.football;

import net.minecraft.nbt.NbtCompound;

/** Measures one continuous, nearby, repeatedly touched ball advance; a long kick and chase is not dribbling. */
public final class DribbleEvidence {
    public static final double REQUIRED_ADVANCE = 3.0;
    public static final int REQUIRED_CONTACT_EPISODES = 3;
    public static final double CONTACT_EPISODE_GAP = .10;
    private final double maximumDistance, maximumSpeed, maximumContactGap;
    private double startX = Double.NaN, lastTime = -1, lastContact = -1;
    private double bestAdvance, bestQualifiedAdvance, maximumObservedGap;
    private int segmentEpisodes, bestSegmentEpisodes, totalEpisodes, brokenSegments;
    private boolean qualified;

    public DribbleEvidence(double maximumDistance, double maximumSpeed, double maximumContactGap) {
        this.maximumDistance = maximumDistance;
        this.maximumSpeed = maximumSpeed;
        this.maximumContactGap = maximumContactGap;
    }

    public void sample(double time, double ballX, double robotBallDistance, double ballSpeed, double contactTime) {
        boolean contactAdvanced = contactTime >= 0 && contactTime > lastContact + 1e-9;
        boolean newEpisode = contactAdvanced && (lastContact < 0 || contactTime - lastContact > CONTACT_EPISODE_GAP);
        if (contactAdvanced) lastContact = contactTime;
        if (newEpisode) totalEpisodes++;
        double gap = lastContact < 0 ? Double.POSITIVE_INFINITY : time - lastContact;
        boolean nearby = robotBallDistance <= maximumDistance && ballSpeed <= maximumSpeed;
        boolean continuous = lastTime < 0 || time - lastTime <= .01;
        boolean controlled = nearby && continuous && gap >= -1e-6 && gap <= maximumContactGap;
        lastTime = time;
        if (!controlled) {
            if (!Double.isNaN(startX)) brokenSegments++;
            startX = Double.NaN;
            segmentEpisodes = 0;
            return;
        }
        if (Double.isNaN(startX)) {
            startX = ballX;
            segmentEpisodes = contactAdvanced ? 1 : 0;
        } else if (newEpisode) segmentEpisodes++;
        maximumObservedGap = Math.max(maximumObservedGap, gap);
        double advance = Math.max(0, ballX - startX);
        bestAdvance = Math.max(bestAdvance, advance);
        bestSegmentEpisodes = Math.max(bestSegmentEpisodes, segmentEpisodes);
        if (segmentEpisodes >= REQUIRED_CONTACT_EPISODES) {
            bestQualifiedAdvance = Math.max(bestQualifiedAdvance, advance);
            qualified |= advance >= REQUIRED_ADVANCE;
        }
    }

    public boolean qualified() { return qualified; }
    public double bestAdvance() { return bestAdvance; }
    public double bestQualifiedAdvance() { return bestQualifiedAdvance; }
    public int contactEpisodes() { return totalEpisodes; }
    public int bestSegmentEpisodes() { return bestSegmentEpisodes; }
    public int brokenSegments() { return brokenSegments; }
    public double maximumObservedGap() { return maximumObservedGap; }

    public NbtCompound save() {
        NbtCompound n = new NbtCompound();
        n.putDouble("maximumDistance",maximumDistance); n.putDouble("maximumSpeed",maximumSpeed);
        n.putDouble("maximumContactGap",maximumContactGap); n.putBoolean("activeSegment",!Double.isNaN(startX));
        if(!Double.isNaN(startX))n.putDouble("startX",startX);
        n.putDouble("lastTime",lastTime); n.putDouble("lastContact",lastContact);
        n.putDouble("bestAdvance",bestAdvance); n.putDouble("bestQualifiedAdvance",bestQualifiedAdvance);
        n.putDouble("maximumObservedGap",maximumObservedGap); n.putInt("segmentEpisodes",segmentEpisodes);
        n.putInt("bestSegmentEpisodes",bestSegmentEpisodes); n.putInt("totalEpisodes",totalEpisodes);
        n.putInt("brokenSegments",brokenSegments); n.putBoolean("qualified",qualified);
        return n;
    }

    public static DribbleEvidence restore(NbtCompound n) {
        DribbleEvidence e = new DribbleEvidence(n.getDouble("maximumDistance"),n.getDouble("maximumSpeed"),n.getDouble("maximumContactGap"));
        e.startX=n.getBoolean("activeSegment")?n.getDouble("startX"):Double.NaN; e.lastTime=n.getDouble("lastTime"); e.lastContact=n.getDouble("lastContact");
        e.bestAdvance=n.getDouble("bestAdvance"); e.bestQualifiedAdvance=n.getDouble("bestQualifiedAdvance");
        e.maximumObservedGap=n.getDouble("maximumObservedGap"); e.segmentEpisodes=n.getInt("segmentEpisodes");
        e.bestSegmentEpisodes=n.getInt("bestSegmentEpisodes"); e.totalEpisodes=n.getInt("totalEpisodes");
        e.brokenSegments=n.getInt("brokenSegments"); e.qualified=n.getBoolean("qualified");
        return e;
    }
}
