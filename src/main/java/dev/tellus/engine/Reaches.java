package dev.tellus.engine;

import static dev.tellus.engine.RiverNodes.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Puts the reaches of the rivers together: course, bends, levels, falls, valley and load of the way from one node to the next. */
final class Reaches {
    private final Hydrology hub;
    private final long seed;
    private final Noise bedNoise;

    Reaches(Hydrology hub) {
        this.hub = hub;
        this.seed = hub.seed;
        this.bedNoise = hub.bedNoise;
    }

    /**
     * Bigger rivers beside the link from n: for each its course (x, z, x, z), its level at both ends,
     * how far its valley floor reaches to the left, how the valley's side rises (at least this
     * steep; up to the land within so many blocks), and how far the floor reaches to the right.
     */
    List<double[]> valleysBeside(long n, long down) {
        List<double[]> out = new ArrayList<>(4);
        double a = hub.levels.acc(n);
        double[] p = new double[2], q = new double[2];
        int i0 = Math.min(ni(n), ni(down)) - 1, i1 = Math.max(ni(n), ni(down)) + 1, j0 = Math.min(nj(n), nj(down)) - 1, j1 = Math.max(nj(n), nj(down)) + 1;
        for (int i = i0; i <= i1; i++) {
            for (int j = j0; j <= j1; j++) {
                long m = id(i, j);
                if (m == n || hub.drainage.ocean(m) || hub.drainage.wetLakeAt(m) != null) continue;
                double am = hub.levels.acc(m);
                if (am <= 1.3 * a || !hub.streams.runs(m)) continue;
                long d = hub.drainage.next(m);
                if (d == NONE) continue;
                hub.courses.coursePoint(m, p);
                hub.courses.coursePoint(d, q);
                double w = hub.streams.wide(am);
                out.add(new double[]{p[0], p[1], q[0], q[1], hub.levels.surf(m), hub.drainage.ocean(d) ? EngineSettings.SEA_LEVEL - 1 : hub.levels.surf(d),
                        hub.levels.valleyFoot(m, true), hub.nodes.steep(m), VALLEY_CLIMB + 3 * w, hub.levels.valleyFoot(m, false)});
            }
        }
        return out;
    }

    /** All river pieces that may affect the block box [x0..x1] x [z0..z1]. */
    List<RiverPiece> collect(int x0, int z0, int x1, int z1) {
        List<RiverPiece> out = new ArrayList<>();
        hub.forEachRiver(x0 - REACH, z0 - REACH, x1 + REACH, z1 + REACH, p -> {
            if (p.maxX >= x0 - p.reach && p.minX <= x1 + p.reach && p.maxZ >= z0 - p.reach && p.minZ <= z1 + p.reach) {
                out.add(p);
            }
        });
        return out;
    }

