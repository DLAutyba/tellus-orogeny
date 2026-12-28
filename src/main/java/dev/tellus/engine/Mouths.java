package dev.tellus.engine;

import static dev.tellus.engine.RiverNodes.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Where rivers reach the sea or a lake: deltas, bars, arms and floodplains. */
final class Mouths {
    private final Hydrology hub;
    private final TerrainEngine engine;
    private final long seed;
    private final Noise deltaNoise;
    private final Noise bedNoise;

    Mouths(Hydrology hub) {
        this.hub = hub;
        this.engine = hub.engine;
        this.seed = hub.seed;
        this.deltaNoise = hub.deltaNoise;
        this.bedNoise = hub.bedNoise;
    }

    static final double DELTA_PAD = 30;

    /** Smooth random wandering in -1..1 along t (a value noise from a hash). */
    private static double wander(long h, double t) {
        double fl = Math.floor(t);
        long i = (long) fl;
        double f = t - fl;
        f = f * f * (3 - 2 * f);
        double a = 2 * Hash.unit(Hash.mix(h + i)) - 1, b = 2 * Hash.unit(Hash.mix(h + i + 1)) - 1;
        return a + (b - a) * f;
    }

    /**
     * The channels of a delta, spreading as a fan. The river runs on from the apex and splits
     * again and again at irregular distances; each split hands part of the fan (a range of
     * directions) and part of the water to the new channel, so channels spread out and never
     * cross. They wander irregularly (no repeated wave), unequal in width and length. Then small
     * creeks leave the channels sideways and wind into the islands between them. Off every
     * channel mouth lies a sand bar, sometimes high enough to be an island.
     */
    static double[][] deltaFan(double ax, double az, double ux, double uz, double w0, double reach, double fan,
                                       int mains, int creeks, long hash) {
        double[] seg = new double[RiverMouth.SEG * 96];
        double[] bar = new double[4 * 12];
        int ns = 0, nb = 0;
        double base = StrictMath.atan2(uz, ux);
        // Channels to draw: x z heading width s lo hi end splits
        double[] todo = new double[9 * 16];
        int nt = 0;
        long r = Hash.mix(hash + 101);
        double[] first = {ax, az, base, w0, 0, base - fan / 2, base + fan / 2, reach * (1.04 + 0.12 * Hash.unit(r)), mains - 1};
        System.arraycopy(first, 0, todo, 0, 9);
        nt = 9;
        double step = Math.max(5, reach / 38);
        // An arm carries a part of the river and is narrower than it; none is wide for its length,
        // or there is no room for its bends and the delta looks like a hand.
        double fit = Math.max(7, 0.12 * reach);
        while (nt > 0) {
            nt -= 9;
            double x = todo[nt], z = todo[nt + 1], heading = todo[nt + 2], w = todo[nt + 3], s = todo[nt + 4];
            double lo = todo[nt + 5], hi = todo[nt + 6], end = todo[nt + 7];
            int splits = (int) todo[nt + 8];
            r = Hash.mix(r + 31);
            long wn = Hash.mix(r + 5);
            double wave = (1.5 * Math.min(w, fit) + 20) * (0.7 + 0.6 * Hash.unit(Hash.mix(r + 1)));
            double swing = 1 + 0.5 * Hash.unit(Hash.mix(r + 2));
            double start = s, course = heading, run = 0;
            // The first split comes soon after the apex; later ones at irregular distances.
            double nextSplit = s + (end - s) * (0.03 + 0.17 * Hash.unit(Hash.mix(r + 3)));
            while (s < end && ns + RiverMouth.SEG <= RiverMouth.SEG * 400) {
                course += 0.12 * ((lo + hi) / 2 - course); // drifts to the middle of its own part of the fan
                double h = course + swing * (0.7 * wander(wn, run / wave) + 0.3 * wander(wn + 77, run / (0.35 * wave)));
                heading = MathUtil.clamp(h, lo - 0.6, hi + 0.6);
                double nx = x + StrictMath.cos(heading) * step, nz = z + StrictMath.sin(heading) * step;
                double wNext = Math.max(3, MathUtil.lerp(MathUtil.clamp(7 * step / reach, 0, 0.5), w, Math.min(w, fit)) * (1 - 0.3 * step / reach));
                if (ns + RiverMouth.SEG > seg.length) seg = Arrays.copyOf(seg, seg.length * 2);
                double f0 = (s - start) / (end - start), f1 = Math.min(1, (s + step - start) / (end - start));
                // (Here it spreads over a shoal, there it runs narrow between its banks.)
                // (How far out it has come, not how long it is: a winding arm must reach the sea too.)
                double sNext = Math.min(s + step, Math.max(s + 0.3 * step, Math.sqrt((nx - ax) * (nx - ax) + (nz - az) * (nz - az))));
                f1 = Math.min(1, (sNext - start) / (end - start));
                double[] v = {x, z, nx, nz, Math.max(3, w * swell(wn, run, fit)), Math.max(3, wNext * swell(wn, run + step, fit)), s / reach, sNext / reach, f0, f1, 0};
                System.arraycopy(v, 0, seg, ns, RiverMouth.SEG);
                ns += RiverMouth.SEG;
                x = nx;
                z = nz;
                w = wNext;
                s = sNext;
                run += step;
                if (splits > 0 && s >= nextSplit && s < end - 0.12 * reach && w >= 5 && nt + 18 <= todo.length) {
                    r = Hash.mix(r + 17);
                    // The fan of directions splits somewhere near the channel's heading.
                    double cut = MathUtil.clamp(heading + (Hash.unit(r) - 0.5) * 0.5 * (hi - lo), lo + 0.22 * (hi - lo), hi - 0.22 * (hi - lo));
                    double share = 0.2 + 0.45 * Hash.unit(Hash.mix(r + 1));
                    boolean low = Hash.unit(Hash.mix(r + 2)) < 0.5;
                    int childSplits = (int) Math.floor((splits - 1) * Hash.unit(Hash.mix(r + 3)) * (0.5 + share));
                    childSplits = Math.min(childSplits, splits - 1);
                    double cLo = low ? lo : cut, cHi = low ? cut : hi;
                    // (Past the edge of the delta plain: every arm opens into the sea.)
                    double childEnd = reach * (1.03 + 0.12 * Hash.unit(Hash.mix(r + 4)));
                    // The two arms part at a clear angle, each turning towards its own side.
                    double ch = MathUtil.lerp(0.5, heading, (cLo + cHi) / 2);
                    ch = MathUtil.clamp(low ? Math.min(ch, heading - 0.35) : Math.max(ch, heading + 0.35), cLo, cHi);
                    double[] child = {x, z, ch, Math.max(3, Math.min(w, 1.3 * fit) * Math.sqrt(share)), s,
                            cLo, cHi, childEnd, childSplits};
                    System.arraycopy(child, 0, todo, nt, 9);
                    nt += 9;
                    w = Math.max(3, w * Math.sqrt(1 - share));
                    if (low) lo = cut;
                    else hi = cut;
                    course = MathUtil.clamp(low ? Math.max(course, heading + 0.2) : Math.min(course, heading - 0.2), lo, hi);
                    splits -= 1 + childSplits;
                    nextSplit = s + (end - s) * (0.06 + 0.3 * Hash.unit(Hash.mix(r + 5)));
                }
            }
            // A bar off the mouth, a little out to sea.
            if (nb + 4 > bar.length) bar = Arrays.copyOf(bar, bar.length * 2);
            double hx = StrictMath.cos(heading), hz = StrictMath.sin(heading);
            bar[nb++] = x + hx * (0.7 * w + 5);
            bar[nb++] = z + hz * (0.7 * w + 5);
            bar[nb++] = 0.6 * w + 6 + 6 * Hash.unit(Hash.mix(r + 7));
            bar[nb++] = Hash.unit(Hash.mix(r + 8)) < 0.3 ? 0.4 : -1.2; // some bars break the surface
        }
        // Creeks: small channels leaving the big ones sideways into the islands.
        int mainSegs = ns / RiverMouth.SEG;
        for (int c = 0; c < creeks && mainSegs > 0; c++) {
            r = Hash.mix(r + 53);
            int at = (int) (Hash.unit(r) * mainSegs) * RiverMouth.SEG;
            if (seg[at + 8] < 0.12 || seg[at + 8] > 0.92) continue;
            double px = seg[at + 2], pz = seg[at + 3], pw = seg[at + 5];
            double ph = StrictMath.atan2(seg[at + 3] - seg[at + 1], seg[at + 2] - seg[at]);
            double side = Hash.unit(Hash.mix(r + 1)) < 0.5 ? -1 : 1;
            double heading = ph + side * (0.6 + 0.7 * Hash.unit(Hash.mix(r + 2)));
            double w = Math.max(2, Math.min(pw * 0.45, 2 + 2.5 * Hash.unit(Hash.mix(r + 3))));
            double len = reach * (0.08 + 0.22 * Hash.unit(Hash.mix(r + 4)));
            double s = seg[at + 7] * reach, cStep = Math.max(4, step * 0.6), run = 0;
            long wn = Hash.mix(r + 6);
            double course = heading, wave = 3 * w + 14;
            // Start inside the parent channel, so the creek opens into it.
            double x = px - StrictMath.cos(heading) * 0.5 * pw, z = pz - StrictMath.sin(heading) * 0.5 * pw;
            // (Not beyond the plain: there each would stand in the sea with a rim of land around it.)
            while (run < len && MathUtil.sq(x - ax) + MathUtil.sq(z - az) < MathUtil.sq(0.8 * reach) && ns + RiverMouth.SEG <= RiverMouth.SEG * 400) {
                double h = course + 1.1 * wander(wn, run / wave);
                double nx = x + StrictMath.cos(h) * cStep, nz = z + StrictMath.sin(h) * cStep;
                if (ns + RiverMouth.SEG > seg.length) seg = Arrays.copyOf(seg, seg.length * 2);
                double[] v = {x, z, nx, nz, w, Math.max(2, w * 0.92), s / reach, (s + cStep) / reach, run / len, Math.min(1, (run + cStep) / len), 1};
                System.arraycopy(v, 0, seg, ns, RiverMouth.SEG);
                ns += RiverMouth.SEG;
                x = nx;
                z = nz;
                w = Math.max(2, w * 0.92);
                s += cStep;
                run += cStep;
            }
        }
        return new double[][]{Arrays.copyOf(seg, ns), Arrays.copyOf(bar, nb)};
    }

