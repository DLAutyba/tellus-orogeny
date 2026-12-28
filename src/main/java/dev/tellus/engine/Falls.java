package dev.tellus.engine;

import static dev.tellus.engine.RiverNodes.*;

import java.util.Arrays;
import java.util.List;

/** Waterfalls and rapids: where a river falls, in how many steps, and the rock around them. */
final class Falls {
    private final Hydrology hub;
    private final TerrainEngine engine;
    private final long seed;
    private final Noise bedNoise;

    Falls(Hydrology hub) {
        this.hub = hub;
        this.engine = hub.engine;
        this.seed = hub.seed;
        this.bedNoise = hub.bedNoise;
    }

    /** Profile of the link from n to its downstream node. Cached. */
    FallProfile profile(long n) {
        Tile t = hub.nodes.tile(n);
        int k = idx(n);
        FallProfile p = t.profile[k];
        if (p == null) {
            p = makeProfile(n);
            t.profile[k] = p; // final fields: safe to publish without a barrier
        }
        return p;
    }

    private static final FallProfile NO_FALL = new FallProfile(NONE, 0, 0, 1);

    private FallProfile makeProfile(long n) {
        FallProfile fall = fall(n);
        if (fall != null) return fall;
        long down = hub.drainage.next(n);
        double sN = hub.levels.surf(n);
        boolean intoSea = hub.drainage.ocean(down);
        double sD = intoSea ? EngineSettings.SEA_LEVEL - 1 : hub.levels.surf(down);
        double dx = hub.nodes.nodeX(down) - hub.nodes.nodeX(n), dz = hub.nodes.nodeZ(down) - hub.nodes.nodeZ(n), len = Math.sqrt(dx * dx + dz * dz);
        double drop = Math.max(0, sN - sD);
        return drop < 0.01 || intoSea ? new FallProfile(n, sN, drop, len) : rapids(n, down, sN, sD, len);
    }

    /** The link from n as a waterfall, or null when it has none. Cached. */
    FallProfile fall(long n) {
        Tile t = hub.nodes.tile(n);
        int k = idx(n);
        FallProfile p = t.fall[k];
        if (p == null) {
            p = makeFall(n);
            t.fall[k] = p; // final fields: safe to publish without a barrier
        }
        return p == NO_FALL ? null : p;
    }