    /**
     * The river around node n: from halfway to its main upstream node, through n, to halfway to
     * its downstream node (a quadratic curve, so pieces join smoothly). A tributary runs all the
     * way into its junction. Under a lake there is no piece.
     */
    RiverPiece piece(long n, double a) {
        long down = hub.drainage.next(n);
        if (down == NONE) return null;

        // Geometry runs through the moved nodes (see coursePoint), the water through the lattice.
        double[] cq = new double[2];
        hub.courses.coursePoint(n, cq);
        double cx = cq[0], cz = cq[1];
        hub.courses.coursePoint(down, cq);
        double dx = cq[0], dz = cq[1];
        long main = hub.courses.mainUpstream(n);
        double mx = cx, mz = cz;
        if (main != NONE) {
            hub.courses.coursePoint(main, cq);
            mx = cq[0];
            mz = cq[1];
        }
        double mainAcc = main == NONE ? -1 : hub.levels.acc(main);
        // Above its source a river has a dry head: a hollow that climbs towards the node the most
        // water comes from, fading out on the slope. The water only appears at the source.
        long up = NONE;
        FallProfile head = null;
        double upX = cx, upZ = cz;
        if (main == NONE && hub.drainage.wetLakeAt(n) == null) {
            double upAcc = -1;
            for (int d = 0; d < 8; d++) {
                long m = Drainage.step(n, d);
                if (hub.drainage.ocean(m) || hub.drainage.next(m) != n) continue;
                double ua = hub.levels.acc(m);
                if (ua > upAcc || (ua == upAcc && m < up)) {
                    upAcc = ua;
                    up = m;
                }
            }
            if (up != NONE) {
                FallProfile own = hub.falls.profile(n);
                hub.courses.coursePoint(up, cq);
                upX = cq[0];
                upZ = cq[1];
                double linkLen = Courses.half(cx, cz, upX, upZ);
                // The hollow's floor halfway up the link: just under the ground there.
                double floorMid = (hub.nodes.h(up) + hub.nodes.h(n)) * 0.5 - 1.5;
                if (floorMid > own.top + 1.5) {
                    double drop = 2 * (floorMid - own.top);
                    head = new FallProfile(up, own.top + drop, drop, linkLen);
                } else {
                    up = NONE;
                }
            }
        }
        double ax = main != NONE ? (cx + mx) * 0.5 : up != NONE ? (cx + upX) * 0.5 : cx;
        double az = main != NONE ? (cz + mz) * 0.5 : up != NONE ? (cz + upZ) * 0.5 : cz;
        boolean intoSea = hub.drainage.ocean(down);
        boolean isMain = !intoSea && hub.courses.isMainUpstream(n, down, a);
        double bx = isMain ? (cx + dx) * 0.5 : dx;
        double bz = isMain ? (cz + dz) * 0.5 : dz;

        boolean dry = hub.streams.stream(n) == DRY;
        double wN = hub.streams.bedWidth(n, a);
        double downW = intoSea ? wN : hub.streams.bedWidth(down, hub.levels.acc(down));
        // At its source a river starts as a trickle and widens, instead of ending in a round tip.
        double wA = main == NONE ? dry ? 2.2 : Streams.SOURCE_WIDTH : (hub.streams.bedWidth(main, mainAcc) + wN) * 0.5;
        double wB = isMain ? (wN + downW) * 0.5 : wN;
        if (main == NONE) wN = Math.max(dry ? 2.6 : Streams.SOURCE_WIDTH, wN * 0.6); // smaller at the source
        // An estuary opens towards the sea like a funnel.
        RiverMouth mouth = intoSea ? hub.mouths.mouth(n) : null;
        if (mouth != null && !mouth.delta) {
            // Already wide where it meets the coast, wider still out in the sea.
            double atCoast = wN * mouth.funnel + 10;
            double len = Math.sqrt((dx - cx) * (dx - cx) + (dz - cz) * (dz - cz));
            wB = Math.min(atCoast * 3, wN + (atCoast - wN) * len / Math.max(20, mouth.coast));
        }
        if (intoSea && mouth == null) {
            // A stream spreads out where it crosses the beach.
            wB = wN * 2 + 4;
        }
        if (mouth != null && mouth.delta) {
            // The river ends where it splits into the channels of its delta.
            bx = mouth.apexX;
            bz = mouth.apexZ;
        } else if (intoSea) {
            double[] open = seaward(bx, bz, bx - cx, bz - cz);
            if (open != null) {
                bx = open[0];
                bz = open[1];
            }
        }

        long hash = Hash.mix(n ^ seed ^ 0x3EA7DE55L);
        // The smooth course: a cubic from half point to half point, pulled towards the node (the
        // same curve as the quadratic through them, so neighbouring pieces meet smoothly). A
        // tributary runs into the bigger river's real channel instead of to its node, arriving at
        // a slant downstream, as rivers join in nature.
        double[] cp = {ax, az, ax + (cx - ax) * 2 / 3, az + (cz - az) * 2 / 3, bx + (cx - bx) * 2 / 3, bz + (cz - bz) * 2 / 3, bx, bz};
        // A wide river cannot turn on the spot: where the curve would bend tighter than about one
        // and a half widths at the node, its handles shorten, which spreads the turn along the
        // piece (same ends, same directions there, so neighbours still meet smoothly).
        {
            double vx = bx - ax, vz = bz - az, ux = 2 * (ax - 2 * cx + bx), uz = 2 * (az - 2 * cz + bz);
            double sp = Math.hypot(vx, vz);
            double radius = sp < 1e-9 ? 0 : sp * sp * sp / Math.max(1e-9, Math.abs(vx * uz - vz * ux));
            double need = 1.6 * Math.max(wN, wB);
            if (radius < need) {
                double lam = MathUtil.lerp(MathUtil.clamp(radius / need, 0, 1), 0.6, 1);
                cp[2] = ax + (cx - ax) * 2 / 3 * lam;
                cp[3] = az + (cz - az) * 2 / 3 * lam;
                cp[4] = bx + (cx - bx) * 2 / 3 * lam;
                cp[5] = bz + (cz - bz) * 2 / 3 * lam;
            }
        }
        boolean joins = false;
        double joinLevel = 0, joinRoom = 0;
        RiverPiece river = null;
        if (!isMain && !intoSea) {
            RiverPiece into = hub.courses.cachedPiece(down);
            double[] j = into == null ? null : Courses.junction(into, cx, cz, wN, hub.levels.surf(n), hub.levels.wetness(n), Hash.mix(hash + 7));
            if (j != null) {
                // Its river may already pass between the node and that place: then it joins there,
                // instead of crossing the river to come in from the other bank.
                long above = hub.courses.mainUpstream(down);
                RiverPiece higher = above == NONE ? null : hub.courses.cachedPiece(above);
                if (higher != null && Courses.crosses(higher, new Courses.Course(new double[]{ax, az, cp[2], cp[3], j[0], j[1], j[2], j[3]}))) {
                    double[] sooner = Courses.junction(higher, cx, cz, wN, hub.levels.surf(n), hub.levels.wetness(n), Hash.mix(hash + 7));
                    if (sooner != null && higher.surface(sooner[4], 0, false) <= hub.levels.surf(n) + 2) {
                        j = sooner;
                        into = higher;
                    }
                }
            }
            if (j != null) {
                cp[4] = j[0];
                cp[5] = j[1];
                cp[6] = bx = j[2];
                cp[7] = bz = j[3];
                joins = true;
                river = into;
                joinLevel = into.surface(j[4], 0, false);
                joinRoom = 0.5 * into.w[(int) (j[4] * into.segs)] + 5;
            }
        }
        Courses.Course course = new Courses.Course(cp);

        FallProfile pa = main != NONE ? hub.falls.profile(main) : head, pb = hub.falls.profile(n);
        if (joins) pb = pb.endingAt(joinLevel, joinRoom);
        double st = hub.nodes.steep(n);
        double lenA = Courses.half(ax, az, cx, cz), lenB = Courses.half(cx, cz, bx, bz);
        // How much each half meanders: the half before the node lies on the link from the main
        // upstream node, the half after it on the link downstream.
        double omegaA = main == NONE ? 0 : Courses.meander(pa, st, (wA + wN) * 0.5, lenA, Hash.mix(hash + 1));
        // Into the sea too: no straight ditch across the coast (a bit calmer there).
        double omegaB = Courses.meander(pb, st, (wN + wB) * 0.5, lenB, Hash.mix(hash + 2)) * (intoSea ? 0.7 : 1);
        // Gullies are nearly straight.
        if (dry) {
            omegaA *= 0.55;
            omegaB *= 0.55;
        }
        // Where the river has room for its long bends, small loops on top of them are flatter.
        double free = 1 - 0.35 * MathUtil.smoothstep(4, 8, wN) * (hub.courses.room(n, true) + hub.courses.room(n, false));
        // (And no two reaches wind alike.)
        double least = MathUtil.lerp(MathUtil.smoothstep(4, 6, wN), 0.75, 0.5);
        omegaA *= free * MathUtil.lerp(hub.courses.mood((ax + cx) * 0.5, (az + cz) * 0.5), least, 1.4) * (0.85 + 0.4 * Hash.unit(Hash.mix(hash + 31)));
        omegaB *= free * MathUtil.lerp(hub.courses.mood((cx + bx) * 0.5, (cz + bz) * 0.5), least, 1.4) * (0.85 + 0.4 * Hash.unit(Hash.mix(hash + 32)));
        if (omegaA < 0.15) omegaA = 0;
        if (omegaB < 0.15) omegaB = 0;
        int mA = Courses.waves(omegaA, (wA + wN) * 0.5, lenA, Hash.mix(hash + 1));
        int mB = Courses.waves(omegaB, (wN + wB) * 0.5, lenB, Hash.mix(hash + 2));
        // Both halves get the same number of segments, so the node is always point segs / 2 and the
        // water (which follows the point index) changes link exactly at the node.
        int halfA = Math.max(omegaA > 0 ? Courses.perWave(omegaA, wN) * mA : Courses.straightSegs(course, 0, 0.5), omegaB > 0 ? Courses.perWave(omegaB, wN) * mB : Courses.straightSegs(course, 0.5, 1));
        boolean brook = a < RIVER_MIN_ACC;
        boolean kinky = brook || wN < 5.6;
        if (kinky) halfA = Math.max(halfA, 10); // room for its small kinks
        // And for a river's long bends. (Not along falls: there it runs straight, and each point is dear.)
        if (!brook && pb.at.length == 0 && (pa == null || pa.at.length == 0) && hub.courses.room(n, true) + hub.courses.room(n, false) > 0) halfA = Math.max(halfA, (int) Math.ceil(17 * Math.max(lenA, lenB) / Courses.bendLength(wN)));
        // A big one bends as a curve, not as a chain of straight reaches: its bars would show the corners.
        if (!dry && Math.max(wA, Math.max(wN, isMain ? wB : 0)) > Courses.BAR_WIDTH) halfA = Math.max(halfA, (int) Math.ceil(Math.max(lenA, lenB) / 8));
        int halfB = halfA;

        RiverPiece p = new RiverPiece(halfA + halfB);
        p.pa = pa;
        p.pb = pb;
        p.trib = !isMain;
        p.dry = dry;
        p.spring = main == NONE;
        if (brook) {
            p.reach = BROOK_REACH;
            p.rim = 65;
        }
        p.sea = intoSea && (mouth == null || !mouth.delta);
        p.coastal = intoSea;
        p.steep = st;
        p.spurs = 1 / (1 + 2 * st);
        Lake into = hub.drainage.wetLakeAt(pb.node);
        if (into == null && !intoSea && hub.drainage.next(pb.node) != NONE) into = hub.drainage.wetLakeAt(hub.drainage.next(pb.node));
        if (into != null) p.lakeAt = Math.floor(into.water);
        double[] t = new double[p.segs + 1];
        // Each half meanders on its own and comes back to the course at both of its ends, in the
        // same direction, so pieces and tributaries still meet where they did.
        long hA = Hash.mix(hash + 1), hB = Hash.mix(hash + 2);
        Courses.meanderHalf(course, 0, 0.5, omegaA, mA, hA, p, 0, halfA, t);
        Courses.meanderHalf(course, 0.5, 1, omegaB, mB, hB, p, halfA, halfB, t);
        // Loops of one river may come close but never touch: two water levels would meet in one
        // channel. Where they would, the river swings less.
        for (int tries = 0; tries < 8 && (omegaA > 0 || omegaB > 0) && Courses.pinched(p, t, wA, wN, wB); tries++) {
            omegaA *= 0.82;
            omegaB *= 0.82;
            Courses.meanderHalf(course, 0, 0.5, omegaA, mA, hA, p, 0, halfA, t);
            Courses.meanderHalf(course, 0.5, 1, omegaB, mB, hB, p, halfA, halfB, t);
        }
        if (kinky) hub.courses.kinks(p, omegaA, omegaB, wN);
        if (intoSea && omegaA > 0) {
            // The first half of a river's last piece must stay on land: the water only comes down
            // to the sea's level after the node. A loop out into a bay there would stand above it.
            TerrainEngine.Column cc = new TerrainEngine.Column();
            for (int k = 1; k < halfA; k++) {
                if (hub.falls.groundAt(p.x[k], p.z[k], cc) < EngineSettings.SEA_LEVEL - 0.5) {
                    omegaA = 0;
                    Courses.meanderHalf(course, 0, 0.5, 0, mA, hA, p, 0, halfA, t);
                    break;
                }
            }
        }
        hub.courses.sway(p, course, t, n, main, isMain ? down : NONE);
        if (river != null) {
            long above = hub.courses.mainUpstream(down);
            RiverPiece higher = above == NONE ? null : hub.courses.cachedPiece(above);
            double met = Courses.endWhereMet(p, river, halfA, hub.levels.surf(n));
            // (The river above that place comes first on the way, so what it says counts.)
            double sooner = higher == null || higher == river ? Double.NaN : Courses.endWhereMet(p, higher, halfA, hub.levels.surf(n));
            if (!Double.isNaN(sooner)) met = sooner;
            if (!Double.isNaN(met) && Math.abs(met - joinLevel) > 0.05) p.pb = hub.falls.profile(n).endingAt(met, joinRoom);
        }
        if (brook) hub.courses.keepClear(p, t, n, isMain && hub.levels.acc(down) < RIVER_MIN_ACC);
        p.minX = p.minZ = Double.MAX_VALUE;
        p.maxX = p.maxZ = -Double.MAX_VALUE;
        for (int k = 0; k <= p.segs; k++) {
            p.w[k] = t[k] < 0.5 ? MathUtil.lerp(t[k] * 2, wA, wN) : MathUtil.lerp((t[k] - 0.5) * 2, wN, wB);
            p.minX = Math.min(p.minX, p.x[k]);
            p.maxX = Math.max(p.maxX, p.x[k]);
            p.minZ = Math.min(p.minZ, p.z[k]);
            p.maxZ = Math.max(p.maxZ, p.z[k]);
        }
        p.bends();
        if (p.bar != null) Courses.widen(p, t, isMain, intoSea);
        if (main == NONE && !intoSea && p.pb.at.length == 0) rise(p, head);
        if (main == NONE) hub.springs.source(p, n, a, halfA, head, hash);
        if (!dry) {
            boolean from = main != NONE && hub.streams.stream(main) == DRY && hub.drainage.wetLakeAt(main) == null, to = isMain && hub.streams.stream(down) == DRY;
            if (from || to) {
                p.margin = new double[p.segs + 1];
                for (int k = 0; k <= p.segs; k++) {
                    double open = Math.min(from ? MathUtil.smoothstep(0, 0.45, t[k]) : 1, to ? MathUtil.smoothstep(1, 0.55, t[k]) : 1);
                    double w = Math.min(p.w[k], MathUtil.lerp(open, 2.4, p.w[k]));
                    p.margin[k] = 0.5 * (p.w[k] - w);
                    p.w[k] = w;
                }
            }
        }
        // A stream may also cross the beach before it joins a river in the sea.
        boolean low = !intoSea && p.surface(1, 0, true) < EngineSettings.SEA_LEVEL + 3;
        if (intoSea || low) {
            // Find where the channel crosses the shoreline, walking down the piece.
            TerrainEngine.Column c = new TerrainEngine.Column();
            double len = 0;
            boolean found = false;
            for (int k = 0; k < p.segs; k++) {
                double sx = p.x[k + 1] - p.x[k], sz = p.z[k + 1] - p.z[k];
                double sl = Math.sqrt(sx * sx + sz * sz);
                if (!found && (low || k >= p.segs / 2)) {
                    for (double q = 0; q < sl; q += 3) {
                        if (hub.falls.groundAt(p.x[k] + sx * q / sl, p.z[k] + sz * q / sl, c) < EngineSettings.SEA_LEVEL - 0.5) {
                            p.coastTg = (k + q / sl) / p.segs;
                            found = true;
                            break;
                        }
                    }
                }
                len += sl;
            }
            p.length = len;
            if (low) {
                // Only when the stream really ends in the sea: one that crosses a low hollow and
                // climbs back onto land to its river keeps its own water.
                found &= hub.falls.groundAt(p.x[p.segs], p.z[p.segs], c) < EngineSettings.SEA_LEVEL - 0.5;
                // (Nor does one that goes on for long: in the floor of a rift lower than the sea a river lay a block deep in its own water, and climbed out of it.)
                long on = hub.drainage.next(down);
                found &= on != NONE && (hub.drainage.ocean(on) || hub.drainage.next(on) != NONE && hub.drainage.ocean(hub.drainage.next(on)));
                p.coastal = found;
                if (found && p.coastTg > 0.5) p.tribToSea = Math.max(0, p.surface(1, 0, true) - (EngineSettings.SEA_LEVEL - 0.95));
            }
        }
        if (!dry && !p.falls() && into == null && (main == NONE || hub.drainage.wetLakeAt(main) == null)) comeDown(p, head, n, main, down);
        // (Not where a small fall stands by the source: it became a ribbon in a slit.)
        if (p.trickle >= 0 && p.stand == null && !p.falls()) trickle(p, p.trickle);
        if (!dry && p.falls()) lips(p, t);
        double wetN = hub.levels.wetness(n);
        double greenN = hub.levels.green(n);
        p.country(main == NONE ? wetN : 0.5 * (hub.levels.wetness(main) + wetN), wetN, intoSea ? wetN : 0.5 * (wetN + hub.levels.wetness(down)),
                main == NONE ? greenN : 0.5 * (hub.levels.green(main) + greenN), greenN, intoSea ? greenN : 0.5 * (greenN + hub.levels.green(down)));
        if (!dry) {
            double sN = strength(n), sA = main == NONE ? sN : 0.5 * (sN + strength(main)), sB = intoSea ? 0.6 * sN : 0.5 * (sN + strength(down));
            // (Quickest where it comes down in steps, and at a fall.)
            for (int k = 0; k <= p.segs; k++) p.power[k] = MathUtil.lerp(p.falls() ? 0.6 : 0.3 * (1 - p.calm[k]), along(t[k], sA, sN, sB), 1);
            double lN = load(n), lA = main == NONE ? lN : 0.5 * (lN + load(main)), lB = intoSea ? 0.7 * lN : 0.5 * (lN + load(down));
            for (int k = 0; k <= p.segs; k++) p.load[k] = along(t[k], lA, lN, lB);
        }
        if (!dry && into != null && !p.falls() && p.surface(p.spring ? 0.5 : 0, 0, true) > p.lakeAt + 1) hub.shores.downToLake(p, new TerrainEngine.Column());
        if (!dry) p.gather();
        p.turn();
        valley(p, course, t, n, main, isMain ? down : NONE);
        boolean fillA = main != NONE && hub.drainage.sediment(main) > Double.NEGATIVE_INFINITY, fillN = hub.drainage.sediment(n) > Double.NEGATIVE_INFINITY, fillB = !intoSea && hub.drainage.sediment(down) > Double.NEGATIVE_INFINITY;
        if (!dry && (fillA || fillN || fillB)) p.fill = new double[]{fillA || fillN ? 1 : 0, 1, fillN || fillB ? 1 : 0};
        p.blocks();
        p.steps();
        if (!dry && into == null && !p.falls()) p.arch = hub.springs.arch(p, hash);
        if (isMain && !dry && main != NONE && into == null && wN > 5 && st < 0.4 && !p.falls()) {
            hub.mouths.leaveArm(p, n, wN, hash);
            hub.mouths.branch(p, n, wN, hash);
        }
        return p;
    }

