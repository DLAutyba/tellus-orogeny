package dev.tellus.engine;

import static dev.tellus.engine.RiverNodes.*;

import java.util.Arrays;
import java.util.List;

/** The rivers at one column: bed, bars, banks and the sides of the valley. */
final class Channels {
    private final Hydrology hub;
    private final Noise bedNoise;

    Channels(Hydrology hub) {
        this.hub = hub;
        this.bedNoise = hub.bedNoise;
    }

    /** The step before the last: the channels, banks and valleys of the rivers. (levees gets the bank of every piece.) */
    void rivers(double x, double z, double h, double detail, List<RiverPiece> pieces, double[] near, int[] nearK, double[] levees, Lake wet, double preRiver, Water out) {
        // Rivers, segment by segment: each segment has its own channel and valley, and the ground
        // is their smooth minimum. (Taking only the nearest point would jump inside bends.)
        // Water in a channel: each piece's own (from its nearest segment). Where the channels of
        // two rivers overlap at a confluence, the bigger river's water: the tributary ends at its
        // bank in one clean line, no patchwork of two levels. (Equal rivers: the lower water.)
        out.hollow = 0;
        out.apron = 0;
        double channel = Double.NaN, channelW = 0, riverW = 0;
        double riverDist = out.riverDist, rag = out.rag, wetDist = out.wetDist, lakeOff = out.lakeOff;
        double bed = Double.POSITIVE_INFINITY, dryTop = Double.POSITIVE_INFINITY;
        // Per piece: its lowest shape here and its highest levee. A levee may not rise above
        // another river's shape, or a higher stream would wall off a lower one.
        double shape1 = Double.POSITIVE_INFINITY, shape2 = Double.POSITIVE_INFINITY;
        int shape1Of = -1, pieceIndex = -1;
        // The lowest valley wall of all segments. Blending the ground with each segment in turn
        // would sink the floodplain below every wall where many segments are equally near (in a
        // bend, at a confluence): a trench behind a ridge along the river.
        double wallMin = Double.POSITIVE_INFINITY, valleyOff = 1e9, arm = 99;
        out.sideLie = out.stray = Double.NaN;
        Arrays.fill(out.grain, Double.NaN);
        // Next to a river the walls step with its falls; further out they follow the even slope,
        // so a fall makes a cliff around itself, not a scarp across the whole valley.
        double evenOut = MathUtil.smoothstep(6, 46, riverDist);
        // How high the land beside the water stands differs from place to place, here by a block or two.
        double lie = 0;
        // Valley sides are not a copy of the river's course at a fixed distance: spurs reach towards
        // the water, hollows cut back between them (here in blocks, positive: the side is closer).
        double spur = 0;
        // Nor has the level strip by the water one width: here the slope begins right at the edge,
        // there a small meadow lies between them.
        double broad = 1;
        // Some stretches run in a hollow: the slope begins at the water and rounds off into the meadow.
        double open = 0;
        if (riverDist < 170) {
            open = MathUtil.smoothstep(-0.12, 0.22, bedNoise.sample(x / 390 + 52.4, z / 390 - 71.6));
            spur = 9 * bedNoise.sample(x / 71 - 23.6, z / 71 + 15.8) * MathUtil.smoothstep(170, 120, riverDist) * MathUtil.smoothstep(0.5, 6, riverDist);
            broad = 1 + MathUtil.clamp(2.6 * bedNoise.sample(x / 52 - 14.2, z / 52 + 63.7) + 1.2 * bedNoise.sample(x / 21 + 39.9, z / 21 - 5.6), -0.9, 1.6)
                    * MathUtil.smoothstep(170, 120, riverDist);
            double low = 2.2 * bedNoise.sample(x / 210 + 31.3, z / 210 - 12.9);
            lie = (low + 1.2 * bedNoise.sample(x / 63 - 7.1, z / 63 + 44.4))
                    * MathUtil.smoothstep(170, 90, riverDist);
            // (Not where the land lies so low that the river floods it. By the large waves of the land alone: over a short way the side would stand up as a fold.)
            open *= MathUtil.smoothstep(-1.5, -0.2, low);
        }
        out.evenOut = evenOut;
        out.lie = lie;
        out.atX = x;
        out.atZ = z;
        out.layers = Double.NaN;
        out.inCanyon = false;
        out.fallen = Double.NEGATIVE_INFINITY;
        // (And on every side small folds, steep or not: without them it came down in even steps, like a staircase.)
        out.fray = riverDist >= 300 ? 0 : (4.6 * bedNoise.sample(x / 24 + 8.8, z / 24 - 37.3) + 1.8 * bedNoise.sample(x / 9.5 - 4.4, z / 9.5 + 27.9))
                * MathUtil.smoothstep(300, 240, riverDist) * MathUtil.smoothstep(1, 9, riverDist);
        // (Each side of a brook its own: one noise for both, four blocks apart, made two equal banks.)
        out.tuft = riverDist > 14 ? 0 : 1.7 * bedNoise.sample(x / 23 - 3.9, z / 23 + 6.2);
        out.nook = riverDist > 14 ? 0 : 1.6 * bedNoise.sample(x / 7 - 18.9, z / 7 + 40.3);
        out.tuft2 = riverDist > 14 ? 0 : 1.7 * bedNoise.sample(x / 23 + 47.3, z / 23 - 58.8);
        out.spur = spur;
        out.broad = broad;
        out.open = open;
        // (Its river's level, and the lowest wall of a river at another level.)
        double wallLevel = 0, otherMin = Double.POSITIVE_INFINITY, otherLevel = 0;
        int nearIndex = -1;
        for (RiverPiece p : pieces) {
            pieceIndex++;
            levees[pieceIndex] = Double.NEGATIVE_INFINITY;
            double shape = Double.POSITIVE_INFINITY;
            double nearD = near[pieceIndex * 3], nearS = near[pieceIndex * 3 + 1], nearHalf = near[pieceIndex * 3 + 2];
            if (nearD >= p.reach) continue;
            nearIndex++;
            boolean falls = p.falls();
            // A river comes down to its lake before the shore, in rapids that get gentler towards
            // it, instead of ending over the lake as a step.
            double lakeCap = Double.POSITIVE_INFINITY, lakeFree = 0, bankCap = lakeCap, bankFree = 0;
            if (wet != null && !falls && p.lakeCap == null && p.lakeAt == Math.floor(wet.water)) {
                double off = Math.max(0, wetDist - LAKE_REACH);
                lakeCap = p.lakeAt + LakeShores.overLake(off);
                lakeFree = LakeShores.freeOfLake(off, lakeOff);
                nearS = LakeShores.atMost(nearS, lakeCap, lakeFree);
                // (The banks hold the pool a little further up: see ledge.)
                bankCap = p.lakeAt + LakeShores.overLake(off + RiverPiece.LAG);
                bankFree = LakeShores.freeOfLake(off + RiverPiece.LAG, lakeOff);
            }
            int segs = p.segs;
            double pool = p.pool ? hub.shores.poolShore(x, z) : 1;
            double pieceDist = Double.MAX_VALUE, pieceWater = Double.NaN, pieceW = 0, pieceBed = Double.POSITIVE_INFINITY, pieceDeep = Double.POSITIVE_INFINITY, pieceSea = -1e9, pieceAcross = 0;
            int pieceSlide = 8, pieceHollow = 0, pieceApron = 0;
            double crag = falls ? hub.falls.crag(x, z) : 0;
            if (p.boggy) out.loose = 1 - MathUtil.smoothstep(0.2, 0.6, 2.9 * Surface.islands(0x960FEL, x, z, 85) - 0.7); // (see moisten)
            if (falls) out.cleft = MathUtil.clamp(0.5 + 1.2 * bedNoise.sample(x / 22 + 8.2, z / 22 - 44.6), 0, 1);
            double nearRise = 1, nearCalm = 0, nearSmall = 0, nearLedge = 0, nearAbove = -1e9;
            // Far parts of a long piece cannot shape this column: blocks of segments whose lowest
            // possible wall is no lower than a wall already found are skipped (the result is
            // exactly the same, only cheaper). The nearest block goes first to find that wall.
            int first = nearK[pieceIndex] / RiverPiece.B;
            double pieceWallMin = Double.POSITIVE_INFINITY;
            for (int it = -RiverPiece.B; it < segs; it++) {
                int k;
                if (it < 0) {
                    k = first * RiverPiece.B + it + RiverPiece.B;
                    if (k >= segs) continue;
                } else {
                    k = it;
                    int b = k / RiverPiece.B;
                    if (b == first) continue;
                    // (All of it further away than the river reaches: each of its segments would be passed over below.)
                    if (k % RiverPiece.B == 0 && Mouths.beyond(p, b, x, z)) {
                        it += RiverPiece.B - 1;
                        continue;
                    }
                    if (k % RiverPiece.B == 0 && pieceWallMin < Double.POSITIVE_INFINITY && Mouths.wallBound(p, b, x, z, h - detail, spur, out.fray, broad, bankCap, bankFree) >= pieceWallMin) {
                        it += RiverPiece.B - 1;
                        continue;
                    }
                }
                double ax = p.x[k], az = p.z[k], vx = p.x[k + 1] - ax, vz = p.z[k + 1] - az;
                double len2 = vx * vx + vz * vz;
                double tRaw = len2 == 0 ? 0 : ((x - ax) * vx + (z - az) * vz) / len2;
                double t = MathUtil.clamp(tRaw, 0, 1);
                double qx = ax + t * vx - x, qz = az + t * vz - z;
                double d = Math.sqrt(qx * qx + qz * qz);
                if (d >= p.reach) continue;
                double tg = (k + t) / segs;
                // Behind the start of a segment the banks follow the river further upstream: the
                // segment below a fall must not carve its lower valley back past the lip.
                double tgBack = (k + Math.min(t, tRaw)) / segs;
                double bw = p.wide(k, t);
                if (p.pool) bw *= LakeShores.poolAt(pool, d, 0.5 * bw);
                if (p.squared()) {
                    tg = p.square(tg, x, z, d, 0.5 * bw);
                    tgBack = Math.min(tgBack, p.square(tgBack, x, z, d, 0.5 * bw));
                }
                double bay = hub.shores.brookBay(x, z, d, bw * 0.5), half = falls ? p.basin(tg, bw * 0.5, crag) + (bay == 0 ? 0 : p.bays(tg) * bay) : LakeShores.ragged(rag * p.frayed(), d, bw * 0.5) + p.worn(tg) + (bay == 0 ? 0 : p.bays(tg) * bay);
                double bank = LakeShores.atMost(p.bank(tgBack), bankCap, bankFree);
                // How sharply the river bends here, -1..1 (positive: turning towards the side
                // where (v x q) >= 0 is the outer bank).
                // (Streams under ~6 blocks keep a plain bed: there the difference would not show,
                // and a stretched shallow side would leave their edges dry.)
                double bend = MathUtil.clamp(MathUtil.lerp(t, p.k[k], p.k[k + 1]) * bw * 1.6, -1, 1) * MathUtil.smoothstep(4, 8, bw);
                // (Its banks do know the bend: high outside, low inside.)
                double turn = bw < 8 && !p.dry ? brookBend(p, k, t, bw) * p.free(tg) : bend;
                // (Where a brook thins out to nothing above its source there is no water: it would
                // stand in single blocks.)
                boolean bed1 = d < half && half >= 0.72;
                double cross = vx * qz - vz * qx; // positive on one side of the river, negative on the other
                if (bed1 && p.dry) {
                    // A dry bed: level ground where the water would stand, with a bar here and there.
                    double bs = Math.floor(LakeShores.atMost(p.surface(tg, d, true), lakeCap, lakeFree) + 1e-4) + 0.05;
                    if (bedNoise.sample(x / 9 + 3.3, z / 9 - 8.1) > 0.6) bs++;
                    dryTop = Math.min(dryTop, bs);
                    shape = Math.min(shape, bs);
                } else if (!bed1 && p.margin != null && d < half + MathUtil.lerp(t, p.margin[k], p.margin[k + 1])) {
                    // Beside a trickle that comes out of a dry bed or sinks into one: that bed.
                    double bs = Math.floor(LakeShores.atMost(p.surface(tg, d, true), lakeCap, lakeFree) + 1e-4) + 0.05;
                    dryTop = Math.min(dryTop, bs);
                    shape = Math.min(shape, bs);
                } else if (bed1) {
                    double bk = channelBed(x, z, p, k, t, tg, d, half, bw, bend, cross, preRiver, lakeCap, lakeFree, out), bs = out.bedWater;
                    // (By a fall only the nearest part of the river makes the bed: the part below it would dig out the one above.)
                    // (Elsewhere the deepest of all its parts, each under its own water: past a step of the water the bar down there cut a creek into the one above.)
                    if (!falls) pieceDeep = Math.min(pieceDeep, bk - Math.floor(bs + 1e-4));
                    if (falls && d < pieceDist) pieceBed = bk;
                    shape = Math.min(shape, bk);
                    if (d < pieceDist) {
                        pieceDist = d;
                        pieceWater = bs;
                        pieceW = bw;
                        pieceSea = p.coastal ? (tg - p.coastTg) * p.length : -1e9;
                        pieceAcross = d / half;
                        pieceSlide = out.bedSlide;
            pieceHollow = out.bedHollow;
                        pieceApron = out.bedApron;
                    }
                    riverW = Math.max(riverW, bw);
                } else {
                    double wall = valleySide(p, k, t, tgBack, d, half, bw, turn, cross, len2, bank, crag, h, detail, preRiver, out);
                    double water = out.sideWater;
                    if (k == nearK[pieceIndex]) {
                        nearRise = out.rise;
                        nearCalm = out.calm;
                        nearSmall = out.small;
                        // (And never under the water right above it, or that would stand open over the grass.)
                        nearLedge = Math.max(water, Math.floor(p.surface(Math.max(0, tgBack - 1.2 / Math.max(1, p.length)), 0, true) + 1e-4)) + 0.2;
                        if (p.falls()) nearAbove = Math.floor(p.surface(Math.max(0, tgBack - 3 / Math.max(1, p.way[p.segs])), 0, true) + 1e-4) + 0.2;
                    }
                    if (wall < wallMin) {
                        if (water != wallLevel) {
                            otherMin = wallMin;
                            otherLevel = wallLevel;
                        }
                        wallMin = wall;
                        wallLevel = water;
                    } else if (water != wallLevel && wall < otherMin) {
                        otherMin = wall;
                        otherLevel = water;
                    }
                    pieceWallMin = Math.min(pieceWallMin, wall);
                    shape = Math.min(shape, wall);
                }
            }
            for (int more = 0; more < 2; more++) {
                double wall, water;
                if (more == 0) {
                    if (p.axis == null) continue;
                    double off = p.outside(x, z), land = Math.max(h - detail, preRiver), known = Math.max(wallMin, wallLevel) + 2, low = Math.min(p.lowest, lakeCap);
                    // (Hills stand back up to 256 blocks from it. And it may be that another valley, nearer than this, goes lower here in any case.)
                    if (off > 256) continue;
                    off = p.nearest(x, z, out);
                    if (off >= Math.max(12, valleyOff)) {
                        double free = off - p.runUp(Math.min(known, land + 4) - low, land - low);
                        if (free > p.sway || free > 0 && free > -hub.reaches.sway(p, x, z, out)) continue;
                    }
                    double away = nearD - nearHalf, stray = hub.shores.astray(x, z, away, out), far = MathUtil.smoothstep(3, 24, away), calm = MathUtil.lerp(far, nearCalm, 1);
                    double[] plain = out.plain;
                    p.lay(x + stray * p.leadX, z + stray * p.leadZ, plain);
                    double level = p.stepAt == null || p.stepAt.length == 0 || p.falls() ? nearS : LakeShores.atMost(p.bank(out.nearAt[pieceIndex] + stray / p.way[segs]), lakeCap, lakeFree);
                    level = MathUtil.lerp(far, level, LakeShores.atMost(plain[0], lakeCap, lakeFree));
                    water = Math.floor(level + 1e-4);
                    double rise = MathUtil.lerp(calm, RiverPiece.RAPIDS_BANK, RiverLevels.boggy(MathUtil.clamp(Mouths.bankRise(Math.min(1, plain[1]), lie, 0, p.steep, plain[2]), 0.1, 3), plain[1], p.boggy ? lie + 1.6 * out.loose : lie));
                    wall = hub.reaches.valleyAround(p, x, z, MathUtil.lerp(calm, level, water) + rise, land, known, out);
                    out.nearRiver[5 * nearIndex + 3] = out.beyond;
                    // (Meadows and green strips go by this level: that of the nearest point leaps, and gave them straight borders.)
                    out.nearRiver[5 * nearIndex + 4] = level;
                    if (nearD < p.reach - 120) valleyOff = Math.min(valleyOff, out.beyond);
                } else {
                    if (p.arm == null && p.branch == null) continue;
                    wall = p.arm != null ? hub.mouths.besideArm(p.arm, x, z) : hub.mouths.besideBranch(p, x, z);
                    water = p.arm != null ? p.arm[7] : p.branch[4];
                    // (A side arm is river like the rest of it, with its current; an old arm is still water.)
                    if (p.arm == null && wall < water && Double.isNaN(pieceWater)) {
                        pieceDist = 0;
                        pieceWater = water + 0.5;
                        pieceW = 2 * p.branch[3];
                        pieceSea = -1e9;
                        pieceAcross = 0.5;
                        pieceDeep = Math.min(pieceDeep, wall - water);
                        riverW = Math.max(riverW, pieceW);
                        shape = Math.min(shape, wall);
                        continue;
                    }
                    // (See the last line of besideArm: how far this column is from the water of the old arm.)
                    arm = Math.min(arm, (wall - water - 0.15) / 0.12);
                }
                if (wall < wallMin) {
                    if (water != wallLevel) {
                        otherMin = wallMin;
                        otherLevel = wallLevel;
                    }
                    wallMin = wall;
                    wallLevel = water;
                } else if (water != wallLevel && wall < otherMin) {
                    otherMin = wall;
                    otherLevel = water;
                }
                shape = Math.min(shape, wall);
            }
            // Where the river runs above the land around it (on its own deposits), a gentle
            // natural levee keeps the water in instead of a wall. Measured from the nearest
            // point only: on a steep stream the water upstream must not raise the banks here.
            if ((nearD >= nearHalf || nearHalf < 0.72) && nearD < p.reach && !p.dry) {
                // A broad, low natural levee: the bank sinks gently away from the river (about a
                // block in ten), not a narrow ridge with the land falling off right behind it.
                // (From the smooth edge: where the land has a point into the water, the bank is wider.)
                double e = Math.max(0, nearD - nearHalf - 4 - (falls ? 0 : LakeShores.point(rag, nearD, nearHalf)));
                // and ends within a dozen blocks (the low bank of a brook sooner)
                double wide = p.reach < REACH ? 4 : 10, past = Math.max(0, e - wide);
                double water = Math.floor(nearS + 1e-4);
                double crest = MathUtil.lerp(nearCalm, MathUtil.lerp(nearSmall, nearS + 0.45, Math.min(nearS + 0.45, nearLedge)), water + MathUtil.clamp(nearRise, 0.6, 1));
                // (Right beside a slope of water the bank holds the water a few blocks further up too.)
                if (nearD < nearHalf + 1.5) crest = Math.max(crest, nearAbove);
                double low = Math.max(0, e - wide - 0.5);
                levees[pieceIndex] = Math.max(crest - 0.1 * e - 0.004 * e * e - 0.15 * past * past,
                        MathUtil.lerp(nearCalm, crest - 1, water + 0.05) - 0.2 * low - 0.15 * low * low);
            }
            bed = Math.min(bed, pieceBed);
            if (!Double.isNaN(pieceWater)) {
                bed = Math.min(bed, Math.floor(pieceWater + 1e-4) + pieceDeep);
                // (Two parts of one river are never quite as wide as each other: a big one that comes down right after a node kept a round hill of the higher water there.)
                double alike = Math.max(1, 0.08 * channelW);
                if (Double.isNaN(channel) || pieceW > channelW + alike || (pieceW > channelW - alike && pieceWater < channel)) {
                    channel = pieceWater;
                    channelW = Math.max(channelW, pieceW);
                    out.slide = pieceSlide;
        out.hollow = pieceHollow;
                    out.apron = pieceApron;
                    out.seaward = pieceSea;
                    out.across = pieceAcross;
                }
            }
            if (shape < shape1) {
                shape2 = shape1;
                shape1 = shape;
                shape1Of = pieceIndex;
            } else if (shape < shape2) {
                shape2 = shape;
            }
        }
        if (Double.isNaN(channel)) out.seaward = -1e9;
        current(pieces, near, nearK, x, z, out);
        out.beside = Math.min(out.beside, arm);
        out.channel = channel;
        out.riverWidth = riverW;
        out.bed = bed;
        out.dryTop = dryTop;
        out.shape1 = shape1;
        out.shape2 = shape2;
        out.shape1Of = shape1Of;
        out.wallMin = wallMin;
        out.wallLevel = wallLevel;
        out.otherMin = otherMin;
        out.otherLevel = otherLevel;
    }