    /** How wide a delta channel is after {@code run} blocks, against its mean. */
    private static double swell(long h, double run, double fit) {
        return 1 + 0.38 * wander(h + 177, run / (2.2 * fit + 12)) * MathUtil.smoothstep(0, 2 * fit, run);
    }

    /** Sand bars off a plain mouth on a sandy coast: one or two shoals, not a fan. */
    static double[] mouthBars(double cx, double cz, double ux, double uz, double w, double flat, long hash) {
        double r1 = Hash.unit(Hash.mix(hash + 21)), r2 = Hash.unit(Hash.mix(hash + 22)), r3 = Hash.unit(Hash.mix(hash + 23));
        double out = 1.2 * w + 10 + 20 * flat * r1;
        double vx = -uz, vz = ux, off = (r2 - 0.5) * w;
        double[] b = {cx + ux * out + vx * off, cz + uz * out + vz * off, 0.8 * w + 8 + 8 * r3, -1.3};
        if (r3 < 0.5) return b;
        // A second, smaller bar to one side: where the current drops the rest of its sand.
        double side = r2 < 0.5 ? -1 : 1;
        return new double[]{b[0], b[1], b[2], b[3],
                cx + ux * out * 0.7 + vx * side * (0.9 * w + 12), cz + uz * out * 0.7 + vz * side * (0.9 * w + 12), 0.5 * w + 7, -1.6};
    }

    private static final RiverMouth NO_MOUTH = new RiverMouth(0, 0, 1, 0, 0, RiverMouth.ESTUARY, 1, 0, 0, 0, 0, 0, 0, 0);