    private FallProfile makeFall(long n) {
        long down = hub.drainage.next(n);
        if (down == NONE) return NO_FALL;
        double sN = hub.levels.surf(n);
        boolean intoSea = hub.drainage.ocean(down);
        double sD = intoSea ? EngineSettings.SEA_LEVEL - 1 : hub.levels.surf(down);
        double nx = hub.nodes.nodeX(n), nz = hub.nodes.nodeZ(n), dx = hub.nodes.nodeX(down) - nx, dz = hub.nodes.nodeZ(down) - nz;
        double len = Math.sqrt(dx * dx + dz * dz);
        double drop = Math.max(0, sN - sD);
        // (The gullies of dry country come down in steps, without cliffs.)
        // (None into the sea, but over the walls of a fjord: there a side valley ends high above the water.)
        boolean fjord = intoSea && drop > 14 && hub.nodes.fjord(down);
        if (drop < 5 || intoSea && !fjord || hub.streams.stream(n) == DRY || hub.drainage.wetLakeAt(n) != null || hub.drainage.wetLakeAt(down) != null) return NO_FALL;

        long hash = Hash.mix(n ^ seed ^ 0x5EEDFA11L);
        double r1 = Hash.unit(hash), r2 = Hash.unit(Hash.mix(hash + 1)), r3 = Hash.unit(Hash.mix(hash + 2));
        double r4 = Hash.unit(Hash.mix(hash + 3)), r5 = Hash.unit(Hash.mix(hash + 4));
        double a = hub.levels.acc(n), w = hub.streams.wide(a);
        double plat = hub.nodes.tile(n).plateau[idx(n)];
        // Most steep links stay rapids; the bigger the drop, the likelier a fall. Plateau edges
        // (resistant caprock) and big rivers fall more often.
        // Where ice lay the side valleys hang above the main one.
        boolean trib = !fjord && !hub.courses.isMainUpstream(n, down, a);
        double chance = 0.14 + 0.6 * MathUtil.clamp((drop - 6) / 40, 0, 1) + 0.3 * plat + 0.1 * MathUtil.clamp((w - 8) / 40, 0, 1)
                + (trib ? 0.3 : 0.12) * hub.nodes.wise(n).ice[idx(n)];
        if (w < 3) chance *= 0.6; // brooks mostly tumble down over stones
        if (fjord) chance = 1.5;
        chance *= hub.rivers.falls();
        if (r1 >= 1.5 * chance || Boolean.getBoolean("tellus.noFalls")) return NO_FALL;

        // The ground along the link, lowest of the middle line and both banks. Water above a fall
        // keeps its level longer, so a fall only goes where the ground holds that water.
        double lEff = len, nearM = 0, steepM = 1;
        if (trib) {
            // A tributary of a deeper valley (a hanging valley) also has to stay above the main
            // valley's wall, so it falls where it reaches that wall.
            long after = hub.drainage.next(down);
            double mx = 0, mz = 0;
            if (after != NONE) {
                mx = hub.nodes.nodeX(after) - hub.nodes.nodeX(down);
                mz = hub.nodes.nodeZ(after) - hub.nodes.nodeZ(down);
            }
            double ml = Math.sqrt(mx * mx + mz * mz);
            double sin = ml == 0 ? 1 : Math.abs(dx * mz - dz * mx) / (len * ml);
            lEff = len * Math.max(0.35, sin);
            double wM = hub.streams.wide(hub.levels.acc(down));
            steepM = hub.nodes.steep(down);
            nearM = wM * 0.5 + MathUtil.clamp(wM * 0.6, 2, 70) / (1 + 2 * steepM) + 4;
        }
        final int samples = 24;
        double[] allowed = new double[samples + 1], land = new double[samples + 1];
        double ux = dx / len, uz = dz / len, side = w * 0.5 + 4;
        TerrainEngine.Column c = new TerrainEngine.Column();
        for (int j = 0; j <= samples; j++) {
            double tau = j / (double) samples;
            double px = nx + dx * tau, pz = nz + dz * tau;
            // The banks must hold the water (the channel itself is cut or filled to its bed).
            double ground = Math.min(groundAt(px - uz * side, pz + ux * side, c), groundAt(px + uz * side, pz - ux * side, c));
            if (trib) ground = Math.min(ground, sD + 1 + Math.max(0, (1 - tau) * lEff - nearM) * steepM);
            land[j] = ground;
            // At most a low natural levee above the banks, or no higher than the even slope.
            allowed[j] = Math.max(ground + 1, sN - drop * tau);
        }

        // The place decides with chance: a sudden step of the land makes a fall likely, an even slope rapids.
        // Mountains have more of them than lowlands, wet country more than dry.
        double step = 0;
        for (int j = 3; j <= samples; j++) step = Math.max(step, land[j - 3] - land[j]);
        engine.climate().sample(nx, nz, c);
        double place = 0.45 + 0.85 * MathUtil.clamp(step / Math.max(5, 0.6 * drop), 0, 1) + 0.25 * MathUtil.smoothstep(0.3, 1, hub.nodes.steep(n))
                - 0.2 * MathUtil.smoothstep(40, 5, sN - EngineSettings.SEA_LEVEL) + 0.4 * (MathUtil.clamp(c.humidity, 0.1, 0.8) - 0.45);
        if (r1 >= chance * Math.min(1.5, place)) return NO_FALL;

        int tiers = w < 14 && drop * 0.75 >= 24 && r3 < 0.45 ? 2 + (int) (r4 * 3) : 1;
        double[] at = placeFalls(tiers, drop, sN, len, trib, steepM, r2, r5, allowed, samples);
        if (at == null && tiers > 1) at = placeFalls(1, drop, sN, len, trib, steepM, r2, r5, allowed, samples);
        if (at == null) return NO_FALL;
        double[] height = new double[at.length];
        double each = lastFallHeight(at.length, drop, sN, len, trib, steepM, r5, allowed, samples), times = hub.rivers.fallHeight();
        java.util.Arrays.fill(height, each);
        if (times != 1) {
            double[] other = height.clone();
            java.util.Arrays.fill(other, Math.min(times * each, 0.97 * drop / at.length));
            // (Only as far as the ground holds the water then.)
            if (other[0] >= 4 && holds(sN, drop - other[0] * at.length, at, other, allowed, samples)) height = other;
        }
        return shaped(n, sN, drop, len, w, MathUtil.clamp(Math.max(plat, step / height[0] - 0.2), 0, 1), at, height, allowed, hash);
    }