    /** The current of the river whose edge is nearest to a column, or in whose water it lies deepest: into power, flowX and flowZ of {@code out}. */
    private static void current(List<RiverPiece> pieces, double[] near, int[] nearK, double x, double z, Water out) {
        out.power = out.load = out.flowX = out.flowZ = 0;
        out.beside = 99;
        double least = 16;
        int of = -1;
        for (int i = 0; i < pieces.size(); i++) {
            double off = near[3 * i] - near[3 * i + 2];
            if (off >= least || pieces.get(i).dry) continue;
            least = off;
            of = i;
        }
        if (of < 0) return;
        RiverPiece p = pieces.get(of);
        int k = nearK[of];
        if (p.w[k] > 0) out.beside = least;
        double vx = p.x[k + 1] - p.x[k], vz = p.z[k + 1] - p.z[k], len2 = vx * vx + vz * vz;
        if (len2 == 0) return;
        double t = MathUtil.clamp(((x - p.x[k]) * vx + (z - p.z[k]) * vz) / len2, 0, 1), len = Math.sqrt(len2);
        out.power = MathUtil.lerp(t, p.power[k], p.power[k + 1]);
        out.load = MathUtil.lerp(t, p.load[k], p.load[k + 1]);
        out.flowX = vx / len;
        out.flowZ = vz / len;
    }