    /** The valley of a piece: its strength along the river, and its floor along the course without the bends. */
    private void valley(RiverPiece p, Courses.Course course, double[] t, long n, long main, long down) {
        double vN = hub.levels.vale(n, hub.streams.wide(hub.levels.acc(n))), vA = main == NONE ? vN : 0.5 * (vN + hub.levels.vale(main, hub.streams.wide(hub.levels.acc(main)))), vB = down == NONE ? vN : 0.5 * (vN + hub.levels.vale(down, hub.streams.wide(hub.levels.acc(down))));
        for (int k = 0; k <= p.segs; k++) p.vale[k] = p.dry ? 0.5 : along(t[k], vA, vN, vB);
        double lN = hub.levels.floor(n, true), rN = hub.levels.floor(n, false);
        double gN = hub.levels.canyon(n, hub.streams.wide(hub.levels.acc(n))), gA = main == NONE ? gN : 0.5 * (gN + hub.levels.canyon(main, hub.streams.wide(hub.levels.acc(main)))), gB = down == NONE ? gN : 0.5 * (gN + hub.levels.canyon(down, hub.streams.wide(hub.levels.acc(down))));
        for (int k = 0; k <= p.segs; k++) p.canyon[k] = along(t[k], gA, gN, gB);
        if (!p.dry && !p.falls()) {
            double cN = slot(n, vN), cA = main == NONE ? cN : 0.5 * (cN + slot(main, hub.levels.vale(main, hub.streams.wide(hub.levels.acc(main))))), cB = down == NONE ? cN : 0.5 * (cN + slot(down, hub.levels.vale(down, hub.streams.wide(hub.levels.acc(down)))));
            for (int k = 0; k <= p.segs; k++) p.slot[k] = along(t[k], cA, cN, cB);
        }
        if (p.dry || p.falls() || lN + rN < 6) return;
        double lA = main == NONE ? 0 : 0.5 * (lN + hub.levels.floor(main, true)), rA = main == NONE ? 0 : 0.5 * (rN + hub.levels.floor(main, false));
        double lB = down == NONE ? 0.5 * lN : 0.5 * (lN + hub.levels.floor(down, true)), rB = down == NONE ? 0.5 * rN : 0.5 * (rN + hub.levels.floor(down, false));
        double dN = hub.drainage.ground(n) - hub.levels.surf(n), dA = main == NONE ? dN : 0.5 * (dN + hub.drainage.ground(main) - hub.levels.surf(main)), dB = down == NONE ? dN : 0.5 * (dN + hub.drainage.ground(down) - hub.levels.surf(down));
        double sN = sides(n), sA = main == NONE ? sN : 0.5 * (sN + sides(main)), sB = down == NONE ? sN : 0.5 * (sN + sides(down));
        double[] q = new double[2], axis = p.axis = new double[(RiverPiece.AXIS + 1) * RiverPiece.AT], cp = course.cp;
        double widest = 0;
        for (int i = 0; i <= RiverPiece.AXIS; i++) {
            double u = i / (double) RiverPiece.AXIS, vale = along(u, vA, vN, vB);
            course.at(u, q);
            int o = i * RiverPiece.AT;
            axis[o] = q[0];
            axis[o + 1] = q[1];
            double vx = Courses.cubD(cp[0], cp[2], cp[4], cp[6], u), vz = Courses.cubD(cp[1], cp[3], cp[5], cp[7], u), l = Math.max(1e-9, Math.hypot(vx, vz));
            axis[o + 2] = vx / l;
            axis[o + 3] = vz / l;
            axis[o + 4] = along(u, lA, lN, lB);
            axis[o + 5] = along(u, rA, rN, rB);
            axis[o + 6] = RiverLevels.terraces(vale, axis[o + 4]);
            axis[o + 7] = RiverLevels.terraces(vale, axis[o + 5]);
            axis[o + 8] = Math.max(0, along(u, dA, dN, dB));
            axis[o + 9] = along(u, sA, sN, sB);
            p.axisX0 = i == 0 ? q[0] : Math.min(p.axisX0, q[0]);
            p.axisX1 = i == 0 ? q[0] : Math.max(p.axisX1, q[0]);
            p.axisZ0 = i == 0 ? q[1] : Math.min(p.axisZ0, q[1]);
            p.axisZ1 = i == 0 ? q[1] : Math.max(p.axisZ1, q[1]);
            widest = Math.max(widest, Math.max(axis[o + 4], axis[o + 5]));
            p.axisWide = Math.max(p.axisWide, Math.max(axis[o + 4] + axis[o + 6], axis[o + 5] + axis[o + 7]));
        }
        // The foot of the sides is scalloped by the bends that once ran there, the longer the wider the floor is.
        // (Short and deep scallops made cliffs of its sides.)
        double sway = 9 + 0.2 * widest;
        p.mix(Math.max(83, 5 * sway), sway);
        p.mix(8 + 1.8 * sway, 0.3 * sway);
        for (double part : p.mix) p.sway += part;
        p.sway += 6.4; // (and the small folds: see Water#fray)
        int last = RiverPiece.AXIS * RiverPiece.AT;
        double lead = Math.max(1e-9, Math.hypot(axis[last] - axis[0], axis[last + 1] - axis[1]));
        p.leadX = (axis[last] - axis[0]) / lead;
        p.leadZ = (axis[last + 1] - axis[1]) / lead;
        p.plain = new double[(2 * RiverPiece.AXIS + 1) * RiverPiece.STEP];
        for (int i = 0, k = 0; i <= 2 * RiverPiece.AXIS; i++) {
            // (Beyond the ends of the piece straight on.)
            int j = i - RiverPiece.AXIS / 2, in = Math.max(0, Math.min(RiverPiece.AXIS, j)), o = in * RiverPiece.AT, to = i * RiverPiece.STEP;
            double u = j / (double) RiverPiece.AXIS, tg = u, on = (j - in) * lead / RiverPiece.AXIS;
            if (u > 0 && u < 1) {
                while (k < p.segs - 1 && t[k + 1] < u) k++;
                tg = (k + MathUtil.clamp((u - t[k]) / Math.max(1e-9, t[k + 1] - t[k]), 0, 1)) / p.segs;
            }
            double f = MathUtil.clamp(tg, 0, 1) * p.segs;
            int g = Math.min(p.segs - 1, (int) f);
            p.plain[to] = axis[o] + on * axis[o + 2];
            p.plain[to + 1] = axis[o + 1] + on * axis[o + 3];
            p.plain[to + 2] = p.bank(tg);
            p.lowest = i == 0 ? p.plain[to + 2] : Math.min(p.lowest, p.plain[to + 2]);
            p.highLeast = i == 0 ? 0.76 * axis[o + 8] : Math.min(p.highLeast, 0.76 * axis[o + 8]);
            p.highMost = Math.max(p.highMost, 0.76 * axis[o + 8]);
            p.plain[to + 3] = MathUtil.lerp(f - g, p.green[g], p.green[g + 1]);
            p.plain[to + 4] = MathUtil.lerp(f - g, p.vale[g], p.vale[g + 1]);
        }
    }