    /**
     * What kind of waterfall it is, by chance: one sheet of water, ledges or a slope of rock. Over a cliff
     * (cliff: 0..1) and in a wide river it is one fall; down a mere slope the river comes in a chain of small
     * unequal ones, so that no wall has to be cut for it. The water is never higher than the ground holds.
     */
    private FallProfile shaped(long n, double top, double drop, double len, double w, double cliff, double[] at, double[] height, double[] allowed, long hash) {
        double r6 = Hash.unit(Hash.mix(hash + 5)), r7 = Hash.unit(Hash.mix(hash + 6)), r8 = Hash.unit(Hash.mix(hash + 7));
        int had = at.length, m = had;
        double all = 0;
        for (double v : height) all += v;
        boolean wide = w >= 14, sheer = cliff > 0.7;
        if (had == 1 && !wide) {
            if (!sheer) m = (int) MathUtil.clamp(Math.ceil(all / ((10 + 5 * r7) * hub.rivers.fallHeight())), 1, 4); // (up to nine of them were a ladder)
            else if (all >= 14 && r6 < 0.5) m = 2 + (int) (r7 * Math.min(3, all / 9));
        }
        if (had > 1) {
            double[] hs = unequal(m, all, hash);
            java.util.Arrays.sort(hs);
            for (int i = 0; i < m; i++) height[i] = hs[m - 1 - i];
        }
        // A chain of falls lies above the lip that was found, or as little below it as the land allows; where
        // there is no room for it, a shorter one.
        for (; had == 1 && m > 1 && at.length == 1; m--) {
            double[] hs = unequal(m, all, hash), as = new double[m];
            double needs = 0;
            for (int i = 1; i < m; i++) needs += 4 + 0.5 * w + (sheer ? 0.35 : 0.9) * hs[i] + 7 * Hash.unit(Hash.mix(hash + 30 + i));
            for (int go = 0; go < 10 && at.length == 1; go++) {
                double fit = go < 5 ? 1 : 0.7;
                as[m - 1] = at[0] + go % 5 * 0.25 * fit * needs / len;
                for (int i = m - 1; i > 0; i--) as[i - 1] = as[i] - fit * (4 + 0.5 * w + (sheer ? 0.35 : 0.9) * hs[i] + 7 * Hash.unit(Hash.mix(hash + 30 + i))) / len;
                if (as[0] * len < 6 || (1 - as[m - 1]) * len < 14 || !holds(top, drop - all, as, hs, allowed, allowed.length - 1)) continue;
                at = as;
                height = hs;
            }
        }
        double tall = 0;
        for (double v : height) tall = Math.max(tall, v);
        // A sheet of water suits wide rivers and cliffs.
        double sheet = MathUtil.clamp(0.35 + 0.35 * cliff + 0.35 * MathUtil.smoothstep(6, 14, w), 0, 1);
        int kind = wide || tall >= 34 || tall < 6 || at.length > 1 || r8 < sheet ? FallProfile.PLUNGE : FallProfile.STAIR;
        double[] run = new double[at.length];
        for (int i = 0; i < run.length; i++) {
            double room = (i == 0 ? at[0] : at[i] - at[i - 1]) * len - 5;
            run[i] = Math.min(room, kind == FallProfile.PLUNGE ? height[i] < 5 || w < 3 || w >= 7 || at.length > 1 ? 0 : 5 + 0.25 * w + 5 * r7
                    // (Each ledge deep enough for a pool of some blocks. Steeper than one in four as a whole, or it would be no fall but rapids.)
                    : (height[i] < 9 ? 1 : height[i] < 22 ? 2 : 3) * (3.5 + 2 * r7 + 0.2 * w));
            if (run[i] < 3) run[i] = 0.01;
        }
        // (Low ones come down one smooth slope instead, where there is room for it. High ones on a narrow river were a heap of cubes that
        // way: those are part sheet, part water tumbling over rock.)
        if (kind == FallProfile.PLUNGE && tall < 24 && Hash.unit(Hash.mix(hash + 700)) > 0.15) {
            kind = FallProfile.SLOPE;
            for (int i = 0; i < run.length; i++) {
                double room = i == 0 ? at[0] * len - 3 : (at[i] - at[i - 1]) * len - 4, slope = Math.min(room, Math.min(15, 2 + 1.1 * height[i] + 2 * r7));
                double r = Hash.unit(Hash.mix(hash + 710 + i)), ledge = height[i] < 7 || r < 0.12 ? 0 : Math.min(2.5 + 0.28 * height[i] + 1.5 * r, Math.max(2.5, room));
                run[i] = height[i] <= (w < 8 ? 8.5 : 14) && slope >= Math.max(3, height[i]) ? Math.max(3, STEEPER * slope) : ledge < 2 || ledge > room ? 0.01 : ledge;
            }
        }
        // (A high sheet strikes a ledge somewhat below its middle and leaves it a step further out, and a little above the pool once more.)
        if (kind == FallProfile.PLUNGE) {
            for (int i = 0; i < run.length; i++) {
                double room = (i == 0 ? at[0] : at[i] - at[i - 1]) * len - 5;
                if (height[i] >= FallProfile.HIGH && room >= FallProfile.OUT && (height[i] >= 34 || Hash.unit(Hash.mix(hash + 720 + i)) > 0.3)) run[i] = Math.max(run[i], FallProfile.OUT);
            }
        }
        // The lip of a wide river lies back a little in its middle.
        double horseshoe = at.length == 1 ? (0.06 + 0.14 * r6) * w * MathUtil.smoothstep(7, 12, w) : 0;
        return new FallProfile(n, top, drop, len, at, height, w, horseshoe, kind, run, hash);
    }