    /**
     * How far along segment k of its piece a column lies, 0..1, counted between the lines that halve the
     * angles at its ends. On the inner side of a bend the nearest point leaps from one segment to the next,
     * and the edge of a point bar became a comb.
     */
    private static double between(RiverPiece p, int k, double x, double z, double cross) {
        double vx = p.x[k + 1] - p.x[k], vz = p.z[k + 1] - p.z[k], len2 = vx * vx + vz * vz;
        if (len2 == 0) return 0;
        double from = 0, to = 1;
        if (k > 0) from = Math.max(0, -cross * halfTurn(p.x[k] - p.x[k - 1], p.z[k] - p.z[k - 1], vx, vz)) / len2;
        if (k + 2 <= p.segs) to = 1 - Math.max(0, -cross * halfTurn(vx, vz, p.x[k + 2] - p.x[k + 1], p.z[k + 2] - p.z[k + 1])) / len2;
        return MathUtil.clamp((((x - p.x[k]) * vx + (z - p.z[k]) * vz) / len2 - from) / Math.max(0.05, to - from), 0, 1);
    }

    /**
     * Noise with grains about size blocks wide, for a size that changes along the river: a blend of fixed
     * sizes. (Dividing the coordinates by such a size tore the noise: far from the middle of the world the
     * least change of it leaps over whole grains, and the bed and the bars became rubble.)
     */
    double grains(double x, double z, double size) {
        double l = Math.log(Math.max(1, size)) / Math.log(2), k = Math.floor(l), t = l - k, f = 1 / (double) (1L << (int) k);
        double a = bedNoise.sample(x * f + 17.3 * k, z * f - 9.7 * k);
        if (t < 1e-6) return a;
        double b = bedNoise.sample(x * f * 0.5 + 17.3 * (k + 1), z * f * 0.5 - 9.7 * (k + 1));
        return (a + (b - a) * t) / Math.sqrt(t * t + (1 - t) * (1 - t));
    }