    /** The mouth at node n (a land node whose river runs into the sea), or null. Cached. */
    RiverMouth mouth(long n) {
        Tile t = hub.nodes.tile(n);
        int k = idx(n);
        RiverMouth m = t.mouth[k];
        if (m == null) {
            m = NO_MOUTH;
            if (!hub.drainage.ocean(n)) {
                long down = hub.drainage.next(n);
                double a = down == NONE || !hub.drainage.ocean(down) ? 0 : hub.levels.acc(n);
                double w = hub.streams.wide(a);
                if (a >= RIVER_MIN_ACC && w >= 8) {
                    double nx = hub.nodes.nodeX(n), nz = hub.nodes.nodeZ(n), dx = hub.nodes.nodeX(down) - nx, dz = hub.nodes.nodeZ(down) - nz;
                    double len = Math.sqrt(dx * dx + dz * dz);
                    double ux = dx / len, uz = dz / len;
                    long hash = Hash.mix(n ^ seed ^ 0xDE17AL);
                    // Where the river reaches the sea.
                    double coast = len;
                    TerrainEngine.Column c = new TerrainEngine.Column();
                    for (double q = 0; q < len; q += 4) {
                        if (hub.falls.groundAt(nx + dx / len * q, nz + dz / len * q, c) < EngineSettings.SEA_LEVEL) {
                            coast = q;
                            break;
                        }
                    }
                    // The conditions: how much water and sediment, how gentle the land, how
                    // shallow the sea in front, how wet the climate, what kind of coast.
                    double cx = nx + ux * coast, cz = nz + uz * coast;
                    double depth = EngineSettings.SEA_LEVEL - 0.5 * (hub.falls.groundAt(cx + ux * 120, cz + uz * 120, c) + hub.falls.groundAt(cx + ux * 240, cz + uz * 240, c));
                    double flatShelf = 1 - MathUtil.smoothstep(5, 16, depth);
                    // Open water in front: a delta needs room, not a narrow strait or inlet.
                    double open = 0;
                    for (int q = -2; q <= 2; q++) {
                        double an = q * 0.5, ox = ux * StrictMath.cos(an) - uz * StrictMath.sin(an), oz = ux * StrictMath.sin(an) + uz * StrictMath.cos(an);
                        if (hub.falls.groundAt(cx + ox * 260, cz + oz * 260, c) < EngineSettings.SEA_LEVEL - 2) open += 0.2;
                    }
                    double drop = engine.shoreDrop(cx, cz), flats = engine.shoreFlats(cx, cz);
                    double big = MathUtil.smoothstep(10, 35, w);
                    double relief = MathUtil.smoothstep(20, 150, upstreamTop(n) - EngineSettings.SEA_LEVEL);
                    double sed = MathUtil.clamp(0.65 * relief + 0.35 * big, 0, 1);
                    double wet = MathUtil.smoothstep(0.25, 1.0, hub.nodes.rain(n));
                    double lowland = 1 - MathUtil.smoothstep(0.35, 0.7, hub.nodes.steep(n));
                    double score = MathUtil.smoothstep(0.5, 0.95, open) * big * lowland * (1 - drop) * (0.3 + 0.7 * flatShelf) * (0.35 + 0.65 * sed) * MathUtil.smoothstep(0.1, 0.35, wet);
                    double roll = Hash.unit(hash);
                    int kind;
                    double funnel;
                    if (roll < 3.2 * score) {
                        kind = RiverMouth.DELTA;
                        funnel = 1;
                    } else if (flats > 0.25 && drop < 0.5) {
                        kind = RiverMouth.BARS; // open sandy coast: a plain mouth with bars
                        funnel = 1.3 + 0.5 * Hash.unit(Hash.mix(hash + 1));
                    } else {
                        kind = RiverMouth.ESTUARY;
                        funnel = (1.6 + 1.4 * Hash.unit(Hash.mix(hash + 1))) * (1 - 0.3 * drop);
                    }
                    // How far back from the coast the land stays low (a delta plain can start there).
                    double lowBack = 0;
                    while (lowBack < 80 && coast - lowBack - 19 > 20
                            && hub.falls.groundAt(cx - ux * (lowBack + 19), cz - uz * (lowBack + 19), c) < EngineSettings.SEA_LEVEL + 3) lowBack += 4;
                    // How far out the sea stays shallow enough to build land on.
                    double shelfRun = 0;
                    while (shelfRun < 330 && hub.falls.groundAt(cx + ux * (shelfRun + 8), cz + uz * (shelfRun + 8), c) > EngineSettings.SEA_LEVEL - 20) shelfRun += 8;
                    m = new RiverMouth(nx, nz, ux, uz, w, kind, funnel, hash, coast, sed, flatShelf * (1 - drop), wet, lowBack, shelfRun);
                    // (A headland beside the river leaves no room for a fan: its channels would end at that land, and begin again behind it.)
                    if (m.delta && blocked(m, c)) m = new RiverMouth(nx, nz, ux, uz, w, RiverMouth.ESTUARY, (1.6 + 1.4 * Hash.unit(Hash.mix(hash + 1))) * (1 - 0.3 * drop), hash, coast, sed, flatShelf * (1 - drop), wet, lowBack, shelfRun);
                }
            }
            t.mouth[k] = m; // final fields: safe to publish without a barrier
        }
        return m == NO_MOUTH ? null : m;
    }

    /** Whether land that no channel is cut into (see {@link Hydrology#apply}) lies across the channels of a delta. */
    private boolean blocked(RiverMouth m, TerrainEngine.Column c) {
        int points = 0, high = 0;
        for (int q = 0; q < m.seg.length; q += RiverMouth.SEG) {
            if (m.seg[q + 10] > 0) continue;
            points++;
            if (hub.falls.groundAt(m.seg[q + 2], m.seg[q + 3], c) > EngineSettings.SEA_LEVEL + 3.5) high++;
        }
        return high * 25 > points;
    }

