package dev.tellus.engine;

/**
 * Tectonic plates. The world is split into plates around jittered grid points. Each plate is
 * continental or oceanic and drifts in its own direction. Where two plates push into each other,
 * mountains rise; where they pull apart, a rift opens.
 *
 * <p>Every output is a continuous function of position, also at junctions of three plates: values
 * come from soft blends over all nearby plates and from plate pairs whose influence fades as a
 * third plate gets closer. This is what keeps the terrain free of seams.
 */
final class Plates {
    /** What a point knows about the plates around it. Reused per thread, never shared. */
    static final class Sample {
        /** Continentalness: -1 oceanic .. +1 continental, blended smoothly across boundaries. */
        double continent;
        /** Strongest uplift from colliding plates, 0..1. */
        double uplift;
        /** Rift depth from plates moving apart, 0..1. */
        double rift;
        /** Distance to the nearest plate boundary, in blocks. */
        double boundaryDistance;
        /** Collision speed at the nearest boundary: >0 collide, <0 apart. */
        double convergence;
        /** Continent-to-continent collision core, 0..1, where giant peaks may grow. */
        double titanZone;
        /** Low land pressed down along the inner foot of a mountain belt (Po, Ganges), 0..1. */
        double foreland;
        /** Middle of a broad mountain belt, between its outer ranges (Altiplano, Tibet), 0..1. */
        double beltCore;
        /** Where foothills may stand: 1 from the edge of a belt inwards, sinking to 0 outside of it. */
        double apron;
        /** 1 inside a mountain belt, falling to 0 at its edges, however strong the push is. */
        double inside;
        /** Place across the belt, about -1..1 from edge to edge and 0 in its middle; and how sure that is, 0..1. */
        double across, belt;
        /** How well volcanoes fit here: 1 above an edge where a plate of the ocean dives under another one. (Not for averages between places.) */
        double arc;
        /** 1 where the belt is broad enough for two main chains, 0 where there is one. */
        double twin;
        /** Id of the nearest plate (debug only; jumps at boundaries by nature). */
        long plateId;

        /** The fields that change smoothly from place to place, for averages between places. */
        static final int KEPT = 11;

        double[] keep() {
            return new double[]{continent, uplift, rift, titanZone, foreland, beltCore, inside, apron, across, belt, twin};
        }

        void restore(double[] kept) {
            continent = kept[0];
            uplift = kept[1];
            rift = kept[2];
            titanZone = kept[3];
            foreland = kept[4];
            beltCore = kept[5];
            inside = kept[6];
            apron = kept[7];
            across = kept[8];
            belt = kept[9];
            twin = kept[10];
        }

        // Scratch: nearest plate centers, in plate units.
        final double[] cx = new double[N];
        final double[] cz = new double[N];
        final double[] dist = new double[N];
        final long[] hash = new long[N];
        /** Of the same plates: which way they drift, and land or sea. (Each plate has several neighbours.) */
        final double[] vx = new double[N];
        final double[] vz = new double[N];
        final double[] type = new double[N];
    }

    /** How many nearest plates take part in the blend. */
    private static final int N = 8;
    private static final int SEARCH = 2;
    /** Continent blend width across a boundary, in plate units. */
    private static final double CONT_BLEND = 0.115;

    private final long seed;
    private final EngineSettings s;
    private final Noise warpX;
    private final Noise warpZ;
    private final Noise breadth;

    Plates(long seed, EngineSettings settings) {
        this.seed = Hash.derive(seed, 1);
        this.s = settings;
        this.warpX = new Noise(Hash.derive(seed, 2));
        this.warpZ = new Noise(Hash.derive(seed, 3));
        this.breadth = new Noise(Hash.derive(seed, 4));
    }