    /** The tangent of half the angle between two directions. */
    private static double halfTurn(double ax, double az, double bx, double bz) {
        return (ax * bz - az * bx) / Math.max(1e-9, Math.sqrt((ax * ax + az * az) * (bx * bx + bz * bz)) + ax * bx + az * bz);
    }

    /** How sharply a brook bends, -1..1, for its banks and its deep line. (For its size alone no bend of a narrow one would count.) */
    private static double brookBend(RiverPiece p, int k, double t, double bw) {
        double as = MathUtil.smoothstep(4, 8, bw);
        return MathUtil.clamp(MathUtil.lerp(t, p.k[k], p.k[k + 1]) * MathUtil.lerp(as, 10, bw) * 1.6, -1, 1) * MathUtil.lerp(as, MathUtil.smoothstep(2.4, 3.6, bw), 1);
    }

    /**
     * The bed of a brook in whole blocks: riffles one block deep, runs two, and here and there a pool of three with a shelf along its
     * edge; the deep line keeps to the outer bank. (By the fraction of the water's level single notches lay all over a flat floor.)
     */
    private double brookFloor(double x, double z, RiverPiece p, int k, double t, double bw, double u, double bs) {
        double n = bedNoise.sample(x / 26 + 61.4, z / 26 - 12.7), sk = MathUtil.clamp(0.6 * brookBend(p, k, t, bw) + 0.35 * bedNoise.sample(x / 34 - 27.7, z / 34 + 5.8), -0.6, 0.6);
        // (One depth right across a bed of three blocks: with a shelf of its own on each side it was chequered.)
        double rr = (u < sk ? (u - sk) / (1 + sk) : (u - sk) / (1 - sk)) * MathUtil.smoothstep(3.2, 4.2, bw);
        double deep = 1 + (0.3 + 0.8 * MathUtil.smoothstep(-0.3, -0.08, n) + 1.3 * MathUtil.smoothstep(0.12, 0.34, n)) * (1 - rr * rr);
        // (In a cave the water is shallow: two blocks of it looked black.)
        if (p.arch != null && k >= p.arch[0] - 3 && k <= p.arch[1] + 3) deep = Math.min(deep, 1.4);
        return Math.floor(bs + 1e-4) + 0.5 - (bw < 3.6 ? Math.min(deep, bw < 2.2 ? 1.4 : 2.4) : deep);
    }

