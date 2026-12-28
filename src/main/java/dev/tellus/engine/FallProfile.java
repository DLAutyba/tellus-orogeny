package dev.tellus.engine;

import static dev.tellus.engine.RiverNodes.*;

/**
 * How the water surface falls from one node to the next. Most of the way it slopes evenly
 * (in Minecraft: one-block steps, which flow as small rapids). Some links put most of their
 * drop into waterfalls instead: one fall, or several tiers with pools between them. On a wide
 * river the middle of the lip recedes upstream, so the fall is a horseshoe.
 */
final class FallProfile {
    private static final double[] NO_FALLS = new double[0];
    /** Upstream node of the link (two threads may build equal profiles: compare this). */
    final long node;
    /** Surface at the upstream node, drop spread evenly, link length in blocks, whole drop. */
    final double top, lin, len, drop;
    /** Falls: position along the link (0..1), height, pool depth and pool length. */
    final double[] at, height, poolDepth, poolLen;
    /** How far the middle of the lip recedes, within this half width of the channel. */
    final double horseshoe, horseHalf;
    /** Without falls: the surface at evenly spaced points of the link, or null for an even slope. */
    final double[] levels;
    /** How the water falls: in one sheet, over a ledge or two, or down one smooth uneven slope; over how many blocks above each lip. */
    static final int PLUNGE = 0, STAIR = 1, SLOPE = 2;
    final int kind;
    final double[] run;
    private final double[][] ledges;
    final long salt;

    /** A link whose water follows its ground: level reaches and rapids. */
    FallProfile(long node, double len, double[] levels) {
        this.node = node;
        this.top = levels[0];
        this.len = Math.max(1, len);
        this.at = this.height = this.poolDepth = this.poolLen = NO_FALLS;
        this.lin = this.drop = levels[0] - levels[levels.length - 1];
        this.horseshoe = this.horseHalf = 0;
        this.levels = levels;
        this.kind = PLUNGE;
        this.run = NO_FALLS;
        this.ledges = null;
        this.salt = 0;
    }

    FallProfile(long node, double top, double drop, double len) {
        this(node, top, drop, len, NO_FALLS, NO_FALLS, 0, 0, PLUNGE, NO_FALLS, 0);
    }

    FallProfile(long node, double top, double drop, double len, double[] at, double[] height, double width, double horseshoe, int kind, double[] run, long salt) {
        this.node = node;
        this.kind = kind;
        this.run = run;
        this.ledges = new double[at.length][];
        // (A sheet of water is preceded by a sill or two, where the river gathers speed.)
        for (int i = 0; i < at.length; i++) {
            ledges[i] = kind == PLUNGE && height[i] >= HIGH && run[i] >= OUT ? sheets(height[i], run[i], salt + 100 * i) : kind == STAIR ? ledges(height[i], salt + 100 * i) : kind == SLOPE && run[i] >= 2 ? broken(height[i], run[i], salt + 100 * i) : height[i] < 9 ? new double[]{0, 1 / height[i]}
                    : new double[]{0, 1 / height[i], 0.3 + 0.4 * Hash.unit(Hash.mix(salt + 100 * i)), 2 / height[i]};
        }
        this.salt = salt;
        this.top = top;
        this.len = Math.max(1, len);
        this.at = at;
        this.height = height;
        double falls = 0;
        this.poolDepth = new double[at.length];
        this.poolLen = new double[at.length];
        for (int i = 0; i < at.length; i++) {
            falls += height[i];
            poolDepth[i] = Math.min(Math.min(9, 1.5 + 0.3 * height[i]), 1.5 + 0.8 * width);
            poolLen[i] = Math.max(4, 0.5 * width + 3 + 0.12 * height[i]);
        }
        this.lin = drop - falls;
        this.drop = drop;
        this.horseshoe = horseshoe;
        this.horseHalf = width * 0.5;
        this.levels = null;
    }

    /** From this height on a sheet of water may strike ledges on its way, which stand out so many blocks in all. */
    static final double HIGH = 24, OUT = 3;

    /** The same as {@link #ledges} for a high fall: one ledge about two fifths up, and one a dozen blocks above the pool, each hardly deeper than a block. */
    private static double[] sheets(double height, double run, long s) {
        double upper = 0.54 + 0.12 * Hash.unit(Hash.mix(s + 81)), lower = Math.max(upper + 0.13, 1 - (7 + 6 * Hash.unit(Hash.mix(s + 82))) / height), from = 1 - OUT / run;
        // (Where the river has room it comes to the lip over a sill or two.)
        return from < 0.3 ? new double[]{from, upper, 1 - 0.5 * OUT / run, lower} : new double[]{0, 1 / height, 0.5 * from, 2 / height, from, upper, 1 - 0.5 * OUT / run, lower};
    }