    /** A smooth slope of water is this much shorter than its first measure: it looked a little too gentle. */
    private static final double STEEPER = 0.92;

    /**
     * How the water comes down a link without a waterfall: it keeps its level while the banks hold
     * it, falls with the ground, and has reached the level below by the end.
     */
    private FallProfile rapids(long n, long down, double sN, double sD, double len) {
        final int parts = 16;
        double[] cq = new double[2];
        hub.courses.coursePoint(n, cq);
        double ax = cq[0], az = cq[1];
        hub.courses.coursePoint(down, cq);
        double dx = cq[0] - ax, dz = cq[1] - az, l = Math.max(1, Math.sqrt(dx * dx + dz * dz));
        double side = hub.streams.wide(hub.levels.acc(n)) * 0.5 + 4, ux = dx / l * side, uz = dz / l * side;
        // In calm country the river comes down in one go, once it has begun; in the mountains, and
        // where it falls far, it follows its slope.
        double w = hub.streams.wide(hub.levels.acc(n)), drop = sN - sD;
        boolean calm = hub.nodes.steep(n) < 0.55 && drop < 0.12 * len;
        // (In calm country a block in nine or so: each of its steps has room for a slide, see Piece.slide.)
        double rate = Math.max(calm ? MathUtil.clamp(0.13 - 0.001 * w, 0.09, 0.125) : MathUtil.clamp(0.32 - 0.005 * w, 0.16, 0.3), (calm ? 1.5 : 1.25) * drop / len);
        double end = 0.6 + 0.4 * Hash.unit(Hash.mix(n ^ seed ^ 0x4A91D5L));
        // Out of a lake the river keeps the lake's level up to the shore, halfway down the link: a
        // lower channel out in the lake would need banks of its own there, a spit in the water.
        boolean outlet = hub.drainage.wetLakeAt(n) != null && hub.drainage.wetLakeAt(down) == null;
        if (outlet) {
            rate = Math.max(rate, 2.6 * drop / len);
            end = 1;
        }
        // A tributary comes down the side of its river's valley and then crosses the floodplain; at
        // the level of the land around it would hang over the valley.
        boolean joins = hub.courses.mainUpstream(down) != n;
        double wD = hub.streams.wide(hub.levels.acc(down)), foot = wD * 0.5 + Mouths.floodplain(wD, Math.min(0.75, hub.nodes.steep(down)), hub.levels.wetness(down));
        long after = hub.drainage.next(down);
        if (joins && after != NONE) {
            hub.courses.coursePoint(after, cq);
            foot = Math.max(foot, Math.min(0.8 * len, hub.levels.valleyFoot(down, (cq[0] - ax - dx) * -dz + (cq[1] - az - dz) * dx > 0)));
        }
        double fillN = hub.drainage.sediment(n), fillD = hub.drainage.sediment(down);
        boolean filled = fillN > Double.NEGATIVE_INFINITY && fillD > Double.NEGATIVE_INFINITY;
        TerrainEngine.Column c = new TerrainEngine.Column();
        List<double[]> valleys = hub.reaches.valleysBeside(n, down);
        double[] lv = new double[parts + 1];
        lv[0] = sN;
        for (int j = 1; j <= parts; j++) {
            double tau = j / (double) parts, px = ax + dx * tau, pz = az + dz * tau;
            double ground = Math.min(groundAt(px - uz, pz + ux, c), groundAt(px + uz, pz - ux, c));
            if (filled) ground = Math.max(ground, MathUtil.lerp(tau, fillN, fillD));
            if (joins) {
                double up = Math.max(0, (1 - tau) * len - foot);
                ground = Math.min(ground, sD + 1 + up * Math.max(0.1, (ground - sD - 1) / (VALLEY_CLIMB + 3 * wD)));
            }
            // Where the valley of a bigger river has cut the land away, the stream comes down its side.
            for (double[] v : valleys) {
                double vx = v[2] - v[0], vz = v[3] - v[1];
                double t = MathUtil.clamp(((px - v[0]) * vx + (pz - v[1]) * vz) / Math.max(1, vx * vx + vz * vz), 0, 1);
                double ox = px - v[0] - t * vx, oz = pz - v[1] - t * vz;
                double level = MathUtil.lerp(t, v[4], v[5]), out = Math.max(0, Math.hypot(ox, oz) - (vx * oz - vz * ox > 0 ? v[6] : v[9]));
                if (level < ground - 1) ground = Math.min(ground, level + 1 + out * Math.max(v[7], (ground - level - 1) / v[8]));
            }
            double s = Math.min(Math.max(sD, ground - 1), sD + rate * Math.max(0, end - tau) * len);
            if (calm && lv[j - 1] < sN - 0.01) s = sD;
            if (outlet) s = tau < 0.55 ? sN : Math.max(s, sD + (sN - sD) * Math.max(0, 0.9 - tau) / 0.35);
            // Not all at once either: rapids, not a fall. (But where the land falls away faster, the
            // water goes down with it, or it would run on along a dam.)
            double step = Math.max(rate, Math.min(0.9, (lv[j - 1] - ground) * parts / len)) * len / parts;
            lv[j] = Math.max(Math.min(lv[j - 1], s), lv[j - 1] - step);
        }
        lv[parts] = sD;
        if (!calm && !outlet && drop > 0.2 * len) evenOut(lv, Math.min(9, 0.25 * drop));
        return new FallProfile(n, len, lv);
    }