    /** The bed of piece p under a column in its channel, by segment k. The water over it goes into bedWater of {@code out}. */
    private double channelBed(double x, double z, RiverPiece p, int k, double t, double tg, double d, double half, double bw, double bend, double cross,
                              double preRiver, double lakeCap, double lakeFree, Water out) {
        boolean falls = p.falls();
        if (p.bar != null) {
            t = between(p, k, x, z, cross);
            bend = MathUtil.clamp(MathUtil.lerp(t, p.k[k], p.k[k + 1]) * bw * 1.6, -1, 1) * MathUtil.smoothstep(4, 8, bw);
        }
        // Channel: parabolic bed under a flat water surface, deeper in plunge pools.
        double off = cross >= 0 ? d : -d, lip = falls ? p.lip(off, bw) : 0, bs = falls ? edge(p, tg, d, lip, off, k) : p.surface(tg, d, true), slope = bs;
        boolean toLake = bs > lakeCap;
        if (toLake) {
            slope = LakeShores.atMost(bs, lakeCap, lakeFree);
            bs = p.lakeAt + LakeShores.ledge(slope - p.lakeAt, out);
        }
        // A stream that crosses the beach before it joins its river comes down to the
        // sea's level by the shoreline, evenly along its lower half (no step above the sea).
        if (p.tribToSea > 0) bs -= p.tribToSea * MathUtil.clamp((tg - 0.5) / (p.coastTg - 0.5), 0, 1);
        double r = d / half;
        // Natural bed, not a clean trough: the deepest line wanders from bank to
        // bank, deep pools alternate with shallow riffles, and the floor is bumpy.
        double u = cross >= 0 ? r : -r; // across the channel, -1..1
        // In a bend the current scours the outer bank (deep, steep cut bank) and drops
        // sand on the inner one (a shallow point bar); on straight reaches the deep
        // line wanders on its own.
        double sk = MathUtil.clamp(0.3 * grains(x, z, 5 * bw + 24) * (1 - Math.abs(bend))
                + 0.6 * bend, -0.7, 0.7);
        double rr = u < sk ? (u - sk) / (1 + sk) : (u - sk) / (1 - sk);
        // (A strong current scours the bed, and unevenly: pools and riffles. A weak one fills it evenly with mud.)
        double power = MathUtil.lerp(t, p.power[k], p.power[k + 1]);
        double riffle = (bw < 5 ? 1 : 0.9 + 0.3 * power) + ((bw < 8 || falls ? 0.15 : 0.22) + 0.15 * power) * grains(x + 917, z - 331, 4 * bw + 18);
        double grain = 0.12 * bedNoise.sample(x * 0.09 + 17.3, z * 0.09 - 5.1) * Math.min(1, bw / 6) * (1 - r * r);
        double brook = bw < 8 && !p.dry && !p.sea && !p.coastal && !toLake ? p.free(tg) : 0;
        // A channel running out into the sea gets shallower towards its end, so it
        // merges into the sea floor instead of ending in a rounded pit.
        // (Only offshore: on land the river keeps its depth to the coast.)
        double offshore = MathUtil.smoothstep(-0.5, 1.5, EngineSettings.SEA_LEVEL - 1 - preRiver);
        double toSea = p.sea || p.coastal ? 1 - offshore * (1 - MathUtil.smoothstep(1.0, 0.55, tg)) : 1;
        // Across the beach the channel already shoals towards the sea floor (but keeps
        // some depth: it never dries before the sea).
        if (p.coastal) toSea *= 1 - 0.55 * MathUtil.smoothstep(30, 0, (p.coastTg - tg) * p.length);
        double bk = bs - (Streams.depth(bw) * riffle * (1 - rr * rr) + 0.6 - grain) * toSea;
        if (brook > 0) bk = MathUtil.lerp(brook * MathUtil.smoothstep(8, 6.5, bw), bk, brookFloor(x, z, p, k, t, bw, u, bs));
        // (Past the shoreline it soon ends on the sea floor: it went on under the sea as a ditch with steps for sides.)
        if (p.coastal && preRiver < bs) bk = MathUtil.lerp(MathUtil.smoothstep(0, 24 + 0.6 * bw, (tg - p.coastTg) * p.length), bk, Math.max(bk, preRiver));
        // (Always under the water's block: with a fractional level the 0.6 alone could
        // leave the channel's edge level with the water, a dry strip inside it.)
        bk = Math.min(bk, Math.min(bs - 0.6, Math.floor(bs) - 0.05)) - p.pool(tg, d, off) * MathUtil.smoothstep(1, 0.55, r); // (shallow at its sides: deep to the edge, it had pits between the rock and the shallows)
        if (p.eye > 0) bk -= p.eye * Math.max(0, 1 - Courses.half(x, z, p.x[p.segs / 2], p.z[p.segs / 2]) / Math.max(2, 0.4 * p.w[p.segs / 2]));
        if (!falls && (bw >= 14 || (bw >= 6 && Math.abs(bend) > 0.25))) bk = hub.mouths.bars(x, z, bk, bs, bw, bend, sk, u, p.bar == null ? 0 : MathUtil.lerp(t, p.bar[k], p.bar[k + 1]));
        if (falls && !toLake) bk = Math.max(bk, sill(p, tg, d, lip, off, bs, k));
        out.bedWater = bs;
        out.bedSlide = 8;
        out.bedApron = 0;
        out.bedHollow = falls && !toLake && d < half ? hollow(p, tg, d, lip, off, bs, k, r, 0.5 + 0.5 * grains(x + 71, z - 53, 9)) : 0;
        if (p.stepAt != null) {
            double sx = p.x[k + 1] - p.x[k], sz = p.z[k + 1] - p.z[k], l = Math.max(1e-9, Math.hypot(sx, sz)), pace = Math.max(Math.abs(sx), Math.abs(sz)) / l;
            int y = (int) Math.floor(bs);
            if (!toLake) {
                out.bedSlide = p.stand == null ? p.slide(p.way[k] + (tg * p.segs - k) * l, y, pace) : p.slide(p.along(tg), y, pace);
                // (The edge of a waterfall is no straight line: the water bends down where it really is.)
                for (int q = 1; falls && q < 8 - RiverPiece.BENT; q++) {
                    if (Math.floor(p.surface(Math.min(1, tg + q * pace / (l * p.segs)), d, true, lip, off)) >= y - 1) continue;
                    out.bedSlide = Math.min(out.bedSlide, RiverPiece.BENT + q);
                    break;
                }
                if (falls && d < half && p.slopes()) out.bedApron = apron(p, tg, d, lip, off, bs, k, pace, out.bedSlide < 8);
                // (Before a step of one block the bed lies under the lower water as well: a strip of its stone looked out between the two.)
                if ((!falls || brook > 0.5) && out.bedSlide < 8 && bk > y - 1.05 && Math.floor(p.surface(Math.min(1, tg + 1.6 * pace / (l * p.segs)), d, true) + 1e-4) == y - 1) bk = y - 1.05;
            } else if (y >= p.lakeAt) {
                // (By the lake it comes down with the shore. By how much on the last block:)
                double over = slope - p.lakeAt, part = over < 2 ? bs - y : (over - out.poolFrom) / (out.poolTo - out.poolFrom);
                int least = over >= 2 && out.poolFrom > 2 ? RiverPiece.BENT : 0;
                out.bedSlide = (int) MathUtil.clamp(least + Math.ceil(part * (8 - least)), 1, 8);
            }
        }
        return bk;
    }

    /**
     * The water at a column of a piece with waterfalls: over the edge or at its foot, never caught on the way down. (Where the line of the
     * fall ran right through a column its water stood halfway up, and single blocks of it stuck out of the sheet.)
     */
    private static double edge(RiverPiece p, double tg, double d, double lip, double off, int k) {
        double way = 1 / Math.max(1e-9, Math.hypot(p.x[k + 1] - p.x[k], p.z[k + 1] - p.z[k]) * p.segs);
        double here = p.surface(tg, d, true, lip, off), above = p.surface(Math.max(0, tg - way), d, true, lip, off), below = p.surface(Math.min(1, tg + way), d, true, lip, off);
        int y = (int) Math.floor(here), up = (int) Math.floor(above), down = (int) Math.floor(below);
        if (up - down < 4 || y >= up || y <= down) return here;
        return up - y <= y - down ? above : below;
    }

    /**
     * Below a step of a fall that comes down a slope the water runs out over the next few blocks, 4-3-2-1, instead of ending in a sharp edge:
     * how full the block on top of the still water is. Below a higher step it begins nearly full. Just before the next step only a little lies there.
     */
    private static int apron(RiverPiece p, double tg, double d, double lip, double off, double bs, int k, double pace, boolean last) {
        double way = pace / Math.max(1e-9, Math.hypot(p.x[k + 1] - p.x[k], p.z[k + 1] - p.z[k]) * p.segs);
        int y = (int) Math.floor(bs);
        for (int q = 1; q <= 5; q++) {
            int rise = (int) Math.floor(p.surface(Math.max(0, tg - q * way), d, true, lip, off) + 1e-4) - y;
            if (rise <= 0) continue;
            int n = Math.max(2, q);
            return Math.max(0, last ? rise > 1 ? 4 : 1 : rise > 1 ? 11 - 2 * n : 5 - n);
        }
        return 0;
    }

    /**
     * The hollow the falling water has worn into the rock behind it: under the last blocks of the bed before a sheer fall, highest right
     * behind the water and lower further in. Its floor and the last block of its air, see {@link #hollowFloor}; 0 where there is none.
     */
    private static int hollow(RiverPiece p, double tg, double d, double lip, double off, double bs, int k, double r, double rough) {
        double way = 1 / Math.max(1e-9, Math.hypot(p.x[k + 1] - p.x[k], p.z[k + 1] - p.z[k]) * p.segs), deep = (1.3 + 2.9 * rough) * MathUtil.smoothstep(1.15, 0.5, r) + 0.4;
        int above = (int) Math.floor(bs + 1e-4);
        for (int q = 1; q <= deep; q++) {
            int foot = (int) Math.floor(p.surface(Math.min(1, tg + q * way), d, true, lip, off) + 1e-4), tall = above - foot;
            if (tall < 5) {
                above = foot;
                continue;
            }
            int top = Math.min(above - 4, foot + 2 + (int) (0.55 * tall * (1 - (q - 1) / (deep + 0.5))));
            return top < foot + 2 ? 0 : foot + 2048 << 12 | top + 2048;
        }
        return 0;
    }

    static int hollowFloor(int hollow) {
        return (hollow >> 12) - 2048;
    }

    static int hollowTop(int hollow) {
        return (hollow & 4095) - 2048;
    }

    /** So many blocks before a waterfall the river gets shallow. */
    private static final int SILL = 9;