    void sample(double x, double z, Sample out) {
        double p = s.plateSize() * s.country().scale();
        // Large-scale warp bends straight Voronoi edges into natural curves. Kept gentle so the
        // warp never folds over itself (that would create loops and detached slivers).
        double wf = 1.0 / (p * 1.25);
        // The finer second warp gives coasts their gulfs and peninsulas and makes ranges wind.
        double wg = 1.0 / (p * 0.36);
        double gx = (x + p * 0.19 * warpX.fbm(x, z, wf, 2) + p * 0.062 * warpX.fbm(x + 3000, z - 8000, wg, 2)) / p;
        double gz = (z + p * 0.19 * warpZ.fbm(x, z, wf, 2) + p * 0.062 * warpZ.fbm(x - 6000, z + 2000, wg, 2)) / p;
        int cellX = (int) Math.floor(gx);
        int cellZ = (int) Math.floor(gz);

        // Collect the N nearest plate centers (insertion into a small sorted list).
        int count = 0;
        for (int dx = -SEARCH; dx <= SEARCH; dx++) {
            for (int dz = -SEARCH; dz <= SEARCH; dz++) {
                int ix = cellX + dx, iz = cellZ + dz;
                long h = Hash.cell(seed, ix, iz);
                double px = ix + 0.1 + 0.8 * Hash.unit(h);
                double pz = iz + 0.1 + 0.8 * Hash.unit(Hash.mix(h + 1));
                double d = Math.sqrt((px - gx) * (px - gx) + (pz - gz) * (pz - gz));
                if (count == N && d >= out.dist[N - 1]) continue;
                int i = Math.min(count, N - 1);
                while (i > 0 && out.dist[i - 1] > d) {
                    out.dist[i] = out.dist[i - 1];
                    out.cx[i] = out.cx[i - 1];
                    out.cz[i] = out.cz[i - 1];
                    out.hash[i] = out.hash[i - 1];
                    i--;
                }
                out.dist[i] = d;
                out.cx[i] = px;
                out.cz[i] = pz;
                out.hash[i] = h;
                if (count < N) count++;
            }
        }
        double d1 = out.dist[0];
        double d2 = out.dist[1];
        out.plateId = out.hash[0];

        // Continentalness: soft blend of plate types weighted by how close each plate is.
        double wSum = 0, cSum = 0;
        for (int i = 0; i < count; i++) {
            double excess = out.dist[i] - d1;
            double type = out.type[i] = type(out.hash[i], out.cx[i], out.cz[i]);
            out.vx[i] = Double.NaN;
            // Exactly zero well before a plate can drop out of the nearest-N list.
            if (excess >= 0.35) continue;
            double w = StrictMath.exp(-excess / CONT_BLEND) * (1 - MathUtil.smoothstep(0.2, 0.35, excess));
            wSum += w;
            cSum += w * type;
        }
        out.continent = cSum / wSum;

        // Boundaries: every pair of nearby plates is a potential boundary. A pair counts fully
        // only where both plates are the nearest ones, and fades out near a third plate.
        double belt = s.beltWidth() / s.plateSize();
        // Belts are broad in some places and pinched in others along their length, like the Andes.
        double broad = MathUtil.smoothstep(-0.45, 0.5, breadth.fbm(x, z, 1.0 / 9500, 2));
        double half = belt * (0.62 + 0.55 * broad);
        double twin = MathUtil.smoothstep(0.55, 0.9, broad);
        // Nothing in nature keeps an even distance from a plate edge.
        double wander = breadth.fbm(x + 12_000, z - 31_000, 1.0 / 3300, 3);
        double uplift = 0, rift = 0, titan = 0, foreland = 0, core = 0, arc = 0, inside = 0, apron = 0, place = 0, weight = 0;
        double edge = Double.MAX_VALUE, edgeConv = 0;
        for (int i = 0; i < count; i++) {
            for (int j = i + 1; j < count; j++) {
                // A pair is the local boundary when its farther plate is the second nearest.
                double excess = Math.max(out.dist[i], out.dist[j]) - d2;
                // (This grows twice as fast as the way into the third plate: a belt that ended within
                // its own width there ended in a wall.)
                if (excess >= 1.7 * belt) continue;
                double gate = 1 - MathUtil.smoothstep(0, 1.7 * belt, excess);

                double nx = out.cx[j] - out.cx[i], nz = out.cz[j] - out.cz[i];
                double len = Math.sqrt(nx * nx + nz * nz);
                nx /= len;
                nz /= len;
                // Signed distance to the bisector: positive on plate i's side.
                double sgn = (out.dist[j] * out.dist[j] - out.dist[i] * out.dist[i]) / (2 * len);
                double d0 = Math.abs(sgn);

                long hi = out.hash[i], hj = out.hash[j];
                drift(out, i);
                drift(out, j);
                double conv = ((out.vx[i] - out.vx[j]) * nx + (out.vz[i] - out.vz[j]) * nz) * 0.5;
                double ti = out.type[i], tj = out.type[j];

                if (i == 0 && d0 < edge) {
                    edge = d0;
                    edgeConv = conv;
                }

                if (conv > 0.08) {
                    double strength = MathUtil.smoothstep(0.08, 0.68, conv) * gate;
                    double u;
                    if (ti > 0 && tj > 0) {
                        // Continent hits continent: wide belt centred on the edge (Himalaya).
                        // One of the two is pushed under the other: on its side the belt is narrow and steep with
                        // low land before it (the plain of the Ganges), on the other broad (Tibet).
                        double side = (hi < hj ? sgn : -sgn) / half, lean = side / (0.6 + d0 / half), wide = 1 + 0.36 * lean;
                        double t = d0 / (half * wide);
                        u = strength * range(t / (1.3 + 0.35 * wander), twin);
                        double w = strength * (1 - MathUtil.smoothstep(1.4, 2.6, t));
                        weight += w;
                        place += w * Math.copySign(t / 1.3, side);
                        titan = Math.max(titan, strength * MathUtil.bump(d0 / (belt * 0.6)));
                        foreland = Math.max(foreland, strength * (1 - 0.6 * Math.max(0, lean)) * foot(t - 1.3 + 0.7 * wander));
                        apron = Math.max(apron, strength * hilly(t - 1.3 - 0.35 * wander));
                        core = Math.max(core, strength * twin * middle(t / (1.3 + 0.35 * wander)));
                    } else if (ti != tj) {
                        // Ocean dives under continent: range set back inland (Andes).
                        double signedCont = ti > 0 ? sgn : -sgn;
                        double t = (signedCont - belt * 0.18 - half * 0.42) / (half * (1 + 0.25 * wander));
                        u = strength * range(t, twin);
                        double w = strength * (1 - MathUtil.smoothstep(1.2, 2.2, Math.abs(t)));
                        weight += w;
                        place += w * (ti > 0 == hi < hj ? t : -t);
                        foreland = Math.max(foreland, strength * foot(t - 1 + 0.6 * wander));
                        apron = Math.max(apron, strength * hilly(Math.abs(t) - 1));
                        core = Math.max(core, strength * twin * middle(Math.abs(t)));
                        arc = Math.max(arc, strength * MathUtil.bump((t - 0.1) / 0.6));
                    } else {
                        // Ocean hits ocean: island arc, smaller.
                        u = 0.45 * strength * MathUtil.bump(d0 / (belt * 0.5));
                        arc = Math.max(arc, strength * MathUtil.bump(d0 / (belt * 0.45)));
                    }
                    uplift = Math.max(uplift, u);
                    if (strength > 0) inside = Math.max(inside, gate * u / Math.max(strength, 0.3 * gate));
                } else if (conv < -0.15) {
                    double strength = MathUtil.smoothstep(0.15, 0.7, -conv) * gate;
                    // The same side counts as positive whichever of the two plates is nearer.
                    rift = Math.max(rift, strength * graben(x, z, (hi < hj ? sgn : -sgn) / belt));
                }
            }
        }
        out.uplift = uplift;
        out.rift = rift;
        out.titanZone = titan;
        out.foreland = foreland;
        out.beltCore = core;
        out.inside = inside;
        out.apron = apron;
        out.arc = arc;
        out.across = place / (weight + 0.02);
        out.belt = MathUtil.smoothstep(0.08, 0.4, weight);
        out.twin = twin;
        out.boundaryDistance = (edge == Double.MAX_VALUE ? 0 : edge) * p;
        out.convergence = edgeConv;
    }