    /**
     * Makes a steep way down as even as it can be when the water may lie up to {@code most} blocks deeper in the land:
     * a mountain brook wears back the edge it falls over. (Level to the brink of a slope and then all at once, it was a ladder.)
     */
    private static void evenOut(double[] lv, double most) {
        double[] land = lv.clone();
        for (int turn = 0; turn < 60; turn++) {
            for (int j = 1; j < lv.length - 1; j++) lv[j] = Math.min(land[j], Math.max(land[j] - most, 0.5 * (lv[j - 1] + lv[j + 1])));
        }
    }

    /** Biggest share of the drop that fits as these tiers, or 0. */
    private static double fallShare(int tiers, double drop, double top, double len, boolean trib, double steepM,
                                     double r5, double[] allowed, int samples, double[] startOut, double r2) {
        for (double share = 0.9; share >= 0.3; share -= 0.1) {
            double total = drop * share, each = total / tiers;
            if (each < 4) continue;
            double spacing = tiers == 1 ? 0 : (trib ? each / steepM + 3 : 6 + 0.3 * each + 8 * r5);
            double[] hs = new double[tiers];
            java.util.Arrays.fill(hs, each);
            // Every start that keeps the water in; pick one of them at random.
            int found = 0;
            double[] starts = new double[64];
            for (double st = 0.1; st <= 0.9; st += 1.0 / 48) {
                double[] ps = new double[tiers];
                for (int i = 0; i < tiers; i++) ps[i] = st + i * spacing / len;
                if (ps[tiers - 1] > 0.93) break;
                if (holds(top, drop - total, ps, hs, allowed, samples) && found < starts.length) starts[found++] = st;
            }
            if (found == 0) continue;
            if (startOut != null) startOut[0] = starts[Math.min(found - 1, (int) (r2 * found))];
            return share;
        }
        return 0;
    }