    /**
     * The least height of the bed on the way to a waterfall: the river runs out over a sill of rock, one block deep at its edge.
     * (At its full depth the water ended there like a wall of glass, four blocks thick.)
     */
    private static double sill(RiverPiece p, double tg, double d, double lip, double off, double bs, int k) {
        double way = 1 / Math.max(1e-9, Math.hypot(p.x[k + 1] - p.x[k], p.z[k + 1] - p.z[k]) * p.segs), y = Math.floor(bs);
        for (int q = 1; q <= SILL; q++) {
            if (Math.floor(p.surface(Math.min(1, tg + q * way), d, true, lip, off)) < y - 1) return y - 0.9 - 0.45 * Math.max(0, q - 2);
        }
        return Double.NEGATIVE_INFINITY;
    }

    /**
     * How high the side of the valley of piece p stands at a column beside its segment k. Into
     * {@code out} go the level of the water there (sideWater), how much higher the bank is (rise)
     * and whether the river keeps its level (calm).
     */
    private double valleySide(RiverPiece p, int k, double t, double tgBack, double d, double half, double bw, double bend, double cross, double len2,
                              double bank, double crag, double h, double detail, double preRiver, Water out) {
        boolean falls = p.falls();
        // (The bank of a brook goes up and down within a few steps: here the grass runs down to the water, there it stands a block over it.)
        double small = p.dry || bw >= 7 || d - half > 10 ? 0 : (1 - MathUtil.smoothstep(5, 7, bw)) * MathUtil.smoothstep(10, 2, d - half) * p.free(tgBack);
        double sideways = cross / Math.max(1e-9, Math.sqrt(len2) * d), tuft = small == 0 ? 0 : small * MathUtil.lerp(MathUtil.smoothstep(-0.6, 0.6, sideways), out.tuft, out.tuft2);
        double lie = out.lie + tuft, spur = out.spur, broad = out.broad, open = out.open, evenOut = out.evenOut;
        // Valley: flat floodplain, then walls rising with the local steepness. The
        // wall bends up steeply before REACH, so a valley never ends at a cell edge.
        double damp = MathUtil.lerp(t, p.damp[k], p.damp[k + 1]);
        double flood = Mouths.floodplain(bw, p.steep, damp);
        // Outside a bend the river cuts into the valley side; inside it the floodplain
        // widens over the old point bars.
        if (bend != 0) {
            // (By degrees around the end of a piece, where one side passes into the other.)
            double side = cross / Math.max(1e-9, Math.sqrt(len2) * d) * bend;
            flood *= side > 0 ? 1 - 0.7 * side : 1 - 0.8 * side;
        }
        double vale = MathUtil.lerp(t, p.vale[k], p.vale[k + 1]);
        flood *= Mouths.broadness(broad, bw) * MathUtil.smoothstep(-0.25, 0.4, vale);
        double seep = p.seep == null ? 0 : MathUtil.lerp(t, p.seep[k], p.seep[k + 1]);
        double wetland = MathUtil.lerp(t, p.green[k], p.green[k + 1]), green = Math.min(1, wetland);
        double hollow = falls || p.dry || open == 0 || wetland > 1 ? 0 : open * Mouths.hollow(bw, green, p.steep) * (1 - seep);
        flood *= 1 - 0.85 * hollow;
        double slot = MathUtil.lerp(t, p.slot[k], p.slot[k + 1]) * (1 - seep);
        flood *= 1 - 0.6 * slot;
        flood += LakeShores.SEEP * (1 + p.niche) * seep;
        double edge = Math.max(0, d - (p.reach - p.rim));
        // (By a fall whole blocks of rock stand nearer to the water or further from it: along one line they made a wall like a board.)
        double broken = falls ? 3 * (crag - 0.5) * MathUtil.smoothstep(26, 9, d - half) : 0;
        if (falls) bank = p.beside(tgBack, d - half + broken, crag, out.cleft, evenOut, Math.copySign(Math.min(d, half + 2), cross));
        // Where the land stands far above the river (a plateau, a mountain flank), the
        // valley side climbs to it within a limited distance: an escarpment, not a
        // ramp cut hundreds of blocks into the high ground (which would leave the
        // streams up there perched above it).
        // (Around a spring the slope stands closer: a hollow in the hillside, not a long cut.)
        double climb = Math.max(Math.max(p.steep, (0.7 + 2.1 * p.niche) * seep), (h - detail - bank - 1) / (VALLEY_CLIMB + 3 * bw));
        // The lie of the land by the water. Dry country and the outer side of a bend
        // have a bank of some blocks; in wet lowlands the water is level with the
        // grass, and low places behind the bank stand under water. Where the river
        // comes down in rapids it always keeps a bank.
        double calm = MathUtil.lerp(t, p.calm[k], p.calm[k + 1]);
        double water = Math.floor(bank + 1e-4);
        double across = cross / Math.max(1e-9, Math.sqrt(len2) * d) * bend;
        // (Where the river undercuts the side of a deep valley, it stands up as a bluff.)
        // (And a river that has only cut itself in lies in a hollow of its own: steeper outside its bends, easier inside.)
        climb = Math.max(climb, slot * (0.42 + 0.16 * lie) * (1 + 0.35 * Math.min(0, across)));
        climb *= 1 + (1 + 1.7 * MathUtil.lerp(t, p.power[k], p.power[k + 1])) * vale * Math.max(0, across);
        double rise = Mouths.bankRise(green, lie, across, p.steep, vale);
        // Gullies are shallow, with clear but sloping sides (not a crack in the ground).
        if (p.dry) rise = MathUtil.clamp(rise + 0.2, 0.75, 3);
        // (A high bank slopes up from the water, steeply only where the river undercuts it. Level land beside it stays dry: water behind the bank looked like puddles.)
        double slope = p.dry ? 0.5 : 0.4 + 0.45 * Math.max(0, across);
        rise = MathUtil.clamp(rise, 0.1, Math.min(4, 0.95 + (p.dry ? 0 : 1.3 * (1 - green) + 2.2 * Math.max(0, across - 0.28)) + slope * (d - half)));
        // (Not where the ground is sand and gravel: there the country stays dry beside its river.)
        if (!p.dry && seep == 0 && wetland > 1) rise = RiverLevels.boggy(rise, wetland, lie + 1.6 * out.loose);
        if (p.bar != null) {
            // Behind the bar in a bend it goes on from the bar's back, neither up a step nor down into a hollow.
            double turn = MathUtil.lerp(t, p.bar[k], p.bar[k + 1]), inside = MathUtil.smoothstep(0, 0.5, -cross / Math.max(1e-9, Math.sqrt(len2) * d) * Math.signum(turn)) * MathUtil.smoothstep(0.08, 0.3, Math.abs(turn));
            if (inside > 0) {
                double back = 0.35 + Mouths.barTop(Math.max(0, (1 - Mouths.barEdge(Math.abs(turn))) * half), bw);
                rise = MathUtil.lerp(inside, rise, Math.max(back, Math.min(rise, back + 0.2 * (d - half))));
            }
        }
        // (Where a brook comes down fast its banks are never lower than that, but here and there higher, and outside a bend most of all.)
        double rapids = RiverPiece.RAPIDS_BANK;
        if (small > 0) rapids += small * (1 - seep) * Math.min(MathUtil.clamp(Math.min(1, 1.1 * tuft) + 2 * Math.max(0, across), 0, 2.2), 1.1 + 0.4 * (d - half));
        rise = MathUtil.lerp(calm, rapids, Math.min(rise, 4 - 3.7 * seep));
        double foot = Math.max(0, d - half - flood + spur * p.spurs * (1 - seep) + out.fray * (1 - 0.5 * seep) + broken);
        double wall = MathUtil.lerp(calm, bank, water) + rise + (falls ? foot : upFrom(foot)) * climb + 0.03 * edge * edge;
        // (A canyon often ends at a high fall: there it is one from the lip on.)
        double canyon = Math.min(1, (falls ? 9 : 1.6) * MathUtil.lerp(t, p.canyon[k], p.canyon[k + 1]));
        if (canyon > 0) {
            // (Its head is a horseshoe about the fall: with sides as wide right up to there it ended in a wall drawn with a ruler.)
            double past = falls ? p.past(tgBack) : 1e9, head = past >= 34 ? 1 : 0.36 + 0.64 * Math.sqrt(MathUtil.clamp(past / 34, 0, 1));
            // (Below its lip the water has hollowed out a bowl, wider than the canyon after it.)
            double round = falls ? 9 + Math.min(9, bw) : 0, in = MathUtil.clamp(past / (2.4 * round), 0, 1), bowl = falls ? round * Math.sqrt(4 * in * (1 - in)) : 0;
            double side = canyonSide(out, d - half + spur * p.spurs - bowl, d - half, bw, head, MathUtil.lerp(calm, bank, water) + rise, h, canyon) + 0.03 * edge * edge;
            double close = falls ? MathUtil.smoothstep(18, 5, past) : 0;
            if (d - half < 70) out.inCanyon = true;
            // (By the water the rock stands as close as elsewhere: a floor cut back below a fall left the water coming down in the open.)
            wall = MathUtil.lerp(canyon, wall, MathUtil.lerp(MathUtil.smoothstep(falls ? MathUtil.lerp(close, 3, 14) : 9, falls ? MathUtil.lerp(close, 9, 34) : 24, d - half), Math.max(wall, side), side));
        }
        // (Where it comes down block by block that ledge goes by the water beside it: by the water further up it stood two over it.)
        if (small > 0) {
            double beside = p.stand == null && (!falls || Math.abs(p.past(tgBack)) > 16) ? Math.min(bank, p.bank(tgBack, 1.9)) : bank;
            // (Behind the first water the ground is level with it too for some blocks: it stood there as a step cut square.)
            if (seep > 0 && p.spring && tgBack < 0.5) beside = Math.min(beside, p.pb.top + 0.5 * Math.max(0, p.way[p.segs / 2] - MathUtil.lerp(t, p.way[k], p.way[k + 1]) - 3));
            wall = MathUtil.lerp(small, wall, Math.min(wall, slumped(beside, d - half, tuft - seep, across * (1 - seep), out.nook)));
            // (Or that ledge would lie under the water further up, and a puddle hung over the brook.)
            water = Math.floor(beside + 1e-4);
        }
        // (Lower over an undercut bank, which is steep as it is.)
        if (hollow > 0) wall += hollow * (1 - 0.6 * Math.max(0, across)) * Mouths.rounded(foot, h - detail - water - 1.5);
        // (Beside a fall the rock leans back from the water: between two upright walls the river came down as a dark even band, seen from afar a crack in the mountain.)
        // (Not in a canyon, whose sides lean back by themselves: cut into such high ones it left two wings with a straight edge.)
        double close = falls ? (1 - canyon) * MathUtil.smoothstep(30, 20, d - half) : 0, by = close > 0 ? close * MathUtil.smoothstep(34, 16, Math.abs(p.past(tgBack))) : 0;
        if (by > 0) {
            double level = p.surface(tgBack, 0, true), lean = level + 1.6 + (0.8 + 1.5 * crag) * Math.max(0, d - half);
            if (lean < wall) {
                wall = MathUtil.lerp(by, wall, lean);
                // (No water from further up stands on what is lower now.)
                water = Math.min(water, Math.floor(level + 1e-4));
            }
        }
        out.sideWater = water;
        out.small = small;
        out.rise = rise;
        out.calm = calm;
        return wall;
    }