    /** How far a river carries its stones, in blocks: over this way what it has with it gets finer by two thirds. */
    private static final double CARRY = 800;

    /**
     * What the river at node n has with it, from 0, fine mud, to 1, stones: what its strongest reach further up broke loose,
     * less with every block of the way since, and nothing of it below a lake, where it all sinks. Cached.
     */
    private double load(long n) {
        Tile tile = hub.nodes.tile(n);
        float known = tile.load[idx(n)];
        if (!Float.isNaN(known)) return known;
        double most = strength(n), way = 0;
        long at = n;
        for (int i = 0; i < 9 && hub.drainage.wetLakeAt(at) == null; i++) {
            long up = hub.courses.mainUpstream(at);
            if (up == NONE) break;
            way += Math.hypot(hub.nodes.nodeX(up) - hub.nodes.nodeX(at), hub.nodes.nodeZ(up) - hub.nodes.nodeZ(at));
            at = up;
            if (hub.drainage.wetLakeAt(at) != null) break;
            most = Math.max(most, strength(at) * Math.exp(-way / CARRY));
        }
        return tile.load[idx(n)] = (float) most;
    }

    /**
     * How strong the current is at node n, from 0, hardly moving, over 1/2, a lively river, to 1, a torrent: the power
     * that the water has to spend on each block of its bed, which is discharge times slope over width. By it the bed is
     * mud, sand, gravel or stones, the channel shallow or scoured and its outer bank undercut, and by it the water
     * carries along what floats in it.
     */
    private double strength(long n) {
        Tile tile = hub.nodes.tile(n);
        float known = tile.power[idx(n)];
        if (!Float.isNaN(known)) return known;
        // (Over some way up and down the river: it keeps one level for long and then comes down in a few steps, but its water runs all along.)
        long from = n, to = n;
        double way = 0;
        for (int i = 0; i < 3 && (i == 0 || hub.drainage.wetLakeAt(from) == null); i++) {
            long up = hub.courses.mainUpstream(from);
            if (up == NONE) break;
            way += Math.hypot(hub.nodes.nodeX(up) - hub.nodes.nodeX(from), hub.nodes.nodeZ(up) - hub.nodes.nodeZ(from));
            from = up;
        }
        for (int i = 0; i < 3 && !hub.drainage.ocean(to) && (i == 0 || hub.drainage.wetLakeAt(to) == null); i++) {
            long down = hub.drainage.next(to);
            if (down == NONE) break;
            way += Math.hypot(hub.nodes.nodeX(down) - hub.nodes.nodeX(to), hub.nodes.nodeZ(down) - hub.nodes.nodeZ(to));
            to = down;
        }
        double slope = Math.max(0, hub.levels.surf(from) - (hub.drainage.ocean(to) ? EngineSettings.SEA_LEVEL - 1 : hub.levels.surf(to))) / Math.max(G, way), w = hub.streams.wide(hub.levels.acc(n));
        // On a long level stretch what counts is how far the river comes down further on; and even on a plain by the sea a big one moves.
        double far = 0;
        long at = to;
        for (int i = 3; i < 16 && !hub.drainage.ocean(at) && hub.drainage.wetLakeAt(at) == null; i++) {
            long down = hub.drainage.next(at);
            if (down == NONE) break;
            far += Math.hypot(hub.nodes.nodeX(down) - hub.nodes.nodeX(at), hub.nodes.nodeZ(down) - hub.nodes.nodeZ(at));
            at = down;
        }
        slope = Math.max(slope, 0.8 * Math.max(0, hub.levels.surf(from) - (hub.drainage.ocean(at) ? EngineSettings.SEA_LEVEL - 1 : hub.levels.surf(at))) / Math.max(10 * G, way + far)) + 0.0015;
        double v = Math.log(StrictMath.pow(w, 1.08) * slope / WEAK) / Math.log(STRONG / WEAK);
        return tile.power[idx(n)] = (float) MathUtil.clamp(v, 0, 1); // the same value whoever computes it
    }

