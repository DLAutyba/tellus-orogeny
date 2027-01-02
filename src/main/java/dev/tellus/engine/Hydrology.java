package dev.tellus.engine;

import static dev.tellus.engine.RiverNodes.*;

import java.util.Arrays;
import java.util.List;

/**
 * Rivers and lakes from real drainage.
 *
 * <p>Water moves on a lattice of nodes (one per {@link RiverNodes#G} blocks, each on the valley floor of its
 * cell, if there is one). Every node
 * drains to its steepest lower neighbour. A node with no lower neighbour is a pit: its basin is
 * flooded in height order until the water finds a way out. A shallow basin is breached: the river
 * cuts through its rim, never deeper than a few blocks (no needless gorges). A basin that would
 * need a deeper cut keeps a lake, and the water spills over the lowest pass.
 *
 * <p>Each node knows how much water gathers above it (discharge, which sets river width) and the
 * river surface there, which never rises downstream. Everything comes from local rules plus
 * deterministic floods, so the result does not depend on which chunk is generated first, and
 * rivers continue across tile borders.
 */
final class Hydrology {
    /** Stands for this in what a thread remembers: a reference to the owner itself would keep a closed world in memory. */
    final Object mark = new Object();


    final TerrainEngine engine;
    /** What was chosen for the rivers of this world. */
    final EngineSettings.Rivers rivers;
    final long seed;
    final Noise deltaNoise;
    /** Shapes river beds: where the deepest line runs, pools and riffles, bumps, bars. */
    final Noise bedNoise;
    /** Bends river courses on a scale larger than meanders, away from the node lattice. */
    final Noise courseNoise;

    // The systems. Each knows the others through this class.
    final RiverNodes nodes;
    final Drainage drainage;
    final RiverLevels levels;
    final Streams streams;
    final Falls falls;
    final Reaches reaches;
    final Springs springs;
    final LakeShores shores;
    final Courses courses;
    final Channels channels;
    final Mouths mouths;

    Hydrology(long seed, TerrainEngine engine) {
        this.engine = engine;
        this.rivers = engine.settings().rivers();
        this.seed = Hash.derive(seed, 40);
        this.deltaNoise = new Noise(Hash.derive(seed, 42));
        this.bedNoise = new Noise(Hash.derive(seed, 43));
        this.courseNoise = new Noise(Hash.derive(seed, 44));
        nodes = new RiverNodes(this);
        drainage = new Drainage(this);
        levels = new RiverLevels(this);
        streams = new Streams(this);
        falls = new Falls(this);
        reaches = new Reaches(this);
        springs = new Springs(this);
        shores = new LakeShores(this);
        courses = new Courses(this);
        channels = new Channels(this);
        mouths = new Mouths(this);
    }