    /**
     * How high the turf beside a brook can stand so far from its water: it has slipped down to a ledge one block over it, here
     * narrow and there three blocks wide, and goes up from there by blocks. Only where the current cuts into it does it stand
     * upright. (Without this a brook in a cut ran between two smooth walls of earth like a ditch.)
     */
    private static double slumped(double bank, double gap, double tuft, double across, double nook) {
        // (Inside a bend the turf lies level with the water for some blocks.)
        double inner = MathUtil.smoothstep(0, 0.22, -across), ledge = MathUtil.clamp(1.2 - 1.2 * tuft + nook + 2.8 * inner, 0.2, 4.4);
        return Math.floor(bank + 1e-4) + 0.2 + MathUtil.smoothstep(-0.45, 0.1, tuft + 2 * across - inner) + (0.55 + 0.6 * Math.max(0, tuft)) * Math.max(0, gap - ledge) + 2.6 * Math.max(0, across - 0.2);
    }

    /** The side of a canyon so far from the water: walls and slopes by turns, as the layers of rock are hard or soft.. */
    private double canyonSide(Water out, double gap, double room, double bw, double head, double foot, double land, double canyon) {
        if (Double.isNaN(out.layers)) {
            double x = out.atX, z = out.atZ;
            out.layers = Strata.fold(x, z);
            // (A floor of a few blocks here and there.)
            out.alcove = 3 + 7 * bedNoise.sample(x / 74 + 7.7, z / 74 - 3.1) + 3.5 * bedNoise.sample(x / 23 - 9.4, z / 23 + 5.8);
            // (Cracks from top to bottom, where the rock has come away along a joint.)
            out.alcove += 3.4 * MathUtil.smoothstep(0.13, 0.03, Math.abs(bedNoise.sample(x / 15 + 31.1, z / 15 + 2.6)));
        }
        double wide = head * MathUtil.clamp((bw - 0.8) / 5, 0.18, 1.15);
        double back = gap - wide * out.alcove;
        double wall = back <= 0 ? foot : foot + Strata.terraces(foot + out.layers, back / wide);
        if (canyon > 0.5 && land - foot > 18) {
            double fallen = foot + Gorges.cone(bedNoise, out.atX, out.atZ, back, room);
            if (fallen > wall) {
                wall = fallen;
                if (fallen > foot + 0.6) out.fallen = Math.max(out.fallen, fallen);
            }
        }
        return Gorges.rim(bedNoise, out.atX, out.atZ, wall, land, foot, 1);
    }

    /** How far up the slope of a valley's side a column counts, so many blocks past its foot: it rises out of the level ground by degrees, not as a wall. */
    static double upFrom(double foot) {
        return Math.sqrt(foot * foot + FOOT * FOOT) - FOOT;
    }

    private static final double FOOT = 5;

    /** Whether a column lies on the floor or the sides of a broad valley (see {@link Surface#EARTH}). */
    static boolean inValley(double ground, Water w) {
        for (int k = 0; k < w.near && ground >= EngineSettings.SEA_LEVEL; k++) {
            if (w.nearRiver[5 * k + 3] < 12) return true;
        }
        return false;
    }

    /** Which bank of a river has the strip of sand where it runs straight: now this one (1) and now that (-1). (On both at once it was a border.) */
    private double oneSide(RiverPiece p, int k, double x, double z) {
        double vx = p.x[k + 1] - p.x[k], vz = p.z[k + 1] - p.z[k];
        return Math.signum(vx * (p.z[k] - z) - vz * (p.x[k] - x)) * MathUtil.clamp(3.5 * bedNoise.sample(x / 90 + 51.3, z / 90 - 17.8), -1, 1);
    }