    /** Smooth noise, -1..1. */
    private static double wave(double x, double y, long s) {
        double ix = Math.floor(x), iy = Math.floor(y), fx = MathUtil.smoothstep(0, 1, x - ix), fy = MathUtil.smoothstep(0, 1, y - iy);
        long a = s + 7919 * (long) ix + 104729 * (long) iy;
        return 2 * MathUtil.lerp(fy, MathUtil.lerp(fx, Hash.unit(Hash.mix(a)), Hash.unit(Hash.mix(a + 7919))),
                MathUtil.lerp(fx, Hash.unit(Hash.mix(a + 104729)), Hash.unit(Hash.mix(a + 104729 + 7919)))) - 1;
    }

    /** Share of fall i that lies behind the water this many blocks past its lip. */
    private double fallen(int i, double past, double u) {
        if (past >= 0) return 1;
        double r = run[i];
        if (past <= -r) return 0;
        if (smooth(i)) {
            // (The noise moves the water along the river only, and less than the river goes on: so it never climbs on its way down.)
            double f = 1 + past / r;
            // (Steep ones get less of it: there it tore the water into columns.)
            f = MathUtil.clamp(f + 4 * Math.min(1, r / height[i]) * f * (1 - f) * wave(u / 9, past / 8, salt + 31 * i) / r, 0, 1);
            // (And the rock under it is a little rough, by less than a block on a low fall; the water lies on it and shows that. A twentieth of the height could not be seen.)
            f = MathUtil.clamp(f + ROUGH * 4 * f * (1 - f) * MathUtil.clamp(2 * wave(u / 3.2, past / 12, salt + 31 * i + 13), -1, 1), 0, 1);
            return MathUtil.lerp(0.5, f, f * f * (3 - 2 * f));
        }
        double[] l = ledges[i];
        if (kind == SLOPE && r >= 2) return mixed(l, past, r, u, salt + 31 * i);
        double f = 1 + past / r, done = 0;
        for (int j = 0; j < l.length && f >= l[j]; j += 2) done = l[j + 1];
        return done;
    }

    private static final double ROUGH = 0.085;

    /** Whether a fall runs down one smooth slope: only a low one that is at least as long as it is high. (Steeper, its water was a heap of cubes.) */
    private boolean smooth(int i) {
        return kind == SLOPE && run[i] >= 3 && run[i] >= 0.75 * height[i];
    }

    /**
     * A steep fall is part sheet, part water tumbling over broken rock: pairs of how far along the run and what share has fallen by
     * then, two at the same place are a sheer drop. The tumbling part lies in the middle, at the foot or at the lip; some falls have only a ledge.
     */
    private static double[] broken(double height, double run, long s) {
        double a = Hash.unit(Hash.mix(s + 61)), b = Hash.unit(Hash.mix(s + 62)), form = Hash.unit(Hash.mix(s + 63));
        double rough = form > 0.85 ? 0 : Math.min(0.42, 0.7 * run / height);
        if (height >= 16) {
            double one = 0.18 + 0.17 * a, then = 0.35 + 0.3 * b, half = one + rough * then;
            double two = form < 0.4 ? 1 - rough * (1 - then) : half + 0.2 + 0.1 * a;
            return new double[]{0, 0, 0, one, then, half, then, two, 1, two + rough * (1 - then), 1, 1};
        }
        double first = form < 0.4 || form > 0.85 ? 0.28 + 0.27 * a : form < 0.68 ? 1 - rough : 0;
        return new double[]{0, 0, 0, first, 1, first + rough, 1, 1};
    }

    /** The share that has fallen of such a fall. (Its drops are not ruled straight across, and the tumbling water is a little uneven, by broad waves: small ones made single columns stand out.) */
    private static double mixed(double[] l, double past, double r, double u, long s) {
        double f = 1 + (past - 0.6 * (1 + wave(u / 7, 0.5, s))) / r, done = 0;
        for (int j = 0; j + 1 < l.length && f >= l[j]; j += 2) {
            done = l[j + 1];
            if (j + 3 >= l.length || l[j + 2] <= l[j] || f >= l[j + 2]) continue;
            double long_ = (l[j + 2] - l[j]) * r, g = (f - l[j]) * r / long_;
            // (As on a smooth slope the noise only moves the water along the river, by less than the river goes on.)
            g = MathUtil.clamp(g + Math.min(1.6, 0.4 * long_) * g * (1 - g) * wave(u / 8, past / 6, s + 7) / long_, 0, 1);
            return MathUtil.lerp(g, l[j + 1], l[j + 3]);
        }
        return done;
    }