    /** Highest node along the river's main stem upstream of n (up to 30 nodes): the relief it drains. */
    private double upstreamTop(long n) {
        double top = hub.nodes.h(n);
        long cur = n;
        for (int i = 0; i < 30; i++) {
            long best = NONE;
            double ba = -1;
            for (int d = 0; d < 8; d++) {
                long u = Drainage.step(cur, d);
                if (hub.drainage.ocean(u) || hub.drainage.next(u) != cur) continue;
                double ua = hub.levels.acc(u);
                if (ua > ba || (ua == ba && u < best)) {
                    ba = ua;
                    best = u;
                }
            }
            if (best == NONE) break;
            cur = best;
            top = Math.max(top, hub.nodes.h(cur));
        }
        return top;
    }

    /**
     * Ground at (x, z) after the river mouths around have shaped it: low marshy land along the
     * delta channels with creeks, ponds and bays between them, a front sloping down to the sea
     * floor, and sand bars off the mouths. Returns {@code ground} where no mouth reaches.
     */
    double deltaGround(double x, double z, double ground, double base, Water out) {
        int sea = EngineSettings.SEA_LEVEL;
        // Deltas grow on shallow shelves; deep water stays (columns deeper than 32 are not shaped).
        double shelf = MathUtil.smoothstep(sea - 32, sea - 24, base);
        if (shelf <= 0) return ground;
        // Land only builds up where the sea is shallow; towards deep water the delta front
        // slopes down instead of ending at a cliff.
        double shallow = MathUtil.smoothstep(sea - 30, sea - 12, base);
        double raised = ground, carved = Double.POSITIVE_INFINITY;
        for (RiverMouth m : mouthsNear(x, z)) {
            {
                if (x < m.minX || x > m.maxX || z < m.minZ || z > m.maxZ) continue;
                double fromNode = Math.sqrt((x - m.x) * (x - m.x) + (z - m.z) * (z - m.z));
                double back = (x - m.apexX) * m.ux + (z - m.apexZ) * m.uz;
                double fade = shelf * MathUtil.smoothstep(-40, -10, back) * (1 - MathUtil.smoothstep(556, 592, fromNode));
                if (fade <= 0) continue;
                double reachF = Math.min(1, 3 * fade);
                double outline = 0.5 + 0.5 * deltaNoise.sample(m.noiseX + x / 40.0, m.noiseZ + z / 40.0);
                // Bars: low mounds of sand, most just under the water, some breaking the surface.
                double[] br = m.bar;
                for (int i = 0; i < br.length; i += 4) {
                    double d = Math.sqrt((x - br[i]) * (x - br[i]) + (z - br[i + 1]) * (z - br[i + 1]));
                    double rr = br[i + 2] * (0.8 + 0.4 * outline);
                    if (d >= rr) continue;
                    double q = d / rr, bump = (1 - q * q) * (1 - q * q); // rounds off to nothing at the edge
                    double peak = sea - 1 + br[i + 3];
                    if (peak > ground) raised = Math.max(raised, ground + (peak - ground) * bump * reachF * shallow);
                }
                if (!m.delta) continue;
                // (Pools of every size, in groups; with a single noise the islands looked like cheese.)
                double pn = 0.62 * deltaNoise.sample(m.noiseX - x / 31.0, m.noiseZ + z / 31.0) + 0.42 * deltaNoise.sample(m.noiseX - x / 12.0, m.noiseZ + z / 12.0)
                        + 0.4 * deltaNoise.sample(m.noiseX + z / 90.0, m.noiseZ - x / 90.0) - 0.06;
                double front = m.front * (0.6 + 0.8 * outline);
                double nearMain = Double.MAX_VALUE;
                double[] sg = m.seg;
                for (int i = 0; i < sg.length; i += RiverMouth.SEG) {
                    double vx = sg[i + 2] - sg[i], vz = sg[i + 3] - sg[i + 1];
                    double len2 = vx * vx + vz * vz;
                    double t = len2 == 0 ? 0 : MathUtil.clamp(((x - sg[i]) * vx + (z - sg[i + 1]) * vz) / len2, 0, 1);
                    double qx = sg[i] + t * vx - x, qz = sg[i + 1] + t * vz - z;
                    double dc = Math.sqrt(qx * qx + qz * qz);
                    double wc = MathUtil.lerp(t, sg[i + 4], sg[i + 5]), sc = MathUtil.lerp(t, sg[i + 6], sg[i + 7]);
                    double fc = MathUtil.lerp(t, sg[i + 8], sg[i + 9]);
                    boolean minor = sg[i + 10] > 0;
                    // Land along the channel, narrowing seawards and dying out just before the
                    // channel's own mouth, so every channel opens into the sea.
                    double band = 0.5 * wc + m.band * (6 + 0.12 * m.reach) * (1 - 0.45 * sc) * (0.7 + 0.6 * outline)
                            * (minor ? 0.5 : 1 - 0.85 * MathUtil.smoothstep(0.7, 0.95, fc));
                    // (No rim around the very end: it closed the channel off from the sea.)
                    if (!minor) band = MathUtil.lerp(MathUtil.smoothstep(0.88, 0.97, fc), band, 0.45 * wc);
                    if (!minor) nearMain = Math.min(nearMain, dc - 0.5 * wc);
                    double under = sea - 1.3 - 2.5 * sc - 16 * (1 - shallow) - front * Math.max(0, dc - 0.8 * band);
                    // (Nothing to raise or carve here: skipping changes nothing.)
                    if (under <= ground && dc >= band && dc >= 0.5 * wc) continue;
                    double landF = (1 - MathUtil.smoothstep(0.6 * band, band, dc)) * shallow;
                    // A low natural levee a few blocks back from the water, not a wall at its edge.
                    double levee = MathUtil.smoothstep(0.5 * wc, 0.5 * wc + 3, dc) * (1 - MathUtil.smoothstep(0.5 * wc + 3, 0.5 * wc + 10, dc));
                    double landTop = sea + 0.2 + 1.2 * (1 - sc) + (minor ? 0.3 : 0.8) * levee;
                    // Ponds and marsh pools in the islands, more in a wet climate.
                    double pond = MathUtil.smoothstep(m.marsh, m.marsh + 0.17, pn) * MathUtil.smoothstep(0.5 * wc + 6, 0.5 * wc + 14, dc);
                    landTop = MathUtil.lerp(pond, landTop, sea - 2.6);
                    double target = MathUtil.lerp(landF, under, landTop);
                    if (target > ground) raised = Math.max(raised, ground + (target - ground) * reachF);
                    if (dc < 0.5 * wc) {
                        double rr = dc / (0.5 * wc);
                        // Creeks are shallow; channels shoal a little towards their bar.
                        double depth = minor ? 0.8 + 0.12 * wc : (1.2 + 0.07 * wc) * (1 - 0.35 * MathUtil.smoothstep(0.85, 1.0, fc));
                        double bed = sea - 1 - depth * (1 - rr * rr) - 0.6;
                        // (At its mouth it runs out over the shoal instead of ending as a round pit.)
                        if (!minor) bed = MathUtil.lerp(MathUtil.smoothstep(0.75, 1, fc), bed, Math.max(bed, sea - 2.4));
                        carved = Math.min(carved, bed + (1 - reachF) * 20);
                        out.deltaChannel = Math.max(out.deltaChannel, wc);
                    }
                }
                // The delta plain: a fan of low marsh from the apex out to an uneven arc, with
                // shallow bays where the channels lie far apart, so the islands between them
                // differ in size and shape. Past the arc it slopes down to the sea floor.
                if (m.plain > 0) {
                    double ddx = x - m.apexX, ddz = z - m.apexZ, dist = Math.sqrt(ddx * ddx + ddz * ddz);
                    double ang = StrictMath.atan2(ddz, ddx) - StrictMath.atan2(m.uz, m.ux);
                    ang -= 2 * Math.PI * Math.floor((ang + Math.PI) / (2 * Math.PI));
                    // Each side of the fan has its own ragged edge.
                    double halfFan = 0.5 * m.fan * (0.7 + 0.6 * (0.5 + 0.5 * deltaNoise.sample(m.noiseX + dist / 70.0, m.noiseZ + (ang < 0 ? 9.1 : 23.7))));
                    ang = Math.abs(ang);
                    double arc = 0.5 + 0.5 * deltaNoise.sample(m.noiseX + ang * 2.2, m.noiseZ - 3.7);
                    double rad = m.reach * (0.62 + 0.4 * arc) * (1 - 0.25 * MathUtil.smoothstep(0.4 * halfFan, halfFan, ang));
                    double outside = Math.max(0, dist - rad) + Math.max(0, ang - halfFan) * dist;
                    double plainF = (1 - MathUtil.smoothstep(0, 18, outside)) * shallow * m.plain;
                    double bay = MathUtil.smoothstep(m.bayGap, 1.8 * m.bayGap, nearMain) * MathUtil.smoothstep(0.3 * rad, 0.75 * rad, dist);
                    double top = sea + 0.3 + 0.9 * MathUtil.clamp(1 - dist / rad, 0, 1);
                    double pond = MathUtil.smoothstep(m.marsh, m.marsh + 0.17, pn);
                    top = MathUtil.lerp(Math.max(bay, pond), top, bay > pond ? sea - 1.8 : sea - 2.6);
                    double under = sea - 1.3 - 16 * (1 - shallow) - front * outside;
                    double target = MathUtil.lerp(plainF, under, top);
                    if (target > ground) raised = Math.max(raised, ground + (target - ground) * reachF);
                }
            }
        }
        return Math.min(raised, carved);
    }