    private static double[] placeFalls(int tiers, double drop, double top, double len, boolean trib, double steepM,
                                       double r2, double r5, double[] allowed, int samples) {
        double[] start = new double[1];
        double share = fallShare(tiers, drop, top, len, trib, steepM, r5, allowed, samples, start, r2);
        if (share == 0) return null;
        double each = drop * share / tiers;
        double spacing = tiers == 1 ? 0 : (trib ? each / steepM + 3 : 6 + 0.3 * each + 8 * r5);
        double[] at = new double[tiers];
        for (int i = 0; i < tiers; i++) at[i] = start[0] + i * spacing / len;
        return at;
    }

    private static double lastFallHeight(int tiers, double drop, double top, double len, boolean trib, double steepM,
                                         double r5, double[] allowed, int samples) {
        return drop * fallShare(tiers, drop, top, len, trib, steepM, r5, allowed, samples, null, 0) / tiers;
    }

    /** This height in so many unequal parts. */
    private static double[] unequal(int parts, double all, long hash) {
        double[] hs = new double[parts];
        double sum = 0;
        for (int i = 0; i < parts; i++) sum += hs[i] = 0.35 + 1.65 * Hash.unit(Hash.mix(hash + 20 + i));
        for (int i = 0; i < parts; i++) hs[i] *= all / sum;
        return hs;
    }

    /** True when a profile with these falls never runs above the allowed levels. */
    private static boolean holds(double top, double lin, double[] at, double[] height, double[] allowed, int samples) {
        for (int j = 0; j <= samples; j++) {
            double tau = j / (double) samples, s = top - lin * tau;
            for (int i = 0; i < at.length; i++) if (tau >= at[i]) s -= height[i];
            if (s > allowed[j] + 0.01) return false;
        }
        return true;
    }

    /**
     * How broken the rock by a waterfall is here, 0..1: in buttresses a dozen steps wide, their edges in whole blocks of it.
     * (With each of those at a depth of its own no ledge ran on from one to the next, and the cliff was a row of pillars.)
     */
    double crag(double x, double z) {
        return MathUtil.clamp(0.5 + 0.6 * bedNoise.sample(x / 13 + 61.2, z / 13 - 18.4) + 0.65 * (joint(x, z) - 0.5), 0, 1);
    }

    /** Width of a block of rock between its joints. */
    private static final double JOINT = 5.2;

    /**
     * Rock breaks along its joints into blocks: a number 0..1, the same all over the one that stands here. (Every other
     * block has one of the upper half: with chance alone three in a row stood in line, and that was a flat wall again.)
     */
    private static double joint(double x, double z) {
        int ci = (int) Math.floor(x / JOINT), cj = (int) Math.floor(z / JOINT);
        double best = Double.MAX_VALUE;
        long of = 0;
        int odd = 0;
        for (int i = ci - 1; i <= ci + 1; i++) {
            for (int j = cj - 1; j <= cj + 1; j++) {
                long own = Hash.cell(0x101A7L, i, j);
                double dx = (i + 0.1 + 0.8 * Hash.unit(own)) * JOINT - x, dz = (j + 0.1 + 0.8 * Hash.unit(Hash.mix(own + 1))) * JOINT - z, d = dx * dx + dz * dz;
                if (d < best) {
                    best = d;
                    of = own;
                    odd = i + j & 1;
                }
            }
        }
        return 0.5 * (odd + Hash.unit(Hash.mix(of + 2)));
    }