    /** That power (width times slope, in blocks) of water that hardly moves, and of a torrent. */
    private static final double WEAK = 0.015, STRONG = 0.9;

    /** How much the valley at node n, so strong, is only the river's own cut (see {@link RiverPiece#slot}). */
    private double slot(long n, double vale) {
        return hub.streams.stream(n) != WATER || hub.drainage.wetLakeAt(n) != null ? 0 : MathUtil.smoothstep(0.3, 0.7, vale) * MathUtil.smoothstep(4, 6.5, hub.streams.bedWidth(n, hub.levels.acc(n))) * (1 - MathUtil.smoothstep(4, 40, hub.levels.floor(n, true) + hub.levels.floor(n, false)));
    }

    /** Between the values at a piece's start, node and end, without a corner in any of them. */
    private static double along(double t, double a, double n, double b) {
        return t < 0.5 ? MathUtil.lerp(MathUtil.smoothstep(0, 1, 2 * t), a, n) : MathUtil.lerp(MathUtil.smoothstep(0, 1, 2 * t - 1), n, b);
    }

    /** How steep the sides of valleys are around node n, 0..1: hard rock, young land and dry country keep them so. */
    private double sides(long n) {
        return 0.42 + 0.5 * (hub.nodes.wise(n).hard[idx(n)] - 0.5) + 0.25 * (0.5 - hub.levels.wetness(n));
    }

    /**
     * How high the land stands at a column in the broad valley of a river (after {@link RiverPiece#nearest}): a level floor
     * in which the river winds, then its sides, here gentle, there steep; in a deep valley former floors are left on
     * them as terraces. {@code level} is that of the floor, {@code land} the land's; what is higher than {@code known}
     * need not be exact. Into out.beyond goes how far outside of it all the column lies.
     * It is the lowest of what the points of the middle line give, each by itself: so nothing leaps where the nearest
     * of them changes. (From the nearest alone there were stripes and cliffs on the hills around a bend.)
     */
    double valleyAround(RiverPiece p, double x, double z, double level, double land, double known, Water out) {
        double lowest = Double.POSITIVE_INFINITY, beyond = 1e9, sway = Double.NaN, climb = VALLEY_CLIMB + 3 * p.w[p.segs / 2], limit = Math.min(known, land + 4), cut = 0;
        double[] a = p.axis, apart = out.apart;
        int nearest = out.nearest;
        // (The nearest first: then it is plain how far away a point has no say.)
        for (int i = -1; i <= RiverPiece.AXIS; i++) {
            if (i == nearest || i >= 0 && apart[i] >= cut) continue;
            int k = i < 0 ? nearest : i, o = k * RiverPiece.AT;
            double dist = Math.sqrt(apart[k]);
            // (By degrees around the end of the line, where one side passes into the other.)
            double left = 0.5 + 0.5 * (a[o + 2] * (z - a[o + 1]) - a[o + 3] * (x - a[o])) / Math.max(1e-6, dist);
            double half = a[o + 5] + left * (a[o + 4] - a[o + 5]), treads = a[o + 7] + left * (a[o + 6] - a[o + 7]), past = dist - half, near = Math.min(1, half / 14);
            beyond = Math.min(beyond, past - treads);
            if (lowest != level && Double.isNaN(sway)) {
                if (past + near * p.sway <= 0) lowest = level;
                else if (past - treads - p.sway < p.runUp(limit - level, land - level)) sway = sway(p, x, z, out);
            }
            if (lowest != level && !Double.isNaN(sway)) {
                double foot = past + near * sway, hill = Math.max(p.steep, (land + 4 - level - 0.76 * a[o + 8]) / climb);
                lowest = foot <= 0 ? level : Math.min(lowest, level + valleySlope(foot, treads, a[o + 8], a[o + 9] + out.sideLie, out.sideKept, hill));
            }
            if (i >= 0) continue;
            if (lowest == level && beyond <= -8) break;
            double away = lowest == level ? 0 : p.runUp(Math.min(lowest, limit) - level, land - level) + (Double.isNaN(sway) ? p.sway : Math.max(0, -sway));
            cut = Math.max(0, p.axisWide + Math.max(beyond, away));
            cut *= cut;
        }
        out.beyond = beyond;
        return lowest;
    }