    /** Per thread: the shaping mouths for the last 64-block cell asked (mark of the owner, cell, list). */
    private static final ThreadLocal<Object[]> MOUTHS = ThreadLocal.withInitial(() -> new Object[3]);
    /** (Not the owner itself: a thread that has nothing more to do here would keep the whole world in memory.) */
    private final Object mark = new Object();

    /**
     * Every delta or barred mouth whose box reaches the 64-block cell around (x, z). The nodes
     * scanned cover 5 cells around (595 blocks less the jitter), past where a mouth fades out.
     */
    private List<RiverMouth> mouthsNear(double x, double z) {
        int cx = Math.floorDiv((int) Math.floor(x), 64), cz = Math.floorDiv((int) Math.floor(z), 64);
        long key = ((long) cx << 32) | (cz & 0xffffffffL);
        Object[] cache = MOUTHS.get();
        if (cache[0] == mark && cache[1] != null && (Long) cache[1] == key) {
            @SuppressWarnings("unchecked") List<RiverMouth> l = (List<RiverMouth>) cache[2];
            return l;
        }
        double x0 = cx * 64.0, z0 = cz * 64.0, x1 = x0 + 64, z1 = z0 + 64;
        List<RiverMouth> l = new ArrayList<>(2);
        for (int i = Math.floorDiv((int) x0, G) - 5; i <= Math.floorDiv((int) x1, G) + 5; i++) {
            for (int j = Math.floorDiv((int) z0, G) - 5; j <= Math.floorDiv((int) z1, G) + 5; j++) {
                RiverMouth m = mouth(id(i, j));
                if (m == null || m.kind == RiverMouth.ESTUARY) continue;
                if (m.maxX < x0 || m.minX > x1 || m.maxZ < z0 || m.minZ > z1) continue;
                l.add(m);
            }
        }
        cache[0] = mark;
        cache[1] = key;
        cache[2] = l;
        return l;
    }

    static final ThreadLocal<double[]> NEAR = ThreadLocal.withInitial(() -> new double[96]);
    static final ThreadLocal<double[]> LEVEES = ThreadLocal.withInitial(() -> new double[64]);
    static final ThreadLocal<int[]> NEAR_K = ThreadLocal.withInitial(() -> new int[32]);

    /** That factor for a river of width w: the valley of a big one does not change so much. */
    static double broadness(double broad, double w) {
        return 1 + (broad - 1) * MathUtil.lerp(MathUtil.smoothstep(7, 20, w), 1, 0.3);
    }