    /**
     * Carves river channels and valleys into {@code h} at (x, z) and fills lakes. Only lowers
     * ground, except for low banks that keep water from leaking out.
     *
     * <p>In steps, each a method of its own: whenever Java meets a place of a new kind (the first
     * lake, the first fall) it throws its fast version of the method away and makes another. For
     * one method with everything in it that took half a second each time, a dozen times over.
     */
    void apply(double x, double z, double h, double detail, List<RiverPiece> pieces, Water out) {
        out.ground = h;
        out.surface = Double.NaN;
        out.deltaChannel = 0;
        // First the nearest point of each piece (for its levee), and how far the column is from
        // the nearest channel of any river.
        double[] near = Mouths.NEAR.get();
        if (near.length < pieces.size() * 3) {
            near = new double[pieces.size() * 6];
            Mouths.NEAR.set(near);
        }
        int[] nearK = Mouths.NEAR_K.get();
        if (nearK.length < pieces.size()) {
            nearK = new int[pieces.size() * 2];
            Mouths.NEAR_K.set(nearK);
        }
        nearest(x, z, pieces, near, nearK, out);

        // A 4x4 window anchored at the lattice cell holds every node closer than WINDOW blocks,
        // wherever the column is, so nothing jumps when the column crosses into the next cell.
        int ci = Math.floorDiv((int) Math.floor(x), G) - 1, cj = Math.floorDiv((int) Math.floor(z), G) - 1;
        Lake wet = shores.lakeAround(x, z, h, detail, ci, cj, pieces, near, out);
        shores.basinFloor(x, z, h, detail, ci, cj, wet, pieces, near, out);
        double ground = out.ground, surface = out.surface, hEff = out.hEff, riverW = 0, shoreRim = out.shoreRim, wetDist = out.wetDist;
        boolean lake = out.lake;

        // River deltas: low islands and channels built out into the sea in front of a big mouth.
        boolean delta = false;
        if (!lake && h - detail < EngineSettings.SEA_LEVEL + 4) {
            double land = mouths.deltaGround(x, z, ground, h - detail, out);
            riverW = out.deltaChannel;
            if (land != ground) {
                ground = land;
                delta = true;
                hEff = Math.max(hEff, land + detail);
            }
        }

        double[] levees = Mouths.LEVEES.get();
        if (levees.length < pieces.size()) {
            levees = new double[pieces.size() * 2];
            Mouths.LEVEES.set(levees);
        }
        double preRiver = ground;
        channels.rivers(x, z, h, detail, pieces, near, nearK, levees, wet, preRiver, out);
        double channel = out.channel, bed = out.bed, dryTop = out.dryTop, shape1 = out.shape1, shape2 = out.shape2;
        double wallMin = out.wallMin, wallLevel = out.wallLevel, otherMin = out.otherMin, otherLevel = out.otherLevel;
        int shape1Of = out.shape1Of, count = pieces.size();
        riverW = Math.max(riverW, out.riverWidth);
        boolean flood = false;
        if (wallMin < Double.POSITIVE_INFINITY) {
            // (The rounding of the corner must not push level ground under the water.)
            double corner = Math.min(ground, wallMin);
            ground = Math.max(MathUtil.smoothMin(ground, wallMin, 3), Math.min(corner, wallLevel + 0.05));
            // Low ground beside a river, under its water: only where nothing lower is near.
            flood = !lake && !delta && out.deltaChannel == 0 && Double.isNaN(channel) && wallMin < wallLevel
                    && ground < wallLevel && ground > wallLevel - 1.5 && preRiver > wallLevel
                    && (otherMin > wallLevel || otherLevel == wallLevel);
            if (flood) surface = wallLevel + 0.5;
            else if (ground < wallLevel && preRiver > wallLevel) ground = wallLevel + 0.05;
            // The valley of a river that runs lower than a lake does not cut through its shore or bed.
            if (ground < shoreRim) {
                ground = shoreRim;
                flood = false;
            }
        }
        double bankTo = Double.NEGATIVE_INFINITY, bankOver = Double.NEGATIVE_INFINITY, bankDry = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < count; i++) {
            if (levees[i] == Double.NEGATIVE_INFINITY) continue;
            double cap = i == shape1Of ? shape2 : shape1;
            // Right by its own channel a stream keeps its bank even where a lower valley cuts the
            // land beside it: otherwise its water would spill down into that valley.
            // (Fading out over a few blocks, so the bank slopes down instead of ending in a wall.)
            double own = 1 - MathUtil.smoothstep(2, 9, near[i * 3] - near[i * 3 + 2]);
            double capped = Math.min(levees[i], cap);
            double bank = capped + (levees[i] - capped) * own;
            // Beside a lake that lies lower the bank comes down to the shore right behind the
            // stream, or it would end over the lake as a wall.
            if (wet != null) {
                double off = Math.max(0, wetDist - LAKE_REACH);
                double shore = LakeShores.atMost(bank, Math.floor(wet.water) + 2 + 0.25 * off, MathUtil.smoothstep(0.25, 1, off / LAKE_BANK));
                bank = MathUtil.lerp(MathUtil.smoothstep(1.5, 9, near[i * 3] - near[i * 3 + 2]), bank, shore);
            }
            bankTo = Math.max(bankTo, bank);
            if (Math.floor(near[i * 3 + 1] + 1e-4) > wallLevel) bankOver = Math.max(bankOver, bank);
            // (One block higher is the same stream a step further up; the bank right by it is raised with the surface.)
            if (Math.floor(near[i * 3 + 1] + 1e-4) > dryTop + 1) bankDry = Math.max(bankDry, bank);
        }
        // The bank of a stream that runs higher slopes down into the marsh; it does not end there.
        if (flood && ground < bankOver) {
            flood = false;
            surface = Double.NaN;
        }
        // A river entering a lake joins it: the lake keeps its level over the channel. (Letting
        // the river keep a lower water there stood walls of lake water beside it.)
        boolean basin = lake, dryBed = false;
        if (!Double.isNaN(channel)) {
            // The channel keeps its own shape: deeper ground is filled up to the bed, so a river
            // on its deposits is not a deep trench. Inside a lake basin it only digs: filling
            // there would stand a wall of the bed's height beside the lake floor.
            if (basin) {
                ground = Math.min(ground, bed);
            } else if (preRiver < EngineSettings.SEA_LEVEL - 1) {
                // Out in the sea the channel does not build up the floor, and it fades away as the
                // water deepens: no trench or raised tongue ending abruptly off the coast.
                double deep = MathUtil.smoothstep(1, 7, EngineSettings.SEA_LEVEL - 1 - preRiver);
                ground = MathUtil.lerp(deep, Math.min(preRiver, bed), preRiver);
            } else {
                ground = bed;
            }
            if (!lake) surface = channel;
        } else if (dryTop < Double.POSITIVE_INFINITY && !lake && !flood && out.deltaChannel == 0 && preRiver >= EngineSettings.SEA_LEVEL - 1) {
            // Where the bed goes on from water at its own level it stays open, level with that
            // water; only a stream that runs higher keeps its bank across it.
            dryBed = bankDry <= dryTop;
            // (It only digs: a gully never runs along a dam.)
            ground = Math.max(Math.min(dryTop, ground), dryBed ? Math.min(bankTo, dryTop) : bankTo);
        } else if (!lake && !flood && ground < bankTo && out.deltaChannel == 0) {
            // (A levee never fills a delta channel: that would cut the river off from its delta.)
            ground = bankTo;
        }
        // Fills, banks and levees fade out towards the sea, which is not shaped here.
        // (Growing faster further up: a river on the floor of a deep filled basin needs all of it.)
        double above = Math.max(0, hEff - detail - (EngineSettings.SEA_LEVEL - 1));
        double maxRaise = above * (1.5 + 0.08 * above);
        if (ground > hEff + maxRaise) ground = hEff + maxRaise;
        out.ground = ground;
        out.surface = surface;
        out.riverWidth = riverW;
        if (lake || Double.isNaN(channel) || surface != channel) {
            out.slide = 8;
            out.apron = 0;
            out.hollow = 0;
        }
        out.lake = lake;
        out.delta = delta;
        out.flood = flood;
        out.dryBed = dryBed;
        out.shore = out.stony && !lake && Double.isNaN(surface) && !dryBed;
        out.salt = out.crust && !lake && Double.isNaN(surface) && !dryBed;
        // (Its dark bed ends about the shore, for as a tongue it lay far out in the clear water, and along its banks the sand of the sea comes in: not one line from shore to shore.)
        out.offshore = !lake && !Double.isNaN(channel) && channel < EngineSettings.SEA_LEVEL && (preRiver < EngineSettings.SEA_LEVEL - 7
                || out.seaward > -60 && out.seaward > -24 + 14 * (1 - out.across * out.across) + 14 * channels.grains(x, z, 26));
        // (And the sand and gravel of the sea lie in its bed in patches before that, more and more of them.)
        out.silted = out.offshore || !lake && !Double.isNaN(channel) && channel < EngineSettings.SEA_LEVEL && out.seaward > -78 && out.seaward > -84 + 84 * Surface.islands(0x5EC9L, x, z, 13);
        out.damp = !lake && Double.isNaN(surface) && !dryBed && !out.shore && !out.salt && (out.soaked || shores.soaked(x, z, ground, pieces, near, count));
        out.bank = lake || !Double.isNaN(surface) || delta ? 0 : channels.bankOf(x, z, ground, dryBed, out.damp, pieces, near, nearK, count);
        if (out.bank == 0 && !lake && !delta && !dryBed && Double.isNaN(surface) && Channels.inValley(ground, out)) out.bank = Surface.EARTH;
        out.rush = !lake && !delta && falls.byFall(x, z, h, pieces, near, nearK, count, out);
    }

    /** First step of {@link #apply}: the nearest point of every piece, into near (distance, bank there, half width) and nearK (its segment). */
    private void nearest(double x, double z, List<RiverPiece> pieces, double[] near, int[] nearK, Water out) {
        double riverDist = Double.MAX_VALUE, rag = 0;
        int pi = 0, near2 = 0;
        out.close = 0;
        if (out.nearAt.length < pieces.size()) out.nearAt = new double[pieces.size() * 2];
        for (RiverPiece p : pieces) {
            double nearD = Double.MAX_VALUE, nearTg = 0, nearHalf = 0;
            int segs = p.segs, nk = 0;
            double ox = Math.max(0, Math.max(p.minX - x, x - p.maxX)), oz = Math.max(0, Math.max(p.minZ - z, z - p.maxZ));
            if (ox * ox + oz * oz >= p.reach * p.reach) {
                // Too far away to matter.
                nearK[pi] = 0;
                near[pi * 3] = 1e9;
                near[pi * 3 + 1] = near[pi * 3 + 2] = 0;
                pi++;
                continue;
            }
            double pool = p.pool ? shores.poolShore(x, z) : 1;
            for (int k = 0; k < segs; k++) {
                if (k % RiverPiece.B == 0) {
                    // Blocks of segments that are all farther than the nearest one so far.
                    int b = k / RiverPiece.B;
                    double ex = Math.max(0, Math.max(p.bx0[b] - x, x - p.bx1[b])), ez = Math.max(0, Math.max(p.bz0[b] - z, z - p.bz1[b]));
                    if ((ex * ex + ez * ez) * (1 - 1e-9) > nearD) {
                        k += RiverPiece.B - 1;
                        continue;
                    }
                }
                double ax = p.x[k], az = p.z[k], vx = p.x[k + 1] - ax, vz = p.z[k + 1] - az;
                double len2 = vx * vx + vz * vz;
                double tRaw = len2 == 0 ? 0 : ((x - ax) * vx + (z - az) * vz) / len2;
                double t = MathUtil.clamp(tRaw, 0, 1);
                double qx = ax + t * vx - x, qz = az + t * vz - z;
                double d = qx * qx + qz * qz;
                if (d < nearD) {
                    nearD = d;
                    nk = k;
                    // Behind either end of the piece, measure along the river beyond it.
                    boolean capped = (k == 0 && tRaw < 0) || (k == segs - 1 && tRaw > 1);
                    nearTg = (k + (capped ? tRaw : t)) / segs;
                    nearHalf = p.wide(k, t) * 0.5;
                }
            }
            nearD = Math.sqrt(nearD);
            nearHalf *= LakeShores.poolAt(pool, nearD, nearHalf);
            if (!p.falls() && nearD - nearHalf < 10) {
                if (rag == 0) rag = shores.raggedAt(x, z);
                nearHalf = LakeShores.ragged(rag * p.frayed(), nearD, nearHalf) + p.worn(p.square(MathUtil.clamp(nearTg, 0, 1), x, z, nearD, nearHalf)) + p.bays(p.square(MathUtil.clamp(nearTg, 0, 1), x, z, nearD, nearHalf)) * shores.brookBay(x, z, nearD, nearHalf);
            } else if (p.falls() && nearD - nearHalf < 12) {
                double at = p.square(MathUtil.clamp(nearTg, 0, 1), x, z, nearD, nearHalf);
                nearHalf = p.basin(at, nearHalf, falls.crag(x, z)) + p.bays(at) * shores.brookBay(x, z, nearD, nearHalf); // (the banks stand around its pool)
            }
            nearK[pi] = nk;
            out.nearAt[pi] = nearTg;
            if (p.spring && p.w[segs / 2] > 4) {
                // The bank goes around the source's pool, wherever on the course the nearest point is.
                for (int k = segs / 2; k <= segs / 2 + 2; k++) {
                    double away = Courses.half(x, z, p.x[k], p.z[k]), r = 0.5 * p.w[k];
                    if (r > 2) nearHalf = Math.max(nearHalf, nearD - Math.max(0, away - r * LakeShores.poolAt(pool, away, r)));
                }
            }
            near[pi * 3] = nearD;
            near[pi * 3 + 1] = nearD - nearHalf < 16 && nearD > nearHalf ? LakeShores.bankNear(p, x, z, nearD) : p.bank(nearTg);
            // (Where the lip of a small fall lies aslant to the brook the bank holds the water as far as it reaches.)
            if (p.squared() && nearD < nearHalf + 4) near[pi * 3 + 1] = Math.max(near[pi * 3 + 1], p.bank(p.square(MathUtil.clamp(nearTg, 0, 1), x, z, nearD, nearHalf)));
            if (p.spring && nearTg < 0.5) {
                // The dry hollow above a source has no water to hold: the bank falls off along it,
                // measured from the source, however steep the hollow itself is. (Its pool has a bank all around.)
                double held = p.pool ? 0.5 * p.w[segs / 2] * (1 + LakeShores.POOL_SHORE) + 1.5 : 0;
                double sx = p.x[segs / 2] - x, sz = p.z[segs / 2] - z;
                near[pi * 3 + 1] = Math.min(near[pi * 3 + 1], p.bank(0.5) + 1 - 1.2 * Math.max(0, Math.sqrt(sx * sx + sz * sz) - Math.max(nearD, held)));
            }
            near[pi * 3 + 2] = nearHalf;
            riverDist = Math.min(riverDist, nearD - nearHalf);
            if (nearD < p.reach) {
                if (5 * near2 + 5 > out.nearRiver.length) out.nearRiver = Arrays.copyOf(out.nearRiver, out.nearRiver.length * 2);
                // (The piece's middle width, not the one at the nearest point: that point can
                // move along the river from one column to the next.)
                double mid = 0.5 * p.w[segs / 2];
                out.nearRiver[5 * near2] = (p.arch != null && p.arch.length > 3 ? reaches.open(p, x, z, nearD, pieces, out) : nearD) - mid;
                out.nearRiver[5 * near2 + 1] = mid;
                out.nearRiver[5 * near2 + 2] = p.reach;
                out.nearRiver[5 * near2 + 3] = 1e9;
                out.nearRiver[5 * near2 + 4] = near[pi * 3 + 1];
                near2++;
            }
            pi++;
        }
        out.near = near2;
        out.riverDist = riverDist;
        out.rag = rag;
    }

    /**
     * What a river is known by: its last node before it joins a greater one or ends. The same all along it. Followed
     * down for at most so many nodes.
     */
    long riverOf(long n, int most) {
        long m;
        for (int k = 0; k < most && (m = drainage.next(n)) != NONE && (!streams.runs(n) || courses.mainUpstream(m) == n || courses.mainUpstream(m) == NONE); k++) n = m;
        return n;
    }

    /** What a lake is known by: the deepest place of its hollow. */
    long lakeAt(double x, double z) {
        return drainage.sinkOf(nearestNode(x, z));
    }

    /** Whether the lake at a place has no way out. */
    boolean lakeEnds(double x, double z) {
        long pit = lakeAt(x, z);
        return pit != NONE && pit != SINK_OCEAN && drainage.lake(pit).outlet == NONE;
    }

    /** Nearest lattice node to a block position. */
    long nearestNode(double x, double z) {
        int ci = (int) Math.round(x / G), cj = (int) Math.round(z / G);
        long best = NONE;
        double bd = Double.MAX_VALUE;
        for (int a = -1; a <= 1; a++) {
            for (int b = -1; b <= 1; b++) {
                long m = id(ci + a, cj + b);
                double dx = nodes.nodeX(m) - x, dz = nodes.nodeZ(m) - z;
                double d = dx * dx + dz * dz;
                if (d < bd) {
                    bd = d;
                    best = m;
                }
            }
        }
        return best;
    }

    /** Every river piece in a box of blocks. */
    void forEachRiver(int x0, int z0, int x1, int z1, RiverVisitor v) {
        // A piece reaches from its node up to its downstream node, up to ~2 cells away.
        for (int i = Math.floorDiv(x0, G) - 2; i <= Math.floorDiv(x1, G) + 2; i++) {
            for (int j = Math.floorDiv(z0, G) - 2; j <= Math.floorDiv(z1, G) + 2; j++) {
                RiverPiece p = courses.cachedPiece(id(i, j));
                if (p != null) v.visit(p);
            }
        }
    }

    static final RiverPiece NO_PIECE = new RiverPiece();

    interface FallVisitor {
        void visit(double x, double z, double height, int tiers, double width);
    }

    interface RiverVisitor {
        void visit(RiverPiece p);
    }
}
