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
        /** Id of the nearest plate (debug only; jumps at boundaries by nature). */
        long plateId;

        // Scratch: nearest plate centers, in plate units.
        final double[] cx = new double[N];
        final double[] cz = new double[N];
        final double[] dist = new double[N];
        final long[] hash = new long[N];
    }

    /** How many nearest plates take part in the blend. */
    private static final int N = 8;
    private static final int SEARCH = 2;
    /** Continent blend width across a boundary, in plate units. */
    private static final double CONT_BLEND = 0.09;

    private final long seed;
    private final EngineSettings s;
    private final Noise warpX;
    private final Noise warpZ;

    Plates(long seed, EngineSettings settings) {
        this.seed = Hash.derive(seed, 1);
        this.s = settings;
        this.warpX = new Noise(Hash.derive(seed, 2));
        this.warpZ = new Noise(Hash.derive(seed, 3));
    }

    void sample(double x, double z, Sample out) {
        double p = s.plateSize();
        // Large-scale warp bends straight Voronoi edges into natural curves. Kept gentle so the
        // warp never folds over itself (that would create loops and detached slivers).
        double wf = 1.0 / (p * 1.25);
        double gx = (x + p * 0.16 * warpX.fbm(x, z, wf, 2)) / p;
        double gz = (z + p * 0.16 * warpZ.fbm(x, z, wf, 2)) / p;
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
            // Exactly zero well before a plate can drop out of the nearest-N list.
            double w = StrictMath.exp(-excess / CONT_BLEND) * (1 - MathUtil.smoothstep(0.2, 0.35, excess));
            wSum += w;
            cSum += w * type(out.hash[i]);
        }
        out.continent = cSum / wSum;

        // Boundaries: every pair of nearby plates is a potential boundary. A pair counts fully
        // only where both plates are the nearest ones, and fades out near a third plate.
        double belt = s.beltWidth() / p;
        double uplift = 0, rift = 0, titan = 0;
        double edge = Double.MAX_VALUE, edgeConv = 0;
        for (int i = 0; i < count; i++) {
            for (int j = i + 1; j < count; j++) {
                // A pair is the local boundary when its farther plate is the second nearest.
                double excess = Math.max(out.dist[i], out.dist[j]) - d2;
                if (excess >= belt) continue;
                double gate = 1 - MathUtil.smoothstep(0, belt, excess);

                double nx = out.cx[j] - out.cx[i], nz = out.cz[j] - out.cz[i];
                double len = Math.sqrt(nx * nx + nz * nz);
                nx /= len;
                nz /= len;
                // Signed distance to the bisector: positive on plate i's side.
                double sgn = (out.dist[j] * out.dist[j] - out.dist[i] * out.dist[i]) / (2 * len);
                double d0 = Math.abs(sgn);

                long hi = out.hash[i], hj = out.hash[j];
                double conv = ((velX(hi) - velX(hj)) * nx + (velZ(hi) - velZ(hj)) * nz) * 0.5;
                double ti = type(hi), tj = type(hj);

                if (i == 0 && d0 < edge) {
                    edge = d0;
                    edgeConv = conv;
                }

                if (conv > 0.05) {
                    double strength = MathUtil.smoothstep(0.05, 0.6, conv) * gate;
                    double u;
                    if (ti > 0 && tj > 0) {
                        // Continent hits continent: wide belt centred on the edge (Himalaya).
                        u = strength * MathUtil.bump(d0 / (belt * 1.3));
                        titan = Math.max(titan, strength * MathUtil.bump(d0 / (belt * 0.6)));
                    } else if (ti != tj) {
                        // Ocean dives under continent: range set back inland (Andes).
                        double signedCont = ti > 0 ? sgn : -sgn;
                        u = strength * MathUtil.bump((signedCont - belt * 0.55) / belt);
                    } else {
                        // Ocean hits ocean: island arc, smaller.
                        u = 0.45 * strength * MathUtil.bump(d0 / (belt * 0.5));
                    }
                    uplift = Math.max(uplift, u);
                } else if (conv < -0.15) {
                    double strength = MathUtil.smoothstep(0.15, 0.7, -conv) * gate;
                    rift = Math.max(rift, strength * MathUtil.bump(d0 / (belt * 0.35)));
                }
            }
        }
        out.uplift = uplift;
        out.rift = rift;
        out.titanZone = titan;
        out.boundaryDistance = (edge == Double.MAX_VALUE ? 0 : edge) * p;
        out.convergence = edgeConv;
    }

    private double type(long h) {
        return Hash.unit(Hash.mix(h + 2)) < s.landFraction() ? 1.0 : -1.0;
    }

    private static double velX(long h) {
        return StrictMath.cos(angle(h)) * speed(h);
    }

    private static double velZ(long h) {
        return StrictMath.sin(angle(h)) * speed(h);
    }

    private static double angle(long h) {
        return Hash.unit(Hash.mix(h + 3)) * Math.PI * 2;
    }

    private static double speed(long h) {
        return 0.35 + 0.65 * Hash.unit(Hash.mix(h + 4));
    }
}