    /**
     * How high the land stands over the water beside a river. In green country mostly level with it,
     * in dry country a bank of a block or two; higher where a bend undercuts it ({@code across} near
     * 1), low inside the bend (near -1); {@code lie} makes stretches of every river differ. In a clear valley
     * the river has cut into its plain, too.
     */
    static double bankRise(double green, double lie, double across, double steep, double vale) {
        double rise = MathUtil.lerp(green, 1.9, 0.25) + MathUtil.lerp(green, 1.2, 0.75) * lie
                + (across > 0 ? 3.4 * Math.max(0, across - 0.22) : 0.6 * across) + 0.4 * MathUtil.smoothstep(0.4, 1.1, steep) + 0.5 * green * MathUtil.smoothstep(0.2, 0.55, vale);
        // (Only where all of this is very low does the land beside the river stand under water.)
        return rise >= 0.1 ? rise : Math.min(0.1, rise + 0.7);
    }

    /**
     * The bed of a river with its bars, where it is {@code bk} without them under water at {@code bs}.
     * {@code u} runs across the channel from -1 to 1, {@code sk} is its deepest line, {@code turn}
     * how much of a point bar lies here (see {@link RiverPiece#bar}).
     */
    double bars(double x, double z, double bk, double bs, double bw, double bend, double sk, double u, double turn) {
        // Sand and gravel bars on the inner side, here and there above the water;
        // in a real bend always (a point bar), on small rivers just under it.
        double patch = MathUtil.smoothstep(0.25, 0.6, hub.channels.grains(x + 5500, z - 7700, 1.5 * bw)), inner = MathUtil.smoothstep(0.25, 0.6, Math.abs(bend));
        // (In tongues, here half across the river and there none: a strip of one width was a kerb.)
        double tongue = 0.4 * bedNoise.sample(x / 19 - 33.8, z / 19 + 4.9) + 0.1 * bedNoise.sample(x / 7 + 2.6, z / 7 - 13.2);
        double bar = Math.max(patch, inner)
                * MathUtil.smoothstep(0.3, 0.75, (sk >= 0 ? -u : u) + tongue)
                // only where the deep line is clearly on one side: no bar
                // jumping across the channel where it changes sides
                * MathUtil.smoothstep(0.06, 0.18, Math.abs(sk));
        // (All of them under the water. What comes out of it is the one crescent below: scraps of land beside that looked like dirt.)
        bk = Math.max(bk, MathUtil.lerp(bar, bk, bs - 1.1));
        double size = Math.abs(turn);
        if (size < 0.01) return bk;
        // The point bar of a big river: a crescent as wide as a good part of the channel, low and
        // bare at the water, a little higher behind, where the bank takes it up (see {@link Channels#valleySide}).
        // (All of it by degrees from its tip on: where it began at a certain size there was a straight step across the river.)
        double full = MathUtil.smoothstep(0, 0.35, size), in = turn > 0 ? -u : u, edge = barEdge(size) + 0.13 * full * hub.channels.grains(x - 1710, z + 4090, 0.8 * bw + 6);
        // From its water line it goes down under the water one block in three.
        double up = (in - edge) * 0.5 * bw;
        return Math.max(bk, Math.floor(bs + 1e-4) + 0.35 + (up > 0 ? barTop(up, bw) : MathUtil.lerp(full, 2.5, 0.34) * up));
    }

    /** Where across the channel (-1 to 1) a point bar of this size begins. */
    static double barEdge(double size) {
        return 1.02 - Math.pow(size, 0.8);
    }

    /** How high it stands so many blocks from its water line, over its edge there: a level belt of sand, the wider the river, then a block up to the grass. */
    static double barTop(double up, double w) {
        return Math.min(1.1, 0.65 * up / (2.6 + 0.1 * w));
    }

    /**
     * Beside some winding reaches lies an old arm: the crescent of a bend that the river has cut off, with
     * still water at the river's level. On the outer side of the river's bend, where its own next bends turn away.
     */
    void leaveArm(RiverPiece p, long n, double w, long hash) {
        double cx = p.x[p.segs / 2], cz = p.z[p.segs / 2];
        double own = Hash.unit(Hash.mix(hash + 41));
        if (own > MathUtil.lerp(hub.courses.mood(cx, cz), 0.02, 0.13)) return;
        // (Never by two pieces in a row: such arms ran into each other.)
        for (long o : new long[]{hub.drainage.next(n), hub.courses.mainUpstream(n)}) {
            if (o != NONE && Hash.unit(Hash.mix(Hash.mix(o ^ seed ^ 0x3EA7DE55L) + 41)) < own) return;
        }
        double level = Math.floor(p.surface(0, 0, false) + 1e-4);
        if (level != Math.floor(p.surface(0.999, 0, false) + 1e-4)) return;
        int m = p.segs / 2;
        double vx = p.x[m + 1] - p.x[m - 1], vz = p.z[m + 1] - p.z[m - 1], l = Math.hypot(vx, vz);
        if (l < 1e-6) return;
        boolean left = Math.abs(p.k[m]) * w > 0.06 ? p.k[m] < 0 : Hash.unit(Hash.mix(hash + 42)) < 0.5;
        if (hub.courses.room(n, left) < 0.25) return;
        double ux = (left ? -vz : vz) / l, uz = (left ? vx : -vx) / l, turn = 0.7 * (Hash.unit(Hash.mix(hash + 43)) - 0.5);
        double r = Math.min(46, w * (0.85 + 0.9 * Hash.unit(Hash.mix(hash + 44))) + 4), half = 0.5 * w * (0.34 + 0.24 * Hash.unit(Hash.mix(hash + 45))) + 0.8;
        double open = 1.5 + 0.7 * Hash.unit(Hash.mix(hash + 46)), loop = 0.8 + 0.7 * Hash.unit(Hash.mix(hash + 48)), lean = 0.9 * (Hash.unit(Hash.mix(hash + 49)) - 0.5);
        double cos = Math.cos(turn), sin = Math.sin(turn), dirX = ux * cos - uz * sin, dirZ = ux * sin + uz * cos;
        // Land lies between the river and the nearer end of the arm.
        double end = loop * r * Math.cos(open), away = 0.75 * w + 3 + 0.1 * r + 6 * Hash.unit(Hash.mix(hash + 47)) - end * (cos - lean * sin) + r * Math.sin(open) * Math.abs(sin);
        double ax = cx + ux * away, az = cz + uz * away;
        // (Only in the level land by the river: no pit in a hillside, nor a pond over lower ground.)
        TerrainEngine.Column c = new TerrainEngine.Column();
        for (int q = -1; q <= 1; q++) {
            double a = loop * r * Math.cos(1.2 * q), b = r * Math.sin(1.2 * q) + lean * a, px = ax + a * dirX - b * dirZ, pz = az + a * dirZ + b * dirX;
            double land = Math.max(hub.falls.groundAt(px, pz, c), hub.drainage.sediment(id((int) Math.round(px / G), (int) Math.round(pz / G)))) - level;
            if (land < 1 || land > 9) return;
        }
        p.arm = new double[]{ax, az, r, half, open, dirX, dirZ, level, loop, lean};
    }