    /**
     * True for the fast water above and below a waterfall and the ground wet by its spray: there is no ice there.
     * Also says what the ground around a fall is: rock right by the water, soil on the slopes further away. And how far the
     * layers of rock stand out of its cliffs, as on every other wall in the mountains ({@link Strata}): ledges that run level
     * along the cliff. (Without them each column of it ended at a height of its own, like the pipes of an organ.)
     */
    boolean byFall(double x, double z, double h, List<RiverPiece> pieces, double[] near, int[] nearK, int count, Water out) {
        boolean rush = false;
        out.ledge = 0;
        for (int i = 0; i < count; i++) {
            RiverPiece p = pieces.get(i);
            double gap = near[i * 3] - near[i * 3 + 2];
            if (gap < 2.5 && p.byLip((nearK[i] + 0.5) / p.segs)) rush = true;
            if (!p.falls() || gap > 45) continue;
            int k = nearK[i];
            double vx = p.x[k + 1] - p.x[k], vz = p.z[k + 1] - p.z[k], len2 = vx * vx + vz * vz;
            double t = len2 == 0 ? 0 : MathUtil.clamp(((x - p.x[k]) * vx + (z - p.z[k]) * vz) / len2, 0, 1);
            double tg = (k + t) / p.segs, past = p.past(tg);
            boolean by = past > -9 && past < 14;
            rush |= by && gap < 2.5;
            boolean water = !Double.isNaN(out.surface);
            if (water && !(by && out.riverWidth > 0 && out.ground >= Math.floor(out.surface))) continue;
            if (out.bank != 0 && out.bank != Surface.SOFT && out.bank != Surface.OOZE && out.bank != Surface.EARTH) continue;
            double crag = crag(x, z);
            if (!water) {
                // How steep the cliff is here, over five blocks of it, where it is cut into the land at all. (Above the lip the bank holds the water: nothing is broken out of it.)
                double way = 2.5 / Math.max(1, Math.sqrt(len2) * p.segs);
                double u = Math.copySign(Math.min(gap, 2) + near[i * 3 + 2], vx * (p.z[k] - z) - vz * (p.x[k] - x));
                double steep = 0.2 * (p.beside(tg - way, gap, crag, out.cleft, out.evenOut, u) - p.beside(tg + way, gap, crag, out.cleft, out.evenOut, u));
                // (The sides of the ravine below it count by how far they have climbed. Nor does a layer come out below the water of the pool.)
                double up = Math.max(0, out.ground - Math.floor(near[i * 3 + 1] + 1e-4) - 1.05);
                steep = Math.max(steep, 0.8 * up / (gap + 3));
                double ledge = Math.min(Math.min(8, 2 * steep), Math.min(up, 1 + 1.5 * gap)) * MathUtil.smoothstep(0.3, 0.9, steep) * MathUtil.smoothstep(44, 28, gap) * MathUtil.smoothstep(0.5, 4, h - out.ground)
                        * MathUtil.lerp(MathUtil.smoothstep(2, 5, gap), MathUtil.smoothstep(0, 1, past), 1);
                out.ledge = Math.max(out.ledge, ledge);
            }
            out.bank = by && (water || gap < 2.2 + 1.6 * crag) ? Surface.ROCKS : out.ledge > 0.8 || past > -4 && past < 14 && gap < 9 + 5 * crag ? Surface.CRAG : Surface.SOFT;
        }
        return rush;
    }

    double groundAt(double x, double z, TerrainEngine.Column c) {
        engine.sampleBase((int) Math.floor(x), (int) Math.floor(z), c);
        return c.height;
    }

    /** Every waterfall in a box of blocks: position, total height and river width. */
    void forEachFall(int x0, int z0, int x1, int z1, Hydrology.FallVisitor v) {
        for (int i = Math.floorDiv(x0, G) - 1; i <= Math.floorDiv(x1, G) + 1; i++) {
            for (int j = Math.floorDiv(z0, G) - 1; j <= Math.floorDiv(z1, G) + 1; j++) {
                long n = id(i, j);
                if (hub.drainage.ocean(n)) continue;
                double a = hub.levels.acc(n);
                if (hub.streams.stream(n) != WATER || hub.drainage.next(n) == NONE) continue;
                FallProfile p = profile(n);
                if (p.falls() == 0) continue;
                long d = hub.drainage.next(n);
                double total = 0;
                for (double hgt : p.height) total += hgt;
                double tau = p.at[0];
                double x = MathUtil.lerp(tau, hub.nodes.nodeX(n), hub.nodes.nodeX(d)), z = MathUtil.lerp(tau, hub.nodes.nodeZ(n), hub.nodes.nodeZ(d));
                if (x >= x0 && x <= x1 && z >= z0 && z <= z1) v.visit(x, z, total, p.falls(), hub.streams.wide(a));
            }
        }
    }
}
