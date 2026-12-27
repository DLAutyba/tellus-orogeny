package dev.tellus.engine;

import static dev.tellus.engine.RiverNodes.*;

import java.util.List;

/** Whether a node has a river, a brook or a dry bed, how brooks begin, and how wide and deep they are. */
final class Streams {
    private final Hydrology hub;
    private final long seed;
    private final Noise courseNoise;

    Streams(Hydrology hub) {
        this.hub = hub;
        this.seed = hub.seed;
        this.courseNoise = hub.courseNoise;
    }

    /** All nodes whose water flows directly into {@code n}. */
    void upstream(long n, List<Long> out) {
        for (int d = 0; d < 8; d++) {
            long m = Drainage.step(n, d);
            if (!hub.drainage.ocean(m) && hub.drainage.next(m) == n) out.add(m);
        }
    }

    // --------------------------------------------------------------- brooks

    /**
     * What runs at a node: WATER, a DRY bed or NOTHING. Once a channel has begun it goes on
     * downstream until it meets a bigger river, a lake or the sea, so the net has no loose ends;
     * where it leaves wet country for a desert its water may sink into the bed. Cached.
     */
    byte stream(long n) {
        Tile t = hub.nodes.tile(n);
        int k = idx(n);
        byte s = t.stream[k];
        if (s == UNKNOWN) {
            s = makeStream(n);
            t.stream[k] = s; // the same value whoever computes it
        }
        return s;
    }

    boolean runs(long n) {
        return stream(n) != NOTHING;
    }

    private byte makeStream(long n) {
        if (hub.drainage.ocean(n)) return NOTHING;
        double a = hub.levels.acc(n);
        if (a >= RIVER_MIN_ACC) return WATER;
        boolean channel = head(n, a * hub.rivers.brooks());
        // (Less than RIVER_MIN_ACC gathers here, so there are few nodes above and this soon ends.)
        for (int d = 0; d < 8 && !channel; d++) {
            long m = Drainage.step(n, d);
            channel = !hub.drainage.ocean(m) && hub.drainage.next(m) == n && runs(m);
        }
        if (!channel) return NOTHING;
        if (hub.drainage.wetLakeAt(n) != null) return WATER;
        double arid = 1 - MathUtil.smoothstep(0.24, 0.42, hub.nodes.moist(n));
        double lasts = RIVER_MIN_ACC * arid * (0.85 + 0.5 * courseNoise.sample(hub.nodes.nodeX(n) / 900 + 71.3, hub.nodes.nodeZ(n) / 900 - 15.8));
        return a < lasts ? DRY : WATER;
    }

    /**
     * Whether a channel begins at a node that gathers discharge a (less than a river's). Real
     * channel heads need less land above them the wetter the climate and the steeper the slope.
     * Ground water comes out at the foot of slopes, bogs and small lakes feed brooks too; water
     * sinks into the rock of plateaus. In dry country rare cloudbursts cut gullies: there the area
     * counts, not the rain of a year.
     */
    private boolean head(long n, double a) {
        long d = hub.drainage.next(n);
        if (d == NONE) return false;
        if (hub.drainage.wetLakeAt(n) != null) return a >= 3;
        double g = hub.drainage.ground(n), x = hub.nodes.nodeX(n), z = hub.nodes.nodeZ(n), rain = hub.nodes.rain(n), wet = hub.levels.wetness(n);
        double slope = Math.max(0, g - (hub.drainage.ocean(d) ? EngineSettings.SEA_LEVEL : hub.drainage.ground(d))) / Math.max(1, Courses.half(x, z, hub.nodes.nodeX(d), hub.nodes.nodeZ(d)));
        // Steeper than this there are only chutes of loose rock; water gathers at their foot.
        if (slope > 0.32) return false;
        double easy = MathUtil.clamp(StrictMath.pow(Math.max(slope, 0.004) / 0.04, -0.33), 0.62, 1.5)
                * (0.75 + 0.6 * Hash.unit(Hash.mix(n ^ seed ^ 0x5B200CL)));
        double need = 6.5 * easy * MathUtil.lerp(wet, 1.5, 0.8) * (1 + 0.6 * hub.nodes.tile(n).plateau[idx(n)]);
        if (wet > 0.2) {
            double above = 0;
            for (int q = 0; q < 8; q++) {
                long m = Drainage.step(n, q);
                if (!hub.drainage.ocean(m) && hub.drainage.next(m) == n) above = Math.max(above, (hub.drainage.ground(m) - g) / Math.max(1, Courses.half(x, z, hub.nodes.nodeX(m), hub.nodes.nodeZ(m))));
            }
            if (above > 0.07 && above > 2.2 * slope) need *= 0.6; // a spring line
            else if (slope < 0.012 && wet > 0.7) need *= 0.7; // a bog
        }
        if (a >= Math.max(2.6, need)) return true;
        double arid = 1 - MathUtil.smoothstep(0.24, 0.40, hub.nodes.moist(n));
        return arid > 0 && slope > 0.008 && a / rain >= MathUtil.lerp(arid, 60, 15) * easy;
    }

    // --------------------------------------------------------------- rivers

    /** Width of a river right at its source. */
    static final double SOURCE_WIDTH = 2.6;

    /** River width in blocks for a discharge. */
    double wide(double acc) {
        double times = hub.rivers.width();
        return times == 1 ? width(acc) : MathUtil.clamp(times * width(acc), 1.7, 300);
    }

    /** River width in blocks for a discharge, before the setting of the world. */
    static double width(double acc) {
        // (A brook is at least so wide that its water never breaks up on a slanting course.)
        return MathUtil.clamp(3 * StrictMath.pow(acc / RIVER_MIN_ACC, 0.48), 1.7, 150);
    }

    /**
     * Width of the channel at a node. A dry stream has a narrow gully where grass holds its banks; in the
     * desert nothing does, and the rare floods leave a broad flat bed.
     */
    double bedWidth(long n, double acc) {
        double w = wide(acc);
        // (Three to five blocks for the small ones: narrower, a brook looks like a ditch, and its water breaks up into single blocks.)
        if (acc >= RIVER_MIN_ACC || stream(n) != DRY) return Math.max(w, 2.6 + 0.48 * w);
        double bare = MathUtil.smoothstep(0.24, 0.06, hub.nodes.moist(n));
        return Math.max(MathUtil.lerp(bare, 2.7, 3.8), MathUtil.lerp(bare, 1.15, 2) * w);
    }

    /** Water depth in the middle of the channel. */
    static double depth(double width) {
        if (width < 5) return MathUtil.lerp(MathUtil.clamp((width - 3.5) / 1.5, 0, 1), 0.35, 1.95); // brooks: a block or two
        return Math.min(9, 1.5 + 0.09 * width);
    }
}