    /**
     * Beside some level reaches of a river a side arm leaves it and comes back further down, around a low island. It is laid
     * along the river itself: where it leaves (blocks along the river), how long, how far out (its sign is the side), half its width, its level.
     */
    void branch(RiverPiece p, long n, double w, long hash) {
        if (p.arm != null || p.dry || p.trib || p.spring || p.coastal || p.sea || p.falls() || !Double.isNaN(p.lakeAt) || w < 6) return;
        double cx = p.x[p.segs / 2], cz = p.z[p.segs / 2], own = Hash.unit(Hash.mix(hash + 71)), all = p.way[p.segs];
        if (own > MathUtil.lerp(hub.courses.mood(cx, cz), 0.2, 0.55) * MathUtil.smoothstep(5, 9, w)) return;
        double level = Math.floor(p.surface(0, 0, false) + 1e-4);
        if (level != Math.floor(p.surface(0.999, 0, false) + 1e-4)) return;
        double half = 0.5 * w * (0.26 + 0.2 * Hash.unit(Hash.mix(hash + 72))) + 0.9, gap = 5 + 0.45 * w + (4 + 0.4 * w) * Hash.unit(Hash.mix(hash + 73));
        double out = 0.5 * w + gap + half, len = Math.min(0.8 * all, (4.2 + 2.6 * Hash.unit(Hash.mix(hash + 74))) * out), from = 0.1 * all + (0.8 * all - len) * Hash.unit(Hash.mix(hash + 75));
        if (len < 3.4 * out) return;
        for (int go = 0; go < 2; go++) {
            double side = Hash.unit(Hash.mix(hash + 76)) < 0.5 == (go == 0) ? out : -out;
            if (hub.courses.room(n, side > 0) >= 0.25 && level(p, from, len, side, level)) {
                p.branch = new double[]{from, len, side, half, level};
                return;
            }
        }
    }

    /** Whether the land under such an arm is level enough for it, and the river does not bend so hard there that the arm would fold. */
    private boolean level(RiverPiece p, double from, double len, double side, double level) {
        TerrainEngine.Column c = new TerrainEngine.Column();
        for (int q = 0; q <= 8; q++) {
            double tg = p.tg(from + len * q / 8) * p.segs;
            int k = (int) MathUtil.clamp(tg, 0, p.segs - 1);
            double vx = p.x[k + 1] - p.x[k], vz = p.z[k + 1] - p.z[k], l = Math.max(1e-9, Math.hypot(vx, vz)), t = tg - k;
            if (p.k[k] * side > 0.55 || p.k[k] * side < -0.9) return false;
            for (double off : new double[]{side * Math.sin(Math.PI * q / 8), 1.35 * side * Math.sin(Math.PI * q / 8)}) {
                double px = p.x[k] + t * vx - vz / l * off, pz = p.z[k] + t * vz + vx / l * off;
                double land = Math.max(hub.falls.groundAt(px, pz, c), hub.drainage.sediment(id((int) Math.round(px / G), (int) Math.round(pz / G)))) - level;
                if (land < 0.6 || land > 8) return false;
            }
        }
        return true;
    }

    /** How high the land stands at a column by such an arm, or positive infinity far from it: its bed, its edge, a low island and a gentle outer side. */
    double besideBranch(RiverPiece p, double x, double z) {
        double[] b = p.branch;
        double far = Math.abs(b[2]) * 1.4 + 40, best = 1e18, along = 0, across = 0;
        for (int k = 0; k < p.segs; k++) {
            if (p.way[k + 1] < b[0] - 12 || p.way[k] > b[0] + b[1] + 12) continue;
            double vx = p.x[k + 1] - p.x[k], vz = p.z[k + 1] - p.z[k], l2 = Math.max(1e-9, vx * vx + vz * vz), t = MathUtil.clamp(((x - p.x[k]) * vx + (z - p.z[k]) * vz) / l2, 0, 1);
            double ox = x - p.x[k] - t * vx, oz = z - p.z[k] - t * vz, d = ox * ox + oz * oz;
            if (d >= best) continue;
            best = d;
            along = p.way[k] + t * Math.sqrt(l2);
            across = Math.sqrt(d) * Math.signum(vx * oz - vz * ox);
        }
        if (best > far * far) return Double.POSITIVE_INFINITY;
        double q = MathUtil.clamp((along - b[0]) / b[1], 0, 1), wave = bedNoise.sample(x / 31 + 7.7, z / 31 - 21.4), other = bedNoise.sample(x / 11 - 3.1, z / 11 + 9.6);
        // (It wavers like any river, and its banks are not parallel.)
        double middle = b[2] * Math.pow(Math.sin(Math.PI * q), 0.8) * (1 + 0.13 * wave), lean = b[2] * Math.PI / b[1] * Math.cos(Math.PI * q);
        double e = Math.abs(across - middle) / Math.sqrt(1 + lean * lean) - b[3] * (1 + 0.3 * other + 0.15 * wave);
        if (along <= b[0] || along >= b[0] + b[1]) e = Math.hypot(Math.max(0, e), Math.min(Math.abs(along - b[0]), Math.abs(along - b[0] - b[1])));
        boolean island = Math.abs(across) < Math.abs(middle) && across * middle > 0;
        return b[4] + (e < 0 ? Math.max(-0.9 - 0.35 * b[3], 0.6 * e - 0.15) : 0.15 + 0.14 * Math.min(e, 3) + (island ? 0.08 : 0.4) * Math.max(0, e - 3)) + towards(far - Math.sqrt(best));
    }