    /**
     * Ledges of unequal height and depth: where each begins (0..1 along the run) and what share has fallen by then.
     * (Few: a ledge for every four blocks was a flight of stairs. The rest falls sheer past the lip.)
     */
    private static double[] ledges(double height, long s) {
        int n = height < 9 ? 1 : height < 22 ? 2 : 3;
        double[] l = new double[2 * n];
        double all = 0, wide = 0;
        for (int j = 0; j < n; j++) {
            l[2 * j] = wide;
            wide += 0.4 + 1.2 * Hash.unit(Hash.mix(s + 60 + j));
            l[2 * j + 1] = all += 0.35 + 1.3 * Hash.unit(Hash.mix(s + 40 + j));
        }
        all /= 0.3 + 0.15 * Hash.unit(Hash.mix(s + 90)); // what the ledges take of the whole height
        for (int j = 0; j < n; j++) {
            l[2 * j] /= wide;
            l[2 * j + 1] /= all;
        }
        return l;
    }

    /**
     * The level of the land beside the falls, side blocks from the water: each comes down over a stretch as
     * long as it is high. Beside a high fall the sides are wider too, a ravine instead of a slit, with buttresses that
     * stand out and clefts between them (0..1). (Its ledges are the layers of the rock: see {@link Hydrology#byFall}.)
     */
    double eased(double tau, double beyond, double side, double crag, double cleft, double[] turn, double u) {
        // (Next to a fall the river may follow its ground: there is nothing to ease.)
        if (levels != null) return surface(tau, 0, false, Math.max(0, -beyond));
        double s = top - lin * MathUtil.clamp(tau, 0, 1);
        for (int i = 0; i < at.length; i++) {
            // (Beside a slope the banks come down along with the water: beginning at the foot, they made a slot of it.)
            double early = kind == SLOPE ? run[i] : 0;
            double past = (tau - at[i]) * len + beyond + turn[i] * u + early;
            double soft = MathUtil.smoothstep(0.6, (4.5 + 3 * crag + 0.5 * Math.max(0, height[i] - 7)) * (0.55 + 0.9 * cleft), side);
            double over = Math.max(2.5 + (2 + 0.2 * height[i]) * (0.4 + crag), soft * Math.min((1.15 * height[i] + 5) * (0.7 + 0.6 * cleft), (1 - at[i]) * len + 38));
            over = Math.max(over, early + 2.5);
            s -= height[i] * shelves(MathUtil.clamp(past / over, 0, 1), height[i], crag);
        }
        return s;
    }

    /**
     * The way down a high cliff, 0..1: in faces of six blocks or so with a shelf between each two, every block of rock
     * with edges of its own. (Going down evenly each column had a height of its own, and the wall was a row of pipes.)
     */
    private static double shelves(double down, double height, double crag) {
        if (height < 6) return down;
        int n = Math.max(2, (int) Math.round(height / 6.5));
        double v = down * n + 0.9 * crag, shelf = Math.floor(v);
        return MathUtil.lerp(0.18 * (1 - Math.abs(2 * down - 1)), Math.min(1, shelf / n), down);
    }

    /** Half width of the water at tau: an uneven basin under each fall. */
    double basin(double tau, double half, double rough) {
        double more = 0;
        for (int i = 0; i < at.length; i++) {
            double past = (MathUtil.clamp(tau, 0, 1) - at[i]) * len - 2.5, l = 6 + 0.25 * Math.min(24, height[i]) + 1.2 * half;
            // (Closed again before the next lip: over the edge of a whole pool the water came down as a box.)
            if (i + 1 < at.length) l = Math.min(l, (at[i + 1] - at[i]) * len - 5 - (kind == SLOPE ? run[i + 1] : 0));
            if (past <= 0 || past >= l) continue;
            double r = 2 * past / l - 1;
            // (Narrow right under the fall, where the rock beside it comes down to the water, and widest further on.)
            // (Its edge runs along whole blocks of rock: along a smooth line the high rock over it was one flat wall.)
            // (A bowl the falling water has worn, broader than itself: as wide as the river it looked like a slot.)
            more = Math.max(more, Math.min(5.5, 0.9 + 0.13 * height[i] + 0.22 * half) * (0.55 + 0.9 * rough) * Math.sqrt(1 - r * r) * MathUtil.smoothstep(-0.12, 0.3, past / l));
        }
        return half + more;
    }

