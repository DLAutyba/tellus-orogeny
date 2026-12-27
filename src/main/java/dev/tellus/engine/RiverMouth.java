package dev.tellus.engine;

import static dev.tellus.engine.RiverNodes.*;

/**
 * Where a river meets the sea. What forms there depends on the place (see
 * docs/HYDROLOGY_GUIDE.md): a delta only where a big, sediment-laden river reaches a shallow,
 * gentle shelf; on open sandy coasts a plain mouth with sand bars; elsewhere an estuary.
 */
final class RiverMouth {
    static final int ESTUARY = 0, DELTA = 1, BARS = 2;
    /** Floats per delta segment: x0 z0 x1 z1 w0 w1 s0 s1 f0 f1 minor. */
    static final int SEG = 11;
    final double x, z, ux, uz, width, reach, funnel;
    /** Distance from the node to the coast along the river. */
    final double coast;
    final int kind;
    /** True: a delta of islands and channels. */
    final boolean delta;
    final double noiseX, noiseZ;
    /** Delta: where the river starts to split (the apex), near the coast. */
    final double apexX, apexZ;
    /** Delta look, from the conditions: width of the levees along channels, how marshy, steepness of the front. */
    final double band, marsh, front;
    /** Delta plain: opening angle of the fan, how much of it is filled (0 for fingers only), gap that leaves a bay. */
    final double fan, plain, bayGap;
    /** 0: a broad fan; 1: long fingers pushing out to sea. */
    final double elong;
    /**
     * Delta channels as segments (SEG floats each): s is the distance from the apex / reach,
     * f how far along its own channel, minor 1 for a small creek.
     */
    final double[] seg;
    /** Sand bars off the mouths: x z radius top (4 each). */
    final double[] bar;
    /** Box around everything the mouth shapes. */
    final double minX, minZ, maxX, maxZ;

    /**
     * @param sed  sediment the river brings (0..1)
     * @param flat how shallow and gentle the sea in front is (0..1)
     * @param wet  how wet the land is (0..1): marshes and ponds
     */
    RiverMouth(double x, double z, double ux, double uz, double width, int kind, double funnel, long hash, double coast,
          double sed, double flat, double wet, double lowBack, double shelfRun) {
        this.coast = coast;
        this.x = x;
        this.z = z;
        this.ux = ux;
        this.uz = uz;
        this.width = width;
        this.kind = kind;
        this.delta = kind == DELTA;
        this.funnel = funnel;
        this.noiseX = (hash & 0xffff) * 0.37;
        this.noiseZ = ((hash >>> 16) & 0xffff) * 0.37;
        double r1 = Hash.unit(Hash.mix(hash + 11)), r2 = Hash.unit(Hash.mix(hash + 12)), r3 = Hash.unit(Hash.mix(hash + 13));
        // A heavy load on a deeper shelf pushes long fingers out to sea; a gentle shelf spreads
        // the sediment into a broad fan.
        double elong = MathUtil.clamp(sed * (1 - 0.7 * flat) + 0.25 * (r1 - 0.5), 0, 1);
        double grow = Math.min(330, (90 + 5 * width) * (0.8 + 0.5 * elong) * (0.85 + 0.3 * r2));
        // Broad fans are mostly plain with bays; long fingers are mostly levees.
        this.band = MathUtil.lerp(elong, 1.0, 0.5) * (0.85 + 0.3 * r3);
        this.elong = elong;
        this.plain = MathUtil.clamp(1.1 - elong, 0, 1);
        this.fan = MathUtil.lerp(elong, 2.3, 0.8) * (0.8 + 0.4 * r2);
        this.bayGap = (12 + 0.1 * Math.min(330, (90 + 5 * width))) * (0.75 + 0.5 * r1);
        this.marsh = MathUtil.lerp(wet, 0.66, 0.44);
        this.front = MathUtil.lerp(flat, 0.16, 0.05);
        // A broad delta starts splitting a little inland: part of its plain is on the old coast.
        double apex = Math.max(20, coast - 15 - (kind == DELTA ? Math.min(lowBack, 0.2 * (1 - elong) * grow) : 0));
        // A delta only builds out as far as the sea stays shallow.
        this.reach = Math.max(70, Math.min(grow, coast - apex + shelfRun));
        apexX = x + ux * apex;
        apexZ = z + uz * apex;
        double w0 = Math.min(width, 70);
        if (kind == ESTUARY) {
            seg = bar = new double[0];
            minX = minZ = maxX = maxZ = 0;
            return;
        }
        double[][] built;
        if (kind == DELTA) {
            int mains = (int) MathUtil.clamp(Math.round(3.5 + 3 * (1 - elong) * (0.5 + 0.5 * flat) + w0 / 25 + r3), 3, 9);
            int creeks = (int) Math.round((8 + 24 * (1 - elong) * (0.4 + 0.6 * flat)) * (0.6 + 0.8 * wet) * (0.7 + 0.6 * r1));
            built = Mouths.deltaFan(apexX, apexZ, ux, uz, w0, reach, fan, mains, creeks, hash);
        } else {
            built = new double[][]{new double[0], Mouths.mouthBars(x + ux * coast, z + uz * coast, ux, uz, w0, flat, hash)};
        }
        seg = built[0];
        bar = built[1];
        double x0 = apexX, x1 = apexX, z0 = apexZ, z1 = apexZ;
        for (int i = 0; i < seg.length; i += SEG) {
            x0 = Math.min(x0, Math.min(seg[i], seg[i + 2]));
            x1 = Math.max(x1, Math.max(seg[i], seg[i + 2]));
            z0 = Math.min(z0, Math.min(seg[i + 1], seg[i + 3]));
            z1 = Math.max(z1, Math.max(seg[i + 1], seg[i + 3]));
        }
        for (int i = 0; i < bar.length; i += 4) {
            x0 = Math.min(x0, bar[i] - bar[i + 2]);
            x1 = Math.max(x1, bar[i] + bar[i + 2]);
            z0 = Math.min(z0, bar[i + 1] - bar[i + 2]);
            z1 = Math.max(z1, bar[i + 1] + bar[i + 2]);
        }
        // Covers the land along the channels and the front sloping down to the sea floor
        // (see deltaGround), plus the bars.
        double pad = kind == DELTA ? Mouths.DELTA_PAD + 1.2 * w0 + 1.6 * band * (6 + 0.12 * reach) + 0.25 * reach + 120 : 12;
        // (Everything stays inside the reach of deltaGround's window, where it fades out.)
        minX = x0 - pad;
        maxX = x1 + pad;
        minZ = z0 - pad;
        maxZ = z1 + pad;
    }
}