    /** How high the land stands at a column by an old arm (see {@link #leaveArm}): its bed, its edge, then a gentle side. */
    double besideArm(double[] arm, double x, double z) {
        double dx = x - arm[0], dz = z - arm[1], r = arm[2], open = arm[4];
        double left = 2.4 * r + 45 - Math.hypot(dx, dz);
        if (left < 0) return Double.POSITIVE_INFINITY;
        // (Every loop is long or short, leans to one side and wavers: drawn with compasses they looked made.)
        double size = 2.6 * r, wave = bedNoise.sample(x / size + 14.6, z / size - 88.1), other = bedNoise.sample(x / size - 41.3, z / size + 27.9);
        dx += 0.3 * r * wave;
        dz += 0.3 * r * other;
        double out = arm[5] * dx + arm[6] * dz, a = out / arm[8], b = arm[5] * dz - arm[6] * dx - arm[9] * out, l = Math.hypot(a, b);
        double at = Math.atan2(b, a), end = MathUtil.clamp(at, -open, open), e;
        if (at == end) {
            e = Math.abs(l - r) - arm[3] * Math.sqrt(1 - at * at / (open * open)) * (1 + 0.4 * wave - 0.25 * other);
        } else {
            e = Math.hypot(a - r * Math.cos(end), b - r * Math.sin(end));
        }
        return arm[7] + (e < 0 ? Math.max(-1.4, 0.45 * e - 0.15) : 0.15 + 0.12 * Math.min(e, 3) + (l < r ? 0.1 : 0.42) * Math.max(0, e - 3)) + towards(left); // (Low and level inside.)
    }

    /** What comes on top of such a side in the last blocks before it is no longer looked at: into high land it ended there with a wall drawn with compasses. */
    private static double towards(double left) {
        double near = Math.max(0, 32 - left);
        return 0.07 * near * near;
    }

    /** How far a river of width w may run in a hollow with sides of grass (see {@link #rounded}), 0..1: small and middle ones in green, gentle country. */
    static double hollow(double w, double green, double steep) {
        return MathUtil.smoothstep(3.2, 5.5, w) * (1 - MathUtil.smoothstep(18, 30, w)) * MathUtil.smoothstep(0.3, 0.6, green) * (1 - MathUtil.smoothstep(0.35, 0.7, steep));
    }

    /** The side of such a hollow, {@code foot} blocks up from its foot: steepest there, rounding off into land {@code high} blocks above. */
    static double rounded(double foot, double high) {
        return high <= 0 ? 0 : Math.min(5, 0.8 * high) * (1 - Math.exp(-foot / 6));
    }

    /** Width of the level ground on either side of a river: wide in wet lowlands. */
    static double floodplain(double w, double steep, double damp) {
        return Math.min(MathUtil.clamp(w * 0.6, 2, 70) * (1 + 1.6 * damp) + 3 * damp, Math.min(70, 10 + 0.7 * w)) / (1 + 2 * steep);
    }

    /** Whether all of block b of a piece lies further away than the piece reaches (by a little more, for rounding). */
    static boolean beyond(RiverPiece p, int b, double x, double z) {
        double ex = Math.max(0, Math.max(p.bx0[b] - x, x - p.bx1[b])), ez = Math.max(0, Math.max(p.bz0[b] - z, z - p.bz1[b]));
        return ex * ex + ez * ez > (p.reach + 0.01) * (p.reach + 0.01);
    }

    /**
     * The lowest valley wall any segment of block b of piece p could give the column at x, z
     * (land level {@code land}), or minus infinity where the block may reach the channel.
     * Mirrors the valley wall in {@link Channels#valleySide} with each term at its most favourable.
     */
    static double wallBound(RiverPiece p, int b, double x, double z, double land, double spur, double fray, double broad, double cap, double free) {
        double ex = Math.max(0, Math.max(p.bx0[b] - x, x - p.bx1[b])), ez = Math.max(0, Math.max(p.bz0[b] - z, z - p.bz1[b]));
        double dm = Math.sqrt(ex * ex + ez * ez), half = p.bw[b] * 0.5 + LakeShores.ragSize(p.bw[b] * 0.5) + (p.bw[b] < 9 ? 1.1 : 0);
        if (dm < half) return Double.NEGATIVE_INFINITY;
        if (dm >= p.reach) return Double.POSITIVE_INFINITY;
        double floodMax = floodplain(p.bw[b], p.steep, p.bDamp[b]) * 1.8 * Math.max(broad, broadness(broad, p.bw[b])) + (p.seep == null ? 0 : LakeShores.SEEP * (1 + p.niche));
        double climbMin = Math.max(p.steep, (land - p.bankTop - 1) / (VALLEY_CLIMB + 3 * p.bw[b]));
        // (By falls only so far out that their rock no longer has a say: see broken and close there. The banks may lie a little over the top there.)
        boolean falls = p.falls();
        if (falls) {
            if (dm - half < 31) return Double.NEGATIVE_INFINITY;
            climbMin = Math.max(p.steep, (land - p.bankTop - 5) / (VALLEY_CLIMB + 3 * p.bw[b]));
        }
        double edgeMin = Math.max(0, dm - (p.reach - p.rim));
        double foot = Math.max(0, dm - half - floodMax + (p.seep == null ? spur * p.spurs + fray : Math.min(0, spur) * p.spurs + Math.min(0, fray)));
        double least = falls ? Math.min(p.bBank[b], p.bEven[b]) - 1 : LakeShores.atMost(p.bBank[b], cap, free);
        double low = least + p.bRise[b] + Channels.upFrom(foot) * climbMin + 0.03 * edgeMin * edgeMin;
        // (The slipped turf beside a brook: see slumped.)
        return p.bw[b] < 9 && dm - half < 14 ? Math.min(low, least - 1.8 + 0.75 * Math.max(0, dm - half - 3)) : low;
    }
}