    /** How far the foot of a valley's side stands back at a column (or forward, below 0). The rivers near it share the noise. */
    double sway(RiverPiece p, double x, double z, Water out) {
        double sum = 0;
        for (int i = 0; i < GRAINS; i++) {
            if (p.mix[i] == 0) continue;
            if (Double.isNaN(out.grain[i])) {
                double f = 1 / (double) (1 << FINEST + i);
                out.grain[i] = bedNoise.sample((x + 9100) * f + 17.3 * i, (z - 4770) * f - 9.7 * i);
            }
            sum += p.mix[i] * out.grain[i];
        }
        sum += out.fray;
        if (Double.isNaN(out.sideLie)) {
            out.sideLie = 0.9 * bedNoise.sample(x / 170 - 21.4, z / 170 + 66.3);
            out.sideKept = bedNoise.sample(x / 310 + 40.2, z / 310 - 8.5);
        }
        return sum;
    }

    /** Sizes of that noise: so many, the finest of them 2 to the power of FINEST blocks wide. */
    static final int GRAINS = 5, FINEST = 4;

    /** The gentlest and the steepest sides of such a valley. */
    static final double GENTLE = 0.26, STEEPEST = 0.9;

    /** How high above its floor the side of such a valley stands so many blocks past its foot; above the terraces it goes on as the slope of the hills. */
    private static double valleySlope(double foot, double treads, double deep, double lie, double kept, double hill) {
        double low = 0.42 * deep, high = 0.76 * deep, slope = MathUtil.lerp(MathUtil.clamp(lie, 0, 1), GENTLE, STEEPEST);
        // (It rises out of the floor by degrees.)
        double past = Math.sqrt(foot * foot + 16) - 4 - low / slope;
        if (past <= 0) return low + slope * past;
        double first = 0.6 * treads * MathUtil.smoothstep(-0.15, 0.25, kept), second = 0.4 * treads * MathUtil.smoothstep(0.15, -0.25, kept - 0.1);
        double up = low + 0.02 * Math.min(past, first);
        past -= first;
        if (past <= 0) return up;
        double over = past - (high - low) / slope;
        if (over <= 0) return up + slope * past;
        return up + high - low + 0.02 * Math.min(over, second) + Math.max(0, over - second) * hill;
    }

    /**
     * Lets a stream begin at the height of the land where it really is. Its level comes from the
     * lattice, but its course does not run exactly through the nodes: on a slope the first water lay
     * in a pit blocks deep, or on a mound of its own.
     */
    private void rise(RiverPiece p, FallProfile head) {
        TerrainEngine.Column c = new TerrainEngine.Column();
        double[] want = new double[33];
        Arrays.fill(want, Double.NaN);
        for (int i = 0; i <= 15; i++) {
            double at = (p.trib ? 0.5 + i / 64.0 : 0.5 + i / 32.0) * p.segs;
            int k = Math.min(p.segs - 1, (int) at);
            want[i] = hub.falls.groundAt(MathUtil.lerp(at - k, p.x[k], p.x[k + 1]), MathUtil.lerp(at - k, p.z[k], p.z[k + 1]), c) - 0.7;
        }
        p.pb = p.pb.along(want);
        // The dry hollow above comes down to the new beginning.
        if (p.pa != null && p.pa == head) p.pa = new FallProfile(head.node, Math.max(p.pb.top + 0.5, head.top), Math.max(0.5, head.top - p.pb.top), head.len);
    }

    /**
     * On a slope the land falls away under a winding river faster than its level does from node to node, and it
     * would run along on a dam. So between the ends of the piece, where it meets its neighbours, the water comes
     * down with the lower of its banks.
     */
    private void comeDown(RiverPiece p, FallProfile head, long n, long main, long down) {
        boolean whole = p.trib || p.coastal, filled = hub.drainage.sediment(n) > Double.NEGATIVE_INFINITY || main != NONE && hub.drainage.sediment(main) > Double.NEGATIVE_INFINITY
                || !hub.drainage.ocean(down) && hub.drainage.sediment(down) > Double.NEGATIVE_INFINITY;
        double level = p.surface(p.spring ? 0.5 : 0, 0, false), end = p.surface(1, 0, false);
        if (filled || level - end < 2) return;
        double[] a = new double[33], b = new double[33];
        for (int i = 0; i <= 32; i++) {
            a[i] = p.pa == null ? 0 : p.pa.surface(i / 32.0, 0, false, 0);
            b[i] = p.pb.surface(i / 32.0, 0, false, 0);
        }
        TerrainEngine.Column c = new TerrainEngine.Column();
        double lastX = 0, lastZ = 0, most = 0, all = 0;
        double[] ways = new double[65];
        // (Point 32 is the node itself: the end of the link above it and the beginning of the one below.)
        int first = p.spring ? 32 : 16, last = whole ? 64 : 48;
        for (int i = first; i <= last; i++) {
            double tau = (i <= 32 ? i : i - 32) / 32.0, tg = i <= 32 ? tau - 0.5 : p.coastal && p.coastTg > 0.5 ? 0.5 + tau * (p.coastTg - 0.5) : p.trib ? 0.5 + 0.5 * tau : 0.5 + tau;
            int k = Math.min(p.segs - 1, (int) (tg * p.segs));
            double t = tg * p.segs - k, vx = p.x[k + 1] - p.x[k], vz = p.z[k + 1] - p.z[k], l = Math.max(1e-9, Math.hypot(vx, vz));
            double x = p.x[k] + t * vx, z = p.z[k] + t * vz, side = (0.5 * MathUtil.lerp(t, p.w[k], p.w[k + 1]) + 3) / l, way = i == first ? 0 : Math.hypot(x - lastX, z - lastZ);
            lastX = x;
            lastZ = z;
            all += ways[i] = way;
            if (i == last || i == first && !p.spring) continue;
            double bank = Math.min(hub.falls.groundAt(x - vz * side, z + vx * side, c), hub.falls.groundAt(x + vz * side, z - vx * side, c)), was = i <= 32 && !p.spring ? a[i] : b[Math.max(0, i - 32)];
            double want = Math.max(end, Math.min(was, bank - 0.7));
            // (In rapids, not in a fall.)
            if (i > first) want = Math.max(want, level - way * MathUtil.clamp((level - bank) / Math.max(1, way), 0.3, 0.9));
            level = Math.min(level, want);
            most = Math.max(most, was - level);
            if (i <= 32) a[i] = level;
            if (i >= 32) b[i - 32] = level;
        }
        // (It begins early enough to be down at the end: on a spur of land it kept its height to the last, stood above
        // the ground on both sides and fell in one sheet.)
        double top = first >= 32 ? b[first - 32] : a[first], rate = Math.max(0.55, 1.3 * (top - end) / Math.max(1, all));
        for (int i = last - 1; i > first; i--) {
            double cap = (i + 1 <= 32 ? a[i + 1] : b[i - 31]) + rate * ways[i + 1], was = i <= 32 ? a[i] : b[i - 32];
            if (was <= cap) continue;
            most = Math.max(most, was - cap);
            if (i <= 32) a[i] = cap;
            if (i >= 32) b[i - 32] = cap;
        }
        if (most < 0.5) return;
        p.pb = new FallProfile(p.pb.node, p.pb.len, b);
        if (!p.spring) p.pa = new FallProfile(p.pa.node, p.pa.len, a);
        // (The hollow may have been fitted to a higher beginning before: see rise. It ended in a wall there.)
        else if (p.pa != null) p.pa = new FallProfile(head.node, Math.max(p.pb.top + 0.5, head.top), Math.max(0.5, head.top - p.pb.top), head.len);
    }