    /** Uplift across a belt, -1..1 from edge to edge: one crest, or full height nearly to the edges. */
    private static double range(double t, double twin) {
        double wide = MathUtil.bump(Math.max(0, Math.abs(t) - 0.44) / 0.88);
        return MathUtil.lerp(twin, MathUtil.bump(t), wide);
    }

    /**
     * Rift floor depth (0..1) at the signed distance t (in belt widths) from the plate edge. As in
     * East Africa a rift is a string of basins: each is deep in its middle and shallow at the ends,
     * swells and narrows, lies a little to one side of the edge, and is steeper on one side.
     */
    private double graben(double x, double z, double t) {
        if (Math.abs(t) > 0.85) return 0;
        double deep = MathUtil.smoothstep(-0.3, 0.22, breadth.fbm(x + 60_000, z + 5000, 1.0 / 3100, 2));
        double wide = 0.33 + 0.24 * breadth.fbm(x - 9000, z - 52_000, 1.0 / 2300, 2);
        double off = 0.3 * breadth.fbm(x - 21_000, z + 44_000, 1.0 / 2600, 3);
        double cut = 0.055 * breadth.fbm(x + 4000, z + 71_000, 1.0 / 520, 3);
        double lean = 0.75 * breadth.fbm(x + 33_000, z - 6000, 1.0 / 5200, 2);
        double u = (t + off + cut) / Math.max(0.16, wide * (0.6 + 0.4 * deep));
        u *= 1 + (u > 0 ? lean : -lean);
        return (0.3 + 0.7 * deep) * MathUtil.bump(u) * (1 - MathUtil.smoothstep(0.65, 0.85, Math.abs(t)));
    }