    /** Surface at tau (0..1), d blocks from the middle; lag looks that many blocks upstream. */
    double surface(double tau, double d, boolean channel, double lag) {
        return surface(tau, d, channel, lag, 0, null, 0);
    }

    double surface(double tau, double d, boolean channel, double lag, double back, double[] turn, double u) {
        tau = MathUtil.clamp(tau - lag / len, 0, 1);
        if (levels != null) {
            double f = tau * (levels.length - 1);
            int i = Math.min(levels.length - 2, (int) f);
            return MathUtil.lerp(f - i, levels[i], levels[i + 1]);
        }
        double s = top - lin * (at.length == 0 && lin > 2 ? uneven(tau) : tau);
        double shift = channel ? recede(d) + back : 0;
        for (int i = 0; i < at.length; i++) {
            double past = (tau - at[i]) * len + shift + (turn == null ? 0 : turn[i] * u); // blocks past the lip
            s -= height[i] * fallen(i, past, u);
        }
        return s;
    }

    /** The way down in reaches of unequal slope: the steps of a brook lie three to eight blocks apart and not all the same. */
    private double uneven(double tau) {
        double l = tau * len / 9;
        int i = (int) l, last = (int) (len / 9);
        long s = Hash.mix(Double.doubleToLongBits(top) ^ Double.doubleToLongBits(len));
        double a = i == 0 || i >= last ? 0 : Hash.unit(Hash.mix(s + i)) - 0.5, b = i + 1 >= last ? 0 : Hash.unit(Hash.mix(s + i + 1)) - 0.5;
        return tau + 5 * MathUtil.lerp(l - i, a, b) / len;
    }

    double even(double tau) {
        return top - drop * MathUtil.clamp(tau, 0, 1);
    }

    double pool(double tau, double d, double[] turn, double u) {
        double extra = 0, shift = recede(d);
        for (int i = 0; i < at.length; i++) {
            double past = (MathUtil.clamp(tau, 0, 1) - at[i]) * len + shift + turn[i] * u;
            if (past <= 0 || past >= poolLen[i]) continue;
            double r = past / poolLen[i];
            extra += poolDepth[i] * (1 - r * r) * (1 - r * r);
        }
        return extra;
    }

    int falls() {
        return at.length;
    }

    /**
     * The same way down, but ending at another level: a tributary meets its river at the
     * height the river has there, not at the height of the river's next node, and is down
     * at it room blocks before its own end (it must not run along the river's bank high above).
     */
    FallProfile endingAt(double level, double room) {
        double end = Math.min(level, top), was = top - surface(1, 0, false, 0), now = top - end;
        if (now < 0.05 && was < 0.05) return this;
        double part = 1 - Math.min(0.4, room / len); // of the link, before it is down
        if (was > 0.5) {
            double s = now / was;
            if (levels == null) {
                double[] hs = new double[height.length];
                for (int i = 0; i < hs.length; i++) hs[i] = height[i] * s;
                return new FallProfile(node, top, drop * s, len, at, hs, 2 * horseHalf, horseshoe, kind, run, salt);
            }
            double[] l = new double[33];
            for (int i = 0; i <= 32; i++) l[i] = top - (top - surface(i / 32.0 / part, 0, false, 0)) * s;
            return new FallProfile(node, len, l);
        }
        // It was level: it comes down in rapids over its last part.
        double[] l = new double[33];
        double from = Math.max(0, part - Math.max(24, 6 * now) / len);
        for (int i = 0; i <= 32; i++) l[i] = top - now * MathUtil.smoothstep(from, part, i / 32.0);
        return new FallProfile(node, len, l);
    }

    /**
     * The same way down, but its first part runs over the ground there: want[i] is the level the
     * land asks for at point i of 32, or NaN. The water never climbs, and joins the old way by the last of them.
     */
    FallProfile along(double[] want) {
        int last = 0;
        while (last < 32 && !Double.isNaN(want[last])) last++;
        double[] l = new double[33];
        double least = surface(last / 32.0, 0, false, 0), before = Double.MAX_VALUE;
        for (int i = 0; i <= 32; i++) {
            l[i] = surface(i / 32.0, 0, false, 0);
            if (i >= last) continue;
            l[i] = MathUtil.lerp(MathUtil.smoothstep(0.35 * last, last, i), want[i], l[i]);
            before = l[i] = Math.max(least, Math.min(before, l[i]));
        }
        return new FallProfile(node, len, l);
    }

    private double recede(double d) {
        if (horseshoe == 0 || d >= horseHalf) return 0;
        double r = d / horseHalf;
        return horseshoe * (1 - r * r);
    }
}