    /**
     * A brook spreads over the lip of a high fall and in the basin under it: two blocks wide all the way it stood in a slot.
     * (By the place along the link only, so that both pieces that share the link agree.)
     */
    private static void lips(RiverPiece p, double[] t) {
        for (int k = 0; k <= p.segs; k++) {
            boolean up = t[k] < 0.5;
            if (up && p.pa == null) continue;
            double s = up ? (t[k] - 0.5) * p.pa.len : p.down(t[k]) * p.pb.len;
            for (int side = p.pa == null ? 1 : 0; side < 2; side++) {
                FallProfile link = side == 0 ? p.pa : p.pb;
                for (int i = 0; i < link.at.length; i++) {
                    if (link.height[i] < 5) continue;
                    double d = s - (side == 0 ? link.at[i] - 1 : link.at[i]) * link.len;
                    double near = MathUtil.smoothstep(-15, -3, d) * (1 - MathUtil.smoothstep(7, 22, d));
                    if (near > 0) p.w[k] = Math.max(p.w[k], MathUtil.lerp(near, p.w[k], 3.4 + Math.min(1.4, link.height[i] / 12)));
                }
            }
        }
    }

    /** The first water of a brook that has no pool: a trickle, as wide as further down only after some steps. */
    private static void trickle(RiverPiece p, int at) {
        double way = 0;
        for (int k = p.pool ? at + 1 : at; k <= p.segs && way < 26; k++) {
            if (k > at) way += Math.hypot(p.x[k] - p.x[k - 1], p.z[k] - p.z[k - 1]);
            p.w[k] = Math.min(p.w[k], MathUtil.lerp(MathUtil.smoothstep(3, 22, way), 1.9, p.w[k]));
        }
    }

    /**
     * Where a river that is to end at (x, z) reaches the sea: null when it is there already, or else a place in the water
     * near by, best straight on (dx, dz). (On a coast that runs on past its last point the river ended blind some way from the sea.)
     */
    private double[] seaward(double x, double z, double dx, double dz) {
        TerrainEngine.Column c = new TerrainEngine.Column();
        if (hub.falls.groundAt(x, z, c) < EngineSettings.SEA_LEVEL - 1.5) return null;
        double on = Math.atan2(dz, dx);
        for (int r = 8; r <= 96; r += 8) {
            for (int q = 0; q <= 12; q++) {
                double turn = on + (q % 2 == 0 ? q / 2 : -(q + 1) / 2) * Math.PI / 12, ux = Math.cos(turn), uz = Math.sin(turn);
                if (hub.falls.groundAt(x + ux * r, z + uz * r, c) < EngineSettings.SEA_LEVEL - 2 && hub.falls.groundAt(x + ux * (r + 12), z + uz * (r + 12), c) < EngineSettings.SEA_LEVEL - 2)
                    return new double[]{x + ux * (r + 8), z + uz * (r + 8)};
            }
        }
        return null;
    }

    /**
     * How far off the open stretches of a river are that goes through a tunnel under a gentle mountain (see {@link Springs#arch}): over
     * the tunnel the mountain does not stand back from it and is whole. To both ends it comes down like a mountain does, see {@link LakeShores#stands}.
     */
    double open(RiverPiece p, double x, double z, double near, List<RiverPiece> rivers, Water w) {
        double by = 1e9, above = 1e9, below = 1e9;
        for (int k = 0; k < p.segs; k++) {
            double vx = p.x[k + 1] - p.x[k], vz = p.z[k + 1] - p.z[k], len2 = vx * vx + vz * vz;
            double t = len2 == 0 ? 0 : MathUtil.clamp(((x - p.x[k]) * vx + (z - p.z[k]) * vz) / len2, 0, 1), d = Courses.half(p.x[k] + t * vx, p.z[k] + t * vz, x, z);
            if (k < p.arch[0]) above = Math.min(above, d);
            else if (k >= p.arch[1]) below = Math.min(below, d);
            else by = Math.min(by, d);
        }
        // (A round back, not an edge; rounder further out.)
        double least = Math.min(above, below), soft = Math.min(10 + 0.22 * by, 0.45 * least + 1), open = least - soft * Math.log(1 + Math.exp(-Math.abs(above - below) / soft));
        w.close = Math.max(w.close, MathUtil.smoothstep(Math.max(50, Math.min(170, p.reach - 6)), 40, by));
        // (Where another river comes near there is no roof, see {@link #under}: there this one is open too. Else the mountain stood beside it as a wall.)
        return MathUtil.lerp(MathUtil.smoothstep(24, 54, others(p, x, z, rivers, false)), Math.min(near, open), open + 18 * MathUtil.smoothstep(0, 45, open - by));
    }