    /** The middle of a belt, inside its outer ranges. */
    private static double middle(double t) {
        return 1 - MathUtil.smoothstep(0.3, 0.6, t);
    }

    /** The foothills in front of a belt, by the same distance. */
    private static double hilly(double t) {
        return 1 - MathUtil.smoothstep(-0.15, 0.65, t);
    }

    /** The low land at the foot of a belt, by the distance past the belt's edge in belt widths. */
    private static double foot(double t) {
        return MathUtil.smoothstep(-0.38, 0, t) * (1 - MathUtil.smoothstep(0.55, 1.35, t));
    }

    /** Whether a plate with its centre at (px, pz), in plate units, is land (1) or sea (-1). */
    private double type(long h, double px, double pz) {
        double u = Hash.unit(Hash.mix(h + 2)), merge = s.country().merge();
        if (merge > 0 && Hash.unit(Hash.mix(h + 5)) < merge) u = group(px, pz);
        return u < s.landFraction() ? 1.0 : -1.0;
    }

    /** Distance between groups of plates that are land or sea together, in plate units. */
    private static final double GROUP = 2.7;

    /** The lot (0..1) that all plates of a group share: that of the nearest centre of a group. */
    private double group(double px, double pz) {
        double gx = px / GROUP, gz = pz / GROUP, best = Double.MAX_VALUE;
        int ci = (int) Math.floor(gx), cj = (int) Math.floor(gz);
        long lot = 0;
        for (int i = ci - 1; i <= ci + 1; i++) {
            for (int j = cj - 1; j <= cj + 1; j++) {
                long h = Hash.cell(seed ^ 0x6C0A7L, i, j);
                double dx = i + 0.15 + 0.7 * Hash.unit(h) - gx, dz = j + 0.15 + 0.7 * Hash.unit(Hash.mix(h + 1)) - gz, d = dx * dx + dz * dz;
                if (d >= best) continue;
                best = d;
                lot = h;
            }
        }
        return Hash.unit(Hash.mix(lot + 2));
    }

    /** Which way plate i of the sample drifts, unless that is known already. */
    private static void drift(Sample out, int i) {
        if (!Double.isNaN(out.vx[i])) return;
        long h = out.hash[i];
        double angle = angle(h), speed = speed(h);
        out.vx[i] = StrictMath.cos(angle) * speed;
        out.vz[i] = StrictMath.sin(angle) * speed;
    }

    private static double angle(long h) {
        return Hash.unit(Hash.mix(h + 3)) * Math.PI * 2;
    }

    private static double speed(long h) {
        return 0.35 + 0.65 * Hash.unit(Hash.mix(h + 4));
    }
}