    /** How much a column lies on the side a brook cuts into, -1..1: the outer one of its bend, or on a straight reach now this one and now that ({@code sway}). */
    private static double brookSide(RiverPiece p, int k, double x, double z, double bw, double sway) {
        double vx = p.x[k + 1] - p.x[k], vz = p.z[k + 1] - p.z[k], len2 = vx * vx + vz * vz;
        if (len2 == 0) return 0;
        double t = MathUtil.clamp(((x - p.x[k]) * vx + (z - p.z[k]) * vz) / len2, 0, 1), qx = p.x[k] + t * vx - x, qz = p.z[k] + t * vz - z;
        return (vx * qz - vz * qx) / Math.max(1e-9, Math.sqrt(len2 * (qx * qx + qz * qz))) * (brookBend(p, k, t, bw) + sway);
    }

    /**
     * What the ground by a river is made of, as a kind of {@link Surface}: the bar on the inside of
     * a bend, or the edge of the water. In a dry bed: its side, or the middle of a wide one.
     */
    byte bankOf(double x, double z, double ground, boolean dryBed, boolean damp, List<RiverPiece> pieces, double[] near, int[] nearK, int count) {
        boolean soil = false;
        for (int i = 0; i < count; i++) {
            RiverPiece p = pieces.get(i);
            double d = near[i * 3], half = near[i * 3 + 2], gap = d - half;
            // (Beside a small fall the ground is cut through to the rock, right down from a spring too: there posts of bare earth stood by the water.)
            if (!dryBed && p.stand != null && gap < 5.5 && p.stepBy(p.way[nearK[i]] + 2, 5)) return Surface.FACE;
            // The hollow above a spring is soil and grass, not strips of rock.
            if (!dryBed && gap < 40 && p.seep != null && p.seep[nearK[i]] > 0.05) return gap < 3.6 && p.niche == 0 && p.seep[nearK[i]] > 0.8 ? Surface.OOZE : p.niche == 0 && gap < 6 ? strewn(x, z, ground - Math.floor(near[i * 3 + 1] + 1e-4), gap, damp ? 0 : Surface.SOFT) : damp ? 0 : Surface.SOFT;
            if (p.dry != dryBed || gap > 14 || half < 0.72) continue;
            double rough = bedNoise.sample(x / 11 + 27.4, z / 11 - 61.9);
            if (dryBed) {
                if (gap > 1) continue;
                return d > half * (0.55 + 0.5 * rough) ? Surface.DRY_SIDE : half > 3 ? Surface.DRY_BIG : 0;
            }
            double level = Math.floor(near[i * 3 + 1] + 1e-4);
            if (p.falls() && (half >= 4 || p.free((nearK[i] + 0.5) / p.segs) < 0.6)) continue;
            // (Down a steep reach the water has laid the rock bare: posts of earth stood on both sides of it.)
            double inside = 0;
            boolean calm = true;
            if (ground < level + 1 || half > 1.6) {
                int k = nearK[i];
                double vx = p.x[k + 1] - p.x[k], vz = p.z[k + 1] - p.z[k], len2 = vx * vx + vz * vz;
                double t = len2 == 0 ? 0 : MathUtil.clamp(((x - p.x[k]) * vx + (z - p.z[k]) * vz) / len2, 0, 1);
                double qx = p.x[k] + t * vx - x, qz = p.z[k] + t * vz - z;
                double bend = MathUtil.clamp(MathUtil.lerp(t, p.k[k], p.k[k + 1]) * half * 3.2, -1, 1) * MathUtil.smoothstep(0.8, 2, half);
                inside = -(vx * qz - vz * qx) / Math.max(1e-9, Math.sqrt(len2) * d) * bend;
                // (Where the water comes down a block the bank is level with it above the step and over it below: the sand lay there in single blocks, like stairs.)
                calm = !p.stepBy(MathUtil.lerp(t, p.way[k], p.way[k + 1]), 7);
                double wide = Math.min(7, 1.5 + 0.55 * half) * Math.min(1, 1.5 * inside) * (1 + 0.4 * rough);
                // (A small beach. In a big river the bar lies in the channel itself.)
                if (calm && half < 7 && ground < level + 1 && inside > 0.2 && gap < 0.6 * wide) return Surface.BAR;
            }
            // (On the cut side of a brook the turf is torn here and there, never on both sides at once.)
            if (half < 4 && gap < 1.9 && ground >= level + 0.9 && ground < level + 5 && p.steep < 0.9 && brookSide(p, nearK[i], x, z, 2 * half, 0.8 * bedNoise.sample(x / 45 + 12.1, z / 45 - 33.4)) > 0.1 && Surface.blob(0xB4A2EL, x / 8.0, z / 8.0) > 0.6) return Surface.SCAR;
            // Where the current pushes against the bank it washes out the stones and bares the soil
            // of the slope above, a strip here and there.
            if (gap < 1.4 + rough && inside < -0.3 && bedNoise.sample(x / 37 - 44.1, z / 37 + 9.3) > 0) return Surface.CUT;
            double up = ground - level;
            if (gap < 6.5) {
                byte loose = strewn(x, z, up, gap, Surface.LAND);
                if (loose != 0) return loose;
            }
            if (gap < 12 && up < 7 && p.steep < 0.6) soil = true;
            if (half > 1.6 && up >= 2 && up < 7 && up > 0.34 * gap && p.steep < 0.7 && inside < -0.3
                    && bedNoise.sample(x / 26 + 14.8, z / 26 + 83.5) + 0.3 * rough > 0.2) return Surface.SCAR;
            if (up >= 2 || gap > 8) continue;
            // (A thin rim of sand runs along a river, broader inside the bends, with breaks where the grass comes down
            // to the water. A brook has it here and there.)
            double bare = MathUtil.clamp((half < 2.4 ? 0.36 : 0.66 + 0.7 * oneSide(p, nearK[i], x, z)) + 1.5 * bedNoise.sample(x / 43 - 71.6, z / 43 + 22.7) + 0.9 * inside, 0, 1.35);
            if (bare < 0.5) continue;
            double wide = half < 2.4 ? (3 + 1.6 * rough) * bare : (1.7 + Math.min(1.8, 0.1 * half) + 0.8 * rough) * bare;
            if (gap >= wide) continue;
            // Belts: the wet edge, a strip of bare soil behind it, then the ground of the country.
            // (A small stream comes down a slope in steps: its edge is level with the water and above
            // it by turns, and would be striped. It has the soil only.)
            if (gap < 0.9 + 0.35 * wide + 0.6 * rough) return calm && ground < level + 1 && (half > 3 || p.calm[nearK[i]] > 0.5) ? Surface.EDGE : Surface.HIGH_EDGE;
            if (half > 1.6) return Surface.VERGE;
        }
        return soil ? Surface.EARTH : 0;
    }

    /**
     * What the water has left on its bank: mud, clay or stones right by it, bare earth behind that, and then the grass begins. In long stretches, with
     * green ones between them, and never of one width. (An even border on both sides looked like a path.)
     */
    private byte strewn(double x, double z, double up, double gap, byte other) {
        double n = bedNoise.sample(x / 13 + 88.2, z / 13 - 35.6), rough = bedNoise.sample(x / 5.5 - 9.7, z / 5.5 + 41.3), kind = bedNoise.sample(x / 74 - 5.3, z / 74 + 60.8);
        // (Some stretches are turf down to the water, others lie bare for some blocks.)
        if (kind < -0.22) return other;
        n += 0.9 * MathUtil.smoothstep(0.1, 0.4, kind);
        if (up < 1 && gap < 1.1 + 2.4 * n + 0.8 * rough) return Surface.WASH;
        return up < 4 && gap < 1.7 + 4.2 * n + 1.5 * rough ? Surface.SOIL : other;
    }
}