    /**
     * The hill over a river that goes through it underground. The land stands there as if there were no river, and below it goes a
     * passage: an arch at both ends, at the foot of a rock wall where the valley narrows, a hall in the middle, and where it is long
     * a hole in the roof that has fallen in. The bed and the water come down through it as they would outside. {@code land}: the ground without the river.
     */
    void under(double x, double z, double land, List<RiverPiece> rivers, Water w, TerrainEngine.Column out) {
        for (RiverPiece p : rivers) {
            if (p.arch == null || w.lake) continue;
            boolean great = p.arch.length > 3;
            // The nearest place of the stretch under the hill, and how far off the rest of the river is.
            double best = p.reach * p.reach, rest = 4 * best, l = 0, half = 0, tg = 0;
            for (int k = 0; k < p.segs; k++) {
                double vx = p.x[k + 1] - p.x[k], vz = p.z[k + 1] - p.z[k], len2 = vx * vx + vz * vz;
                double t = len2 == 0 ? 0 : MathUtil.clamp(((x - p.x[k]) * vx + (z - p.z[k]) * vz) / len2, 0, 1);
                double dx = p.x[k] + t * vx - x, dz = p.z[k] + t * vz - z, d2 = dx * dx + dz * dz;
                if (k < p.arch[0] || k >= p.arch[1]) {
                    rest = Math.min(rest, d2);
                    continue;
                }
                if (d2 >= best) continue;
                best = d2;
                l = MathUtil.lerp(t, p.way[k], p.way[k + 1]);
                half = 0.5 * MathUtil.lerp(t, p.w[k], p.w[k + 1]);
                tg = (k + t) / p.segs;
            }
            if (best >= p.reach * p.reach) continue;
            double from = p.way[(int) p.arch[0]], to = p.way[(int) p.arch[1]], length = to - from, d = Math.sqrt(best);
            rest = Math.min(Math.sqrt(rest), others(p, x, z, rivers, true));
            // The hill stands where the river under it is nearer than the rest of the river. (All of this goes over smoothly, or a wall
            // ran through the country. The valley ends in a pocket at the foot of the rock, not square across.)
            double side = Math.max(0, Math.min(d, rest) - half - 2);
            double in = rest - d + Math.hypot(side, Math.min(14, 0.9 * side)) - side + 1.6 * bedNoise.sample(x / 7.5 + 4.4, z / 7.5 - 19.7);
            double part = MathUtil.smoothstep(0, great ? 7 + 0.3 * side : 3.5 + 0.25 * side, in) * MathUtil.smoothstep(24, 64, others(p, x, z, rivers, false));
            if (great && d < 18 && (l < from + 5 || l > to - 5)) {
                // (Before the tunnel the banks stand back too: out of a narrow gully only a slit of the mouth was seen.)
                double low = Math.max(Math.floor(p.surface(tg, 0, true) + 1e-4) + 1, p.bank(tg, 5)) + 1.1 * Math.max(0, rest - half - 5);
                double by = MathUtil.smoothstep(18, 9, d);
                if (Double.isNaN(w.surface)) w.ground = Math.min(w.ground, MathUtil.lerp(by, w.ground, low));
                out.hills *= 1 - by * MathUtil.smoothstep(half + 13, half + 5, Math.min(rest, d + 4));
            }
            if (part <= 0) continue;
            double ground = Math.max(w.ground, MathUtil.lerp(part, w.ground, land));
            // (What stands of the gentle mountain over it comes on top later, with the hills.)
            double roof = great ? ground + hub.shores.stands(x, z, out.hills, hub.shores.hillRoom(x, z, out.mountainSize(w), out.hillSize, w, out.lakes), out.mountainSize(w), w, out.lakes) : ground;
            double middle = Math.min(1, Math.abs(l - 0.5 * (from + to)) / (0.5 * length)), hall = length < 26 ? 0 : MathUtil.smoothstep(0.55, 0.1, middle);
            double wide = (great ? 1.5 * half + 5 : 1.15 * half + 1.7) + 2.4 * hall + 0.9 * bedNoise.sample(x / 8.0 - 31.2, z / 8.0 + 6.6);
            // A hole in the roof of a long one, where it has fallen in: a broken edge, and the ground around it sinks towards it. (An ellipse looked drilled.)
            double hole = great || length <= 44 ? 9 : Math.hypot((l - from - length * (0.38 + 0.24 * (p.arch[2] * 7.3 % 1))) / 6, d / (0.95 * wide))
                    - 0.42 * bedNoise.sample(x / 5.5 + 61.3, z / 5.5 - 12.9) - 0.2 * bedNoise.sample(x / 2.4 - 7.7, z / 2.4 + 33.1);
            double sunk = 3.5 * MathUtil.smoothstep(2.1, 0.9, hole);
            if (d < wide) {
                boolean wet = !Double.isNaN(w.surface);
                int water = (int) Math.floor((wet ? w.surface : p.surface(tg, 0, true)) + 1e-4), floor = wet ? (int) Math.floor(w.ground)
                        : Math.max(water + (d > half + 1.6 ? 1 : 0), (int) Math.floor(p.bank(tg, 5) + 1e-4)); // (the ledge beside it holds the water a few blocks up the river)
                // (At the mouth of a great one the vault is lower and narrower, so the opening is round. Its edge is broken, no even wall.)
                int under = great ? (int) Math.floor(roof) - 7 : 999, least = great ? 8 + (int) Math.round(3.4 * bedNoise.sample(x / 4.3 + 18.6, z / 4.3 - 27.4)) : 0;
                double r = d / wide, high = Math.min(great ? 9 + 1.25 * wide : 4 + 0.9 * wide, great ? 1e3 : p.arch[2] - 5) * (1 + 0.3 * MathUtil.smoothstep(7, 0, in));
                int top = water + (int) Math.round(high * Math.sqrt(1 - r * r) + 0.8 * bedNoise.sample(x / 4.0 + 9.9, z / 4.0 + 2.2));
                if (under < water + high) {
                    r /= 0.6 + 0.4 * MathUtil.clamp((under - water) / high, 0, 1);
                    top = water + (int) Math.round((under - water) * Math.sqrt(Math.max(0, 1 - r * r)));
                }
                // Where the roof is too thin it has fallen in.
                if (great && (under < water + least || Math.min(l - from, to - l) < 9) || roof - top < 5 || hole < 0.9) {
                    // (Under the hole lie the stones of the roof, green with the light that comes in.)
                    if (great && w.flood) out.hills *= 1 - MathUtil.smoothstep(1.02, 0.72, r);
                    if (!wet) {
                        // (Before the mouth of a great one the banks stand back: they hid all of its round arch but the width of the river.)
                        if (great) {
                            double free = MathUtil.smoothstep(1.02, 0.72, r) * MathUtil.smoothstep(0, 4, Math.min(l - from, to - l));
                            w.ground = Math.min(w.ground, MathUtil.lerp(free, w.ground, floor));
                            out.hills *= 1 - free;
                            // (Blocks that fell from the edge, on the dry side.)
                            if (d > half + 2 && bedNoise.sample(x / 2.7 + 71.2, z / 2.7 + 9.4) > 0.38) w.ground++;
                        }
                        w.bank = Surface.ROCKS;
                        if (hole < 0.9 && bedNoise.sample(x / 3.1 + 8.8, z / 3.1 - 50.2) > 0.3) w.ground++;
                    }
                    continue;
                }
                sunk = great ? 0 : Math.min(sunk, ground - top - 4);
                if (top >= floor + 2) {
                    out.caveFloor = floor;
                    out.caveWater = wet ? water : floor;
                    out.caveTop = top;
                    out.caveIn = (byte) MathUtil.clamp(Math.min(in, 6 * (hole - 0.9)), 0, 100);
                    out.caveSlide = (byte) (wet ? w.slide : 8);
                    double kind = bedNoise.sample(x / 6.0 - 3.3, z / 6.0 + 41.8);
                    out.caveSoil = (byte) (wet ? Surface.GRAVEL : in < 6 && kind > 0.1 ? Surface.MOSSY : kind > 0.25 ? Surface.COBBLE : kind < -0.2 ? Surface.GRAVEL : Surface.STONE);
                }
            }
            w.ground = ground - sunk;
            w.surface = Double.NaN;
            w.riverWidth = 0;
            w.slide = 8;
            w.apron = 0;
            w.bank = in < 7 && side < 7 ? Surface.CRAG : Surface.SOFT;
            w.flood = w.damp = w.rush = w.dryBed = false;
        }
    }

    /** How far off the other pieces of this river are, those that end where this one begins or begin where it ends, or all other rivers (a hill would bury them). */
    private static double others(RiverPiece p, double x, double z, List<RiverPiece> rivers, boolean own) {
        double best = 1e6;
        for (RiverPiece q : rivers) {
            if (q == p || q.dry) continue;
            double ends = Math.min(Courses.half(q.x[q.segs], q.z[q.segs], p.x[0], p.z[0]), Courses.half(p.x[p.segs], p.z[p.segs], q.x[0], q.z[0]));
            if (ends < 2 != own) continue;
            for (int k = 0; k < q.segs; k++) {
                double vx = q.x[k + 1] - q.x[k], vz = q.z[k + 1] - q.z[k], len2 = vx * vx + vz * vz;
                double t = len2 == 0 ? 0 : MathUtil.clamp(((x - q.x[k]) * vx + (z - q.z[k]) * vz) / len2, 0, 1);
                best = Math.min(best, Courses.half(q.x[k] + t * vx, q.z[k] + t * vz, x, z));
            }
        }
        return best;
    }

    /** Whether the river comes down by a block within so many blocks below this point of its piece. */
    static boolean fallsWithin(RiverPiece p, int at, double way) {
        for (int k = at; k < p.segs; k++) {
            double l = Math.hypot(p.x[k + 1] - p.x[k], p.z[k + 1] - p.z[k]), part = Math.min(1, way / Math.max(l, 1e-9));
            if (p.surface((k + part) / p.segs, 0, true) < p.pb.top - 0.9) return true;
            if ((way -= l) <= 0) return false;
        }
        return false;
    }
}
