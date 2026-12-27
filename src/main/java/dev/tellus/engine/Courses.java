package dev.tellus.engine;

import static dev.tellus.engine.RiverNodes.*;

/** The courses of the rivers seen from above: bends, meanders, room between neighbours, and where they meet. */
final class Courses {
    private final Hydrology hub;
    private final long seed;
    private final Noise courseNoise;

    Courses(Hydrology hub) {
        this.hub = hub;
        this.seed = hub.seed;
        this.courseNoise = hub.courseNoise;
    }

    /**
     * A brook goes around every stone and tree, a stream around every rise: small irregular kinks
     * on top of its course, longer the wider it is, less where it winds in loops anyway. (None along falls, whose lips are fitted to the course.)
     */
    void kinks(RiverPiece p, double omegaA, double omegaB, double w) {
        double grow = MathUtil.clamp(w / 3, 1, 2.4), few = MathUtil.smoothstep(5.6, 4, w);
        if ((p.pa != null && p.pa.at.length > 0) || p.pb.at.length > 0) return;
        int n = p.segs;
        double[] ox = new double[n + 1], oz = new double[n + 1];
        double end = Math.max(8, 0.12 * (half(p.x[0], p.z[0], p.x[n / 2], p.z[n / 2]) + half(p.x[n / 2], p.z[n / 2], p.x[n], p.z[n])));
        for (int k = 1; k < n; k++) {
            double x = p.x[k], z = p.z[k];
            double vx = p.x[k + 1] - p.x[k - 1], vz = p.z[k + 1] - p.z[k - 1], l = Math.sqrt(vx * vx + vz * vz);
            if (l < 1e-6) continue;
            double loops = MathUtil.lerp((double) k / n, omegaA, omegaB);
            // (Straighter on steep ground: its narrow valley would repeat every kink as a bulge.)
            double size = (1 - 0.7 * MathUtil.clamp(loops, 0, 1)) * (p.dry ? 0.7 : 1)
                    * MathUtil.lerp(MathUtil.smoothstep(0.35, 1, p.steep), 1, 0.6)
                    * MathUtil.smoothstep(0, end, Math.min(half(x, z, p.x[0], p.z[0]), half(x, z, p.x[n], p.z[n])));
            // (Straighter in rapids too: on either side of a tight kink there the banks would lie
            // blocks apart in height, with a step where they meet.)
            size *= 1 - 0.5 * MathUtil.smoothstep(0.05, 0.25, Math.abs(p.bank((k - 1.0) / n) - p.bank((k + 1.0) / n)) / l);
            double sx = x / grow, sz = z / grow;
            // (Hardly any where it comes down in small falls: each of them would look another way.)
            size *= MathUtil.lerp(MathUtil.smoothstep(0.2, 0.45, (p.bank((k - 1.0) / n) - p.bank((k + 1.0) / n)) / l), 1, 0.35);
            double off = size * grow * few * (12 * courseNoise.sample(sx / 52 + 19.4, sz / 52 - 7.7) + 3.4 * courseNoise.sample(sx / 23 - 3.1, sz / 23 + 28.6));
            ox[k] = -vz / l * off;
            oz[k] = vx / l * off;
        }
        for (int k = 1; k < n; k++) {
            p.x[k] += ox[k];
            p.z[k] += oz[k];
        }
    }

    /** Debug switch: -Dtellus.noMeanders=true keeps rivers on their smooth course. */
    private static final boolean NO_MEANDERS = Boolean.getBoolean("tellus.noMeanders");

    static double half(double x0, double z0, double x1, double z1) {
        return Math.sqrt((x1 - x0) * (x1 - x0) + (z1 - z0) * (z1 - z0));
    }

    /**
     * Largest swing of a meandering half from its smooth course, in radians, or 0 for none.
     * Only gentle links without falls meander: lowland streams in loops, wider rivers in
     * softer bends (a bend may not be much tighter than twice the river's width).
     */
    static double meander(FallProfile link, double steep, double w, double len, long hash) {
        if (link.at.length > 0 || len < 24 || NO_MEANDERS) return 0;
        double slope = link.drop / Math.max(1, link.len);
        // (Between mountains too a river bends on the floor of its valley, only less: a level reach
        // is never a straight canal.)
        double calm = MathUtil.lerp(MathUtil.smoothstep(0.26, 0.55, steep), 1, 0.7) * (1 - MathUtil.smoothstep(0.035, 0.085, slope));
        // (A brook that comes down fast swings a little too, some blocks to each side: dead straight it was a ditch.)
        if (w < 7) calm = Math.max(calm, 0.42 * MathUtil.smoothstep(0.5, 0.3, slope));
        if (calm <= 0) return 0;
        int m = waves(1, w, len, hash);
        double wave = len / m, river = MathUtil.smoothstep(4, 6, w), tightest = MathUtil.lerp(river, 1.2, 2.6) * w + 2;
        // A wide river's bends are longer than a half link: there the course's own sweep is its
        // meandering, and short wiggles would only make it look lumpy.
        if (wave < MathUtil.lerp(river, 9, 13) * w) return 0; // (longer ones: see sway)
        double omega = Math.min(1.9, wave / (2 * Math.PI * tightest)) * calm * (0.8 + 0.2 * Hash.unit(hash));
        // Brooks: some wind through their meadow in tight loops, others hardly bend.
        if (w < 4.3) omega = Math.min(1.3, omega) * (0.75 + 0.35 * Hash.unit(Hash.mix(hash + 16)));
        return omega < 0.15 ? 0 : omega;
    }

    /**
     * Whole meander waves in a half. A wave is 9 to 14 widths long, chosen per half, so bends of
     * one river differ in size instead of repeating one rhythm.
     */
    static int waves(double omega, double w, double len, long hash) {
        if (omega <= 0) return 0;
        double wave = (10 + 4 * Hash.unit(Hash.mix(hash + 15))) * MathUtil.lerp(MathUtil.smoothstep(4, 6, w), 1, 1.5) * w + 16;
        return (int) MathUtil.clamp(StrictMath.round(len / wave), 1, w < 3 ? 2 : 3);
    }

    /**
     * Segments per meander wave: enough that the polyline turns by at most about 20 degrees at a
     * point (tight loops need more), so a channel's outer bank shows no corners.
     */
    /**
     * Segments for a half that follows its course without meandering: enough that the line turns
     * by at most ~12 degrees at a point, so a wide river's sweep is not drawn as a broken line.
     */
    static int straightSegs(Course c, double t0, double t1) {
        double[] q = new double[2];
        double turn = 0, px = 0, pz = 0, hx = 0, hz = 0;
        for (int i = 0; i <= 16; i++) {
            c.at(MathUtil.lerp(i / 16.0, t0, t1), q);
            if (i > 0) {
                double vx = q[0] - px, vz = q[1] - pz;
                if (i > 1) turn += Math.abs(Math.atan2(hx * vz - hz * vx, hx * vx + hz * vz));
                hx = vx;
                hz = vz;
            }
            px = q[0];
            pz = q[1];
        }
        int n = (int) MathUtil.clamp(Math.ceil(turn / 0.21), RiverPiece.K / 2, 24);
        return n + (n & 1);
    }

    static int perWave(double omega, double w) {
        // Even, so a piece always has an even number of segments: the sea-side search and other
        // code take segs / 2 as the middle of the piece.
        int n = (int) MathUtil.clamp(Math.ceil(2 * Math.PI * omega * 1.15 / (w < 4.3 ? 0.45 : 0.36)), 10, 32);
        return n + (n & 1);
    }

    /** Largest shift of a river course from its node (blocks), and the size of the field's swings. */
    private static final double WANDER = 52, WANDER_SCALE = 620;

    /**
     * Where river courses pass node n: the node moved by a smooth field, so rivers bend freely
     * instead of running along the lattice. Courses are smooth curves through the half points
     * between these moved nodes, so neighbouring pieces still meet in one point and direction.
     * The node stays where it is next to the sea (mouths are placed from it) and around falls
     * (their lips are fitted to the straight link); steep valleys move it less.
     */
    void coursePoint(long n, double[] out) {
        if (!shifted(n, out)) return;
        // A wide river cannot turn within its own width: where the course turns sharply at a
        // node between short links, the node is pulled toward the chord of its neighbours, so
        // the bend spreads over the links on both sides instead of folding the inner bank.
        long m = mainUpstream(n), d = hub.drainage.next(n);
        if (m == NONE) return;
        double x = out[0], z = out[1];
        double[] q = new double[2];
        shifted(m, q);
        double ax = (q[0] + x) * 0.5, az = (q[1] + z) * 0.5;
        shifted(d, q);
        double bx = (x + q[0]) * 0.5, bz = (z + q[1]) * 0.5;
        // Tightest radius along the curve through the half points (not only at the node: with
        // unequal links the turn gathers at the short end).
        double ux = 2 * (ax - 2 * x + bx), uz = 2 * (az - 2 * z + bz), radius = Double.MAX_VALUE;
        for (int i = 0; i <= 8; i++) {
            double t = i / 8.0;
            double vx = 2 * ((1 - t) * (x - ax) + t * (bx - x)), vz = 2 * ((1 - t) * (z - az) + t * (bz - z));
            double sp = Math.hypot(vx, vz), cross = Math.abs(vx * uz - vz * ux);
            if (cross > 1e-9) radius = Math.min(radius, sp * sp * sp / cross);
        }
        double w = hub.streams.wide(hub.levels.acc(n)), big = MathUtil.smoothstep(BAR_WIDTH, 24, w), need = MathUtil.lerp(big, 1.6, 2.6) * w;
        if (radius < need) {
            // (A big river cuts such a corner off: the chord of the nodes themselves, twice as far.)
            double s = Math.min(0.7, 1 - radius / need) * (1 + big);
            out[0] += s * ((ax + bx) * 0.5 - x);
            out[1] += s * ((az + bz) * 0.5 - z);
        }
        // The corners of the lattice are far too small for a big river: it follows the mean of five nodes.
        if (big > 0 && hub.drainage.next(d) != NONE) {
            long mm = mainUpstream(m);
            shifted(d, q);
            double sx = 6 * x + 4 * q[0], sz = 6 * z + 4 * q[1];
            shifted(hub.drainage.next(d), q);
            sx += q[0];
            sz += q[1];
            shifted(m, q);
            sx += (mm == NONE ? 5 : 4) * q[0];
            sz += (mm == NONE ? 5 : 4) * q[1];
            if (mm != NONE) {
                shifted(mm, q);
                sx += q[0];
                sz += q[1];
            }
            double tx = big * (sx / 16 - out[0]), tz = big * (sz / 16 - out[1]), part = 1;
            // (But not over to another stream that runs beside it.)
            for (int s = 0; s < 8; s++) {
                long o = Drainage.step(n, s);
                if (o == m || o == d || hub.drainage.ocean(o) || hub.drainage.next(o) == n || !hub.streams.runs(o)) continue;
                double ox = hub.nodes.nodeX(o) - out[0], oz = hub.nodes.nodeZ(o) - out[1], far = Math.hypot(ox, oz), to = (tx * ox + tz * oz) / Math.max(1, far);
                if (to > 0) part = Math.min(part, Math.max(0, 0.45 * far - 0.5 * w - 12) / to);
            }
            out[0] += part * tx;
            out[1] += part * tz;
        }
    }

    /** Node n moved by the field alone; false where it must stay in place. Cached. */
    private boolean shifted(long n, double[] out) {
        Tile t = hub.nodes.tile(n);
        int k = idx(n);
        float mx = t.moveX[k], mz = t.moveZ[k];
        if (Float.isNaN(mx) || Float.isNaN(mz)) {
            // (Two values, the same whoever computes them: each is right as soon as it is there.)
            boolean moves = shift(n, out);
            mx = moves ? (float) (out[0] - hub.nodes.nodeX(n)) : Float.POSITIVE_INFINITY;
            mz = moves ? (float) (out[1] - hub.nodes.nodeZ(n)) : Float.POSITIVE_INFINITY;
            t.moveX[k] = mx;
            t.moveZ[k] = mz;
        }
        boolean moves = mx != Float.POSITIVE_INFINITY;
        out[0] = hub.nodes.nodeX(n) + (moves ? mx : 0);
        out[1] = hub.nodes.nodeZ(n) + (moves ? mz : 0);
        return moves;
    }

    private boolean shift(long n, double[] out) {
        double x = hub.nodes.nodeX(n), z = hub.nodes.nodeZ(n);
        out[0] = x;
        out[1] = z;
        if (NO_MEANDERS || hub.drainage.ocean(n)) return false;
        long d = hub.drainage.next(n);
        if (d == NONE || hub.drainage.ocean(d) || hub.drainage.wetLakeAt(n) != null) return false;
        // Nor one link further up: the half point before a mouth's node stays where the mouth
        // expects the river to come from, on land.
        long e = hub.drainage.next(d);
        if (e == NONE || hub.drainage.ocean(e)) return false;
        double amp = WANDER * (1 - 0.6 * MathUtil.smoothstep(0.4, 1.2, hub.nodes.steep(n)));
        // Never by more than a third of the links on either side, so neighbours cannot crowd.
        amp = Math.min(amp, 0.4 * half(x, z, hub.nodes.nodeX(d), hub.nodes.nodeZ(d)));
        // Waterfalls are fitted to the straight link, and the curve of a piece depends on the
        // nodes on both sides of it: keep the course still within two links of a fall.
        if (hub.falls.fall(n) != null || hub.falls.fall(d) != null) return false;
        long m = mainUpstream(n);
        if (m != NONE && hub.falls.fall(m) != null) return false;
        long mm = m == NONE ? NONE : mainUpstream(m);
        if (mm != NONE && hub.falls.fall(mm) != null) return false;
        if (m != NONE) amp = Math.min(amp, 0.4 * half(hub.nodes.nodeX(m), hub.nodes.nodeZ(m), x, z));
        double fx = 1.6 * courseNoise.fbm(x, z, 1.0 / WANDER_SCALE, 2);
        double fz = 1.6 * courseNoise.fbm(x + 5100, z - 7300, 1.0 / WANDER_SCALE, 2);
        double l = Math.hypot(fx, fz);
        if (l > 1) {
            fx /= l;
            fz /= l;
        }
        // The water's level is that of the land at the node. The course may not leave for a place
        // that lies much higher or lower: there the stream would run in a cut or on a dam.
        double land = hub.drainage.ground(n), floor = hub.drainage.sediment(n);
        TerrainEngine.Column c = new TerrainEngine.Column();
        // (Nor may it come down into the valley of a bigger river next to it.)
        double level = hub.levels.surf(n), a = hub.levels.acc(n);
        for (int q = 0; q < 4 && (Math.abs(Math.max(hub.nodes.low(x + amp * fx, z + amp * fz, c), floor) - land) > 3.5
                || hub.levels.valleyLevel(n, x + amp * fx, z + amp * fz, a) < level - 1); q++) amp *= q < 3 ? 0.5 : 0;
        out[0] = x + amp * fx;
        out[1] = z + amp * fz;
        return true;
    }

    /** The upstream neighbour that brings the most water into n (a river, not a dry hollow), or NONE. */
    long mainUpstream(long n) {
        long main = NONE;
        double mainAcc = -1;
        for (int d = 0; d < 8; d++) {
            long m = Drainage.step(n, d);
            if (hub.drainage.ocean(m) || hub.drainage.next(m) != n) continue;
            double ua = hub.levels.acc(m);
            if (hub.streams.runs(m) && (ua > mainAcc || (ua == mainAcc && m < main))) {
                mainAcc = ua;
                main = m;
            }
        }
        return main;
    }

    /** The smooth course of a piece before meanders: a cubic Bezier curve (8 numbers: 4 points). */
    static final class Course {
        final double[] cp;

        Course(double[] cp) {
            this.cp = cp;
        }

        /** Point of the course at t (0..1) into out[0], out[1]. */
        void at(double t, double[] out) {
            out[0] = cub(cp[0], cp[2], cp[4], cp[6], t);
            out[1] = cub(cp[1], cp[3], cp[5], cp[7], t);
        }
    }

    private static double cub(double a, double b, double c, double d, double t) {
        double u = 1 - t;
        return u * u * u * a + 3 * u * u * t * b + 3 * u * t * t * c + t * t * t * d;
    }

    static double cubD(double a, double b, double c, double d, double t) {
        double u = 1 - t;
        return 3 * u * u * (b - a) + 6 * u * t * (c - b) + 3 * t * t * (d - c);
    }

    private static double cubDD(double a, double b, double c, double d, double t) {
        return 6 * (1 - t) * (c - 2 * b + a) + 6 * t * (d - 2 * c + b);
    }

    /**
     * Fills segments [from, from + segs] of a piece along its course between t0 and t1. With a
     * swing omega the river meanders: its direction swings around the course's, which makes round
     * loops like real ones. The bends of one half differ: each wave has its own size, waves are
     * unevenly long, bends lean up or down the valley and some are fuller (the Kinoshita shape of
     * real meanders). m whole waves fit, so the river leaves and rejoins the course in the same
     * direction. Writes the course parameter of each point to tOut (for the widths).
     */
    static void meanderHalf(Course c, double t0, double t1, double omega, int m, long hash, RiverPiece p,
                                    int from, int segs, double[] tOut) {
        double[] pt = new double[2];
        if (omega <= 0) {
            for (int j = (from == 0 ? 0 : 1); j <= segs; j++) {
                double t = t0 + (t1 - t0) * j / segs;
                c.at(t, pt);
                p.x[from + j] = pt[0];
                p.z[from + j] = pt[1];
                tOut[from + j] = t;
            }
            return;
        }
        // The course, finely: points, unit directions and arc length, to walk it evenly.
        final int fine = 64;
        double[] fx = new double[fine + 1], fz = new double[fine + 1], arc = new double[fine + 1];
        for (int i = 0; i <= fine; i++) {
            c.at(t0 + (t1 - t0) * i / fine, pt);
            fx[i] = pt[0];
            fz[i] = pt[1];
            if (i > 0) arc[i] = arc[i - 1] + Math.hypot(fx[i] - fx[i - 1], fz[i] - fz[i - 1]);
        }
        double[] dx = new double[fine + 1], dz = new double[fine + 1];
        for (int i = 0; i <= fine; i++) {
            int lo = Math.max(0, i - 1), hi = Math.min(fine, i + 1);
            double vx = fx[hi] - fx[lo], vz = fz[hi] - fz[lo], l = Math.hypot(vx, vz);
            dx[i] = l > 0 ? vx / l : 1;
            dz[i] = l > 0 ? vz / l : 0;
        }
        double len = arc[fine];
        // Shape of this half's bends.
        double fat = 0.2 * Hash.unit(Hash.mix(hash + 11));
        double skew = 0.3 * (2 * Hash.unit(Hash.mix(hash + 12)) - 1);
        double warp = 0.45 * (2 * Hash.unit(Hash.mix(hash + 13)) - 1);
        double sign = Hash.unit(Hash.mix(hash + 14)) < 0.5 ? -1 : 1;
        double w0 = omega * sign / (1 + 0.5 * fat + 0.8 * Math.abs(skew));
        double[] waveAmp = new double[m];
        // One wave of each half at full size, the others a little smaller.
        int big = (int) (Hash.unit(Hash.mix(hash + 19)) * m);
        for (int q = 0; q < m; q++) waveAmp[q] = q == big ? 1 : 0.7 + 0.3 * Hash.unit(Hash.mix(hash + 20 + q));
        // The meander in its own frame: along (a) and across (y), integrated finely.
        final int steps = 32 * m;
        double[] along = new double[steps + 1], across = new double[steps + 1];
        double du = len / steps;
        for (int i = 1; i <= steps; i++) {
            double u = (i - 0.5) / steps;
            // Uneven waves: a monotonic warp of the phase that keeps both ends in place.
            double uw = u + warp * StrictMath.sin(2 * Math.PI * u) / (2 * Math.PI);
            double ph = 2 * Math.PI * m * uw;
            int q = (int) MathUtil.clamp(Math.floor(m * uw), 0, m - 1);
            double th = w0 * waveAmp[q] * (StrictMath.sin(ph) - fat * StrictMath.sin(3 * ph)
                    + skew * (StrictMath.cos(3 * ph) - StrictMath.cos(ph)));
            along[i] = along[i - 1] + StrictMath.cos(th) * du;
            across[i] = across[i - 1] + StrictMath.sin(th) * du;
        }
        // Back onto the course at the end: the leftover sideways drift is taken out smoothly, so
        // the directions at both ends stay the course's.
        double squeeze = len / along[steps], drift = across[steps];
        for (int j = (from == 0 ? 0 : 1); j <= segs; j++) {
            int i = j * steps / segs;
            double sAlong = along[i] * squeeze;
            double ui = (double) i / steps;
            double y = across[i] - drift * ui * ui * (3 - 2 * ui);
            int lo = 0;
            while (lo < fine - 1 && arc[lo + 1] < sAlong) lo++;
            double f = arc[lo + 1] > arc[lo] ? MathUtil.clamp((sAlong - arc[lo]) / (arc[lo + 1] - arc[lo]), 0, 1) : 0;
            double bx = MathUtil.lerp(f, fx[lo], fx[lo + 1]), bz = MathUtil.lerp(f, fz[lo], fz[lo + 1]);
            double tx = MathUtil.lerp(f, dx[lo], dx[lo + 1]), tz = MathUtil.lerp(f, dz[lo], dz[lo + 1]);
            double tl = Math.hypot(tx, tz);
            if (tl > 0) {
                tx /= tl;
                tz /= tl;
            }
            p.x[from + j] = bx - tz * y;
            p.z[from + j] = bz + tx * y;
            tOut[from + j] = t0 + (t1 - t0) * (lo + f) / fine;
        }
    }

    /** Length of a river's bends along its valley, there and back: fifteen widths or so, long and easy. */
    static double bendLength(double w) {
        return BEND * Math.pow(2, MathUtil.clamp(Math.log(w / 5.5) / Math.log(2), 0, 3));
    }

    /**
     * How much rivers wind in this part of the country, 0..1: loop upon loop here, long easy reaches there.
     * (With the same bends everywhere a river looked like a worm.)
     */
    double mood(double x, double z) {
        return MathUtil.smoothstep(-0.7, 0.1, courseNoise.fbm(x - 8800, z + 3700, 1.0 / 1250, 2));
    }

    /** That length for the smallest rivers. (Shorter bends of the same size turned corners.) */
    private static final double BEND = 80;

    /** Farthest that bends of this length lead the river to either side of its course. */
    static double bendSize(double length, double w) {
        // (Big rivers sweep far across their plains; pieces are looked for up to 250 blocks from their nodes.)
        return Math.min(60 + 62 * MathUtil.smoothstep(9, 24, w), 0.45 * length) * MathUtil.lerp(MathUtil.smoothstep(3, 8, w), 0.55, 1);
    }

    /** Which way a river of this width bends here, -1..1. Bends of all sizes lie fixed in the land. */
    private double bendAt(double x, double z, double w) {
        double l = MathUtil.clamp(Math.log(w / 5.5) / Math.log(2), 0, 3), k = Math.floor(l);
        double v = bendAt(x, z, (int) k);
        return l == k ? v : MathUtil.lerp(l - k, v, bendAt(x, z, (int) k + 1));
    }

    private double bendAt(double x, double z, int k) {
        double f = 1 / (BEND * (1 << k)), v = 2.1 * courseNoise.sample(x * f + 31.7 * k + 7.3, z * f - 17.9 * k - 3.1);
        return v / Math.sqrt(1 + v * v); // (no corner where a bend reaches its full size)
    }

    /**
     * Leads a piece through bends as long as its river's width asks for. Loops within half a link
     * (see {@link #meander}) are too short for all but small rivers: wide ones ran straight. The
     * course is shifted sideways, and along itself so that the tops of the bends are wide and
     * round. Neighbouring pieces shift their common point alike.
     */
    void sway(RiverPiece p, Course course, double[] t, long n, long main, long down) {
        // (The widths by discharge alone, the same for the pieces on both sides of a common point.)
        double wN = hub.streams.bedWidth(n, hub.levels.acc(n)), wA = main == NONE ? wN : 0.5 * (hub.streams.bedWidth(main, hub.levels.acc(main)) + wN), wB = down == NONE ? wN : 0.5 * (wN + hub.streams.bedWidth(down, hub.levels.acc(down)));
        double lN = room(n, true), rN = room(n, false);
        double lA = main == NONE ? 0 : 0.5 * (lN + room(main, true)), rA = main == NONE ? 0 : 0.5 * (rN + room(main, false));
        double lB = down == NONE ? 0 : 0.5 * (lN + room(down, true)), rB = down == NONE ? 0 : 0.5 * (rN + room(down, false));
        if (!p.dry && !p.spring && Math.max(wA, wB) > BAR_WIDTH) p.bar = new double[p.segs + 1];
        if (main != NONE) p.bendA = 0;
        if (down != NONE) p.bendB = 0;
        if (lN + rN + lA + rA + lB + rB == 0) {
            if (!p.dry && main != NONE) bow(p, p.pa, true, wN, Hash.mix(n ^ seed ^ 0x51BE77L));
            if (!p.dry) bow(p, p.pb, false, wN, Hash.mix(n ^ seed ^ 0x51BE78L));
            loosen(p, t, wA, wN, wB);
            return;
        }
        for (int k = 0; k <= p.segs; k++) {
            double s = t[k], f = MathUtil.smoothstep(0, 1, s < 0.5 ? 2 * s : 2 * s - 1);
            double w = s < 0.5 ? MathUtil.lerp(2 * s, wA, wN) : MathUtil.lerp(2 * s - 1, wN, wB);
            double x = cub(course.cp[0], course.cp[2], course.cp[4], course.cp[6], s), z = cub(course.cp[1], course.cp[3], course.cp[5], course.cp[7], s);
            double vx = cubD(course.cp[0], course.cp[2], course.cp[4], course.cp[6], s), vz = cubD(course.cp[1], course.cp[3], course.cp[5], course.cp[7], s);
            double l = Math.hypot(vx, vz);
            if (l < 1e-9) continue;
            vx /= l;
            vz /= l;
            double side = bendAt(x, z, w), length = bendLength(w), e = length / 40;
            double room = side > 0 ? s < 0.5 ? MathUtil.lerp(f, lA, lN) : MathUtil.lerp(f, lN, lB) : s < 0.5 ? MathUtil.lerp(f, rA, rN) : MathUtil.lerp(f, rN, rB);
            // (Long easy reaches in one part of the country, wide loops in another.)
            double off = room * side * bendSize(length, w) * MathUtil.lerp(mood(x, z), 0.95, 1);
            if (k == 0 && main != NONE) p.bendA = -off * MathUtil.sq(2 * Math.PI / length);
            if (k == p.segs && down != NONE) p.bendB = -off * MathUtil.sq(2 * Math.PI / length);
            if (p.bar != null) p.bar[k] = -Math.signum(side) * MathUtil.smoothstep(0.35, 0.8, room * Math.abs(side));
            double rise = MathUtil.clamp((bendAt(x + e * vx, z + e * vz, w) - bendAt(x - e * vx, z - e * vz, w)) / (2 * e) * length / (2 * Math.PI), -1, 1);
            double back = 0.4 * room * room * side * rise * length / (2 * Math.PI);
            p.x[k] += -vz * off - vx * back;
            p.z[k] += vx * off - vz * back;
        }
        // (Where there was no room for its long bends a wide river still ran as if along a ruler.)
        if (!p.dry && !p.coastal) {
            if (main != NONE) bow(p, p.pa, true, wN, Hash.mix(n ^ seed ^ 0x51BE77L));
            bow(p, p.pb, false, wN, Hash.mix(n ^ seed ^ 0x51BE78L));
        }
        loosen(p, t, wA, wN, wB);
    }

    /**
     * On a steep slope and near a waterfall a river keeps to its course and has no loops, but no water runs along a ruler: there
     * each half of a piece that is straight bows out to one side by a few blocks, where the land beside it is as high. (Not where
     * a fall stands: that is fitted to the straight course.)
     */
    private void bow(RiverPiece p, FallProfile q, boolean above, double w, long hash) {
        int from = above ? 0 : p.segs / 2, to = from + p.segs / 2;
        double x = p.x[from], z = p.z[from], vx = p.x[to] - x, vz = p.z[to] - z, len = Math.hypot(vx, vz);
        if (len < 32) return;
        vx /= len;
        vz /= len;
        for (int k = from + 1; k < to; k++) if (Math.abs((p.x[k] - x) * vz - (p.z[k] - z) * vx) > 3) return;
        for (int i = 0; i < q.at.length; i++) if (above ? q.at[i] + (q.poolLen[i] + 6) / q.len > 0.5 : p.trib || q.at[i] < 0.5) return;
        TerrainEngine.Column c = new TerrainEngine.Column();
        double mx = p.x[(from + to) / 2], mz = p.z[(from + to) / 2], land = hub.falls.groundAt(mx, mz, c);
        double out = (Hash.unit(hash) < 0.5 ? -1 : 1) * Math.min(0.13 * len, 4.5 + 0.55 * w) * (0.65 + 0.4 * Hash.unit(Hash.mix(hash + 1)));
        // (It may cut into land a little higher, but never runs above lower land.)
        for (int tries = 0; tries < 4; tries++, out = tries == 2 ? -0.6 * out : -out) {
            double there = hub.falls.groundAt(mx - vz * out, mz + vx * out, c) - land;
            if (there > 5 || there < -2.2) continue;
            for (int k = from + 1; k < to; k++) {
                double off = out * MathUtil.sq(StrictMath.sin(Math.PI * (k - from) / (to - from)));
                p.x[k] -= vz * off;
                p.z[k] += vx * off;
            }
            return;
        }
    }

    /** Rivers narrower than this have no bars that stand out of the water. */
    static final double BAR_WIDTH = 12;

    /**
     * A big river is wider in its bends than between them, and on the inside of each lies a bar of
     * pebbles that takes up the room. By how sharply the river bends; where two pieces meet, by the
     * bends of the land (see {@link #sway}), which are the same for both.
     */
    static void widen(RiverPiece p, double[] t, boolean isMain, boolean intoSea) {
        double[] land = p.bar, bar = p.bar = new double[p.segs + 1];
        for (int k = 0; k <= p.segs; k++) {
            double turn = p.k[k] * p.w[k], ends = MathUtil.smoothstep(0.25, 0, Math.min(t[k], 1 - t[k]));
            bar[k] = MathUtil.lerp(ends, Math.signum(turn) * MathUtil.smoothstep(0.1, 0.34, Math.abs(turn)), land[k]) * MathUtil.smoothstep(BAR_WIDTH, BAR_WIDTH + 7, p.w[k])
                    * (1 - 0.35 * MathUtil.smoothstep(40, 75, p.w[k]));
            if (!isMain) bar[k] *= 1 - MathUtil.smoothstep(intoSea ? 0.5 : 0.65, intoSea ? 0.7 : 0.9, t[k]);
        }
        for (int pass = 0; pass < 8; pass++) {
            double last = bar[0];
            for (int k = 1; k < p.segs; k++) {
                double here = bar[k];
                bar[k] = 0.25 * last + 0.5 * here + 0.25 * bar[k + 1];
                last = here;
            }
        }
        // (The widest rivers have no room for it between their neighbours.)
        for (int k = 0; k <= p.segs; k++) p.w[k] *= 1 + 0.5 * Math.abs(bar[k]) * (1 - MathUtil.smoothstep(40, 75, p.w[k]));
    }

    /**
     * At the end of a piece the way is given, for the next one goes on from there: it is the third point that gives way
     * where the course would turn a corner at the second. Whether it did.
     */
    private static boolean ahead(RiverPiece p, int a, int b, int c, double w) {
        double ux = p.x[b] - p.x[a], uz = p.z[b] - p.z[a], vx = p.x[c] - p.x[b], vz = p.z[c] - p.z[b], u = Math.hypot(ux, uz), v = Math.hypot(vx, vz);
        if (u < 1e-6 || Math.abs(Math.atan2(ux * vz - uz * vx, ux * vx + uz * vz)) * (2 * w + 2) <= 0.5 * (u + v)) return false;
        p.x[c] += 0.4 * (p.x[b] + ux / u * v - p.x[c]);
        p.z[c] += 0.4 * (p.z[b] + uz / u * v - p.z[c]);
        return true;
    }

    /** No bend much tighter than two widths, or the river would turn a corner. */
    private static void loosen(RiverPiece p, double[] t, double wA, double wN, double wB) {
        for (int tries = 0; tries < 160; tries++) {
            boolean tight = ahead(p, 0, 1, 2, wA) | ahead(p, p.segs, p.segs - 1, p.segs - 2, wB);
            for (int k = 2; k < p.segs - 1; k++) {
                double ux = p.x[k] - p.x[k - 1], uz = p.z[k] - p.z[k - 1], vx = p.x[k + 1] - p.x[k], vz = p.z[k + 1] - p.z[k];
                double turn = Math.abs(Math.atan2(ux * vz - uz * vx, ux * vx + uz * vz));
                double w = t[k] < 0.5 ? MathUtil.lerp(2 * t[k], wA, wN) : MathUtil.lerp(2 * t[k] - 1, wN, wB);
                if (turn * (2 * w + 2) <= 0.5 * (Math.hypot(ux, uz) + Math.hypot(vx, vz))) continue;
                p.x[k] += 0.5 * (0.5 * (p.x[k - 1] + p.x[k + 1]) - p.x[k]);
                p.z[k] += 0.5 * (0.5 * (p.z[k - 1] + p.z[k + 1]) - p.z[k]);
                tight = true;
            }
            if (!tight) break;
        }
    }

    /**
     * How much of its bends (0..1) the river at node n has room for on its left or right: up to
     * where the valley side rises, the land falls away, or another stream runs. So a river winds
     * on a wide valley floor and runs straight between steep slopes.
     */
    double room(long n, boolean left) {
        Tile t = hub.nodes.tile(n);
        int k = idx(n);
        float v = left ? t.roomL[k] : t.roomR[k];
        if (!Float.isNaN(v)) return v;
        double[] q = new double[2];
        double l = 0, r = 0;
        long d = hub.drainage.next(n), m = mainUpstream(n);
        if (m != NONE && shifted(n, q)) {
            double w = hub.streams.wide(hub.levels.acc(n)), size = bendSize(bendLength(w), w);
            coursePoint(n, q);
            double x = q[0], z = q[1];
            coursePoint(m, q);
            double ax = q[0], az = q[1];
            coursePoint(d, q);
            double inA = Math.hypot(x - ax, z - az), outB = Math.hypot(q[0] - x, q[1] - z);
            double turn = Math.atan2((x - ax) * (q[1] - z) - (z - az) * (q[0] - x), (x - ax) * (q[0] - x) + (z - az) * (q[1] - z));
            double vx = q[0] - ax, vz = q[1] - az, len = Math.max(1e-9, Math.hypot(vx, vz));
            vx /= len;
            vz /= len;
            if (hub.streams.stream(n) == DRY) size *= 0.6;
            if (mainUpstream(d) != n) size *= 0.5; // (a tributary about to join would run into its river)
            if (w < 5) size *= MathUtil.lerp(MathUtil.smoothstep(0.35, 1, hub.nodes.steep(n)), 1, 0.35);
            TerrainEngine.Column c = new TerrainEngine.Column();
            // (The land beside the river may stand as high above the water as it does at the river. A brook winds
            // along its slope neither down it, on a dam, nor up it, in a cut.)
            double water = hub.levels.surf(n), high = MathUtil.clamp(hub.drainage.ground(n) - water + 4, w < 5 ? 5 : 7, 20);
            l = clear(x, z, -vz, vx, size, w, water, high, c);
            r = clear(x, z, vz, -vx, size, w, water, high, c);
            // On the inner side of a turn of the course bends would be squeezed together.
            double inner = Math.max(0, 0.3 * Math.min(inA, outB) / Math.max(0.05, Math.abs(turn)) - 0.5 * w);
            if (turn > 0) l = Math.min(l, inner);
            else r = Math.min(r, inner);
            // A bend on the outer side would draw the turn of a big river out into a point.
            double calm = (1 - 0.6 * MathUtil.smoothstep(BAR_WIDTH, 24, w) * MathUtil.smoothstep(0.4, 1.2, Math.abs(turn))) * MathUtil.lerp(mood(x, z), 0.8, 1);
            l *= calm;
            r *= calm;
            for (int s = 0; s < 8; s++) {
                long o = Drainage.step(n, s);
                if (o == m || o == d || hub.drainage.ocean(o) || !hub.streams.runs(o)) continue;
                double ox = hub.nodes.nodeX(o) - x, oz = hub.nodes.nodeZ(o) - z, most = Math.max(0, (hub.drainage.next(o) == n ? 0.6 : 0.47) * Math.hypot(ox, oz) - 0.5 * w);
                if (-vz * ox + vx * oz > 0) l = Math.min(l, most);
                else r = Math.min(r, most);
            }
            double full = bendSize(bendLength(w), w);
            l /= full;
            r /= full;
        }
        t.roomL[k] = (float) l;
        t.roomR[k] = (float) r;
        return left ? (float) l : (float) r;
    }

    /** How far, up to size, a river of width w with its water at this level can move that way over land at most this high above it. */
    private double clear(double x, double z, double dx, double dz, double size, double w, double level, double high, TerrainEngine.Column c) {
        double before = 0;
        for (int i = 1; i <= 4; i++) {
            double at = i * 0.25 * (size + 0.5 * w), px = x + dx * at, pz = z + dz * at;
            // (On a plain of sediment the rock lies far below: taken for a drop, it kept the rivers there straight.)
            double g = Math.max(hub.falls.groundAt(px, pz, c), hub.drainage.sediment(id(Math.floorDiv((int) Math.floor(px), G), Math.floorDiv((int) Math.floor(pz), G)))) - level;
            double bad = g > high ? g - high : g < -2.5 ? -2.5 - g : 0;
            if (bad > 0) return Math.max(0, before + (at - before) * MathUtil.clamp(1 - bad / (bad + 4), 0, 1) - 0.5 * w);
            before = at;
        }
        return size;
    }

    /**
     * A tributary whose way crosses its river m before the place where it was to join ends right
     * there: a bend of the river has come to meet it. Only where the river lies no higher than the
     * tributary's own water, at level. Returns the river's level there, or NaN when they do not meet.
     */
    static double endWhereMet(RiverPiece p, RiverPiece m, int node, double level) {
        for (int i = node + 2; i < p.segs - 1; i++) {
            double px = p.x[i], pz = p.z[i], qx = p.x[i + 1], qz = p.z[i + 1];
            for (int k = 0; k < m.segs; k++) {
                double ax = m.x[k], az = m.z[k], bx = m.x[k + 1], bz = m.z[k + 1];
                double p1 = side(ax, az, bx, bz, px, pz), p2 = side(ax, az, bx, bz, qx, qz);
                if (p1 * p2 >= 0 || side(px, pz, qx, qz, ax, az) * side(px, pz, qx, qz, bx, bz) >= 0) continue;
                double a = side(px, pz, qx, qz, ax, az), b = side(px, pz, qx, qz, bx, bz);
                double there = m.surface((k + a / (a - b)) / m.segs, 0, false);
                if (there > level + 0.3) return Double.NaN;
                shorten(p, node, i + p1 / (p1 - p2));
                return there;
            }
        }
        // It may also dip into the river's water in a bend and come out on the same bank again: then it ends in that bend.
        double[] at = new double[4];
        int in = -1;
        for (int i = node + 2; i < p.segs; i++) {
            nearest(m, p.x[i], p.z[i], at);
            if (in < 0 && at[0] < 0.5 * at[1] - 1) in = i;
            else if (in >= 0 && at[0] > 0.5 * at[1] + 1) {
                nearest(m, p.x[in], p.z[in], at);
                double there = m.surface(at[2], 0, false);
                if (there > level + 0.3) return Double.NaN;
                shorten(p, node, in);
                return there;
            }
        }
        return Double.NaN;
    }

    /** Ends a piece at the point {@code end}, between two of its own: the same number of points, closer together. */
    private static void shorten(RiverPiece p, int node, double end) {
        double[] x = p.x.clone(), z = p.z.clone();
        double part = (end - node) / (p.segs - node);
        for (int j = node + 1; j <= p.segs; j++) {
            double at = node + (j - node) * part;
            int l = Math.min(p.segs - 1, (int) at);
            p.x[j] = MathUtil.lerp(at - l, x[l], x[l + 1]);
            p.z[j] = MathUtil.lerp(at - l, z[l], z[l + 1]);
        }
    }

    /** The point of m's course nearest to (x, z): how far it is, the width of the river there, where on m it is, and its segment. */
    private static void nearest(RiverPiece m, double x, double z, double[] out) {
        double best = Double.MAX_VALUE;
        for (int k = 0; k < m.segs; k++) {
            double ax = m.x[k], az = m.z[k], vx = m.x[k + 1] - ax, vz = m.z[k + 1] - az, l2 = vx * vx + vz * vz;
            double t = l2 == 0 ? 0 : MathUtil.clamp(((x - ax) * vx + (z - az) * vz) / l2, 0, 1);
            double ox = ax + t * vx - x, oz = az + t * vz - z, d = ox * ox + oz * oz;
            if (d >= best) continue;
            best = d;
            out[1] = MathUtil.lerp(t, m.w[k], m.w[k + 1]);
            out[2] = (k + t) / m.segs;
            out[3] = k;
        }
        out[0] = Math.sqrt(best);
    }

    /**
     * A brook that runs beside a river on its way to a place further down keeps to the bank: in the river's bed its
     * water, some blocks higher, stood on the river. (How far it moves depends on the place alone, so that its pieces
     * still meet; towards an end where it joins a river, not at all.)
     */
    void keepClear(RiverPiece p, double[] t, long n, boolean on) {
        double[] at = new double[4];
        for (int k = 0; k <= p.segs; k++) {
            p.minX = k == 0 ? p.x[k] : Math.min(p.minX, p.x[k]);
            p.maxX = k == 0 ? p.x[k] : Math.max(p.maxX, p.x[k]);
            p.minZ = k == 0 ? p.z[k] : Math.min(p.minZ, p.z[k]);
            p.maxZ = k == 0 ? p.z[k] : Math.max(p.maxZ, p.z[k]);
        }
        double[] far = new double[p.segs + 1], px = new double[p.segs + 1], pz = new double[p.segs + 1];
        boolean any = false;
        for (int i = ni(n) - 2; i <= ni(n) + 2; i++) {
            for (int j = nj(n) - 2; j <= nj(n) + 2; j++) {
                long id = id(i, j);
                if (hub.drainage.ocean(id) || hub.levels.acc(id) < RIVER_MIN_ACC || !hub.streams.runs(id) || hub.drainage.wetLakeAt(id) != null) continue;
                RiverPiece m = cachedPiece(id);
                if (m == null || p.minX > m.maxX + 60 || p.maxX < m.minX - 60 || p.minZ > m.maxZ + 60 || p.maxZ < m.minZ - 60) continue;
                // The bank on which most of the brook lies.
                int bank = 0;
                for (int k = 0; k <= p.segs; k++) {
                    nearest(m, p.x[k], p.z[k], at);
                    int s = (int) at[3];
                    if (at[0] < 60) bank += side(m.x[s], m.z[s], m.x[s + 1], m.z[s + 1], p.x[k], p.z[k]) > 0 ? 1 : -1;
                }
                for (int k = 0; k <= p.segs; k++) {
                    nearest(m, p.x[k], p.z[k], at);
                    int s = (int) at[3];
                    double vx = m.x[s + 1] - m.x[s], vz = m.z[s + 1] - m.z[s], l = Math.max(1e-9, Math.hypot(vx, vz)) * (bank < 0 ? -1 : 1);
                    double over = side(m.x[s], m.z[s], m.x[s + 1], m.z[s + 1], p.x[k], p.z[k]) / l;
                    double into = 0.5 * at[1] + 7 - (over < 0 ? -at[0] : at[0]);
                    if (at[0] > 0.5 * at[1] + 40 || into <= far[k]) continue;
                    far[k] = into;
                    px[k] = -vz / l;
                    pz[k] = vx / l;
                    any = true;
                }
            }
        }
        if (!any) return;
        for (int k = 0; k <= p.segs; k++) {
            double by = far[k] * (on ? 1 : MathUtil.smoothstep(1, 0.6, t[k]));
            p.x[k] += by * px[k];
            p.z[k] += by * pz[k];
        }
    }

    /** True when the second half of a course crosses the channel of m. */
    static boolean crosses(RiverPiece m, Course course) {
        double[] q = new double[2];
        course.at(0.5, q);
        double px = q[0], pz = q[1];
        for (int i = 1; i <= 16; i++) {
            course.at(0.5 + i / 32.0, q);
            for (int k = 0; k < m.segs; k++) {
                double ax = m.x[k], az = m.z[k], bx = m.x[k + 1], bz = m.z[k + 1];
                if (side(px, pz, q[0], q[1], ax, az) * side(px, pz, q[0], q[1], bx, bz) < 0
                        && side(ax, az, bx, bz, px, pz) * side(ax, az, bx, bz, q[0], q[1]) < 0) return true;
            }
            px = q[0];
            pz = q[1];
        }
        return false;
    }

    /** On which side of the line from a to b the point lies (sign). */
    private static double side(double ax, double az, double bx, double bz, double x, double z) {
        return (bx - ax) * (z - az) - (bz - az) * (x - ax);
    }

    /**
     * Where a tributary from the node at (cx, cz) joins the river piece m: on m's real course, a
     * little downstream of the point nearest the node, arriving at about 45 degrees to the river's
     * flow in dry country and 72 in wet (Seybold, Rothman, Kirchner 2017). Returns {control x, control z, end x, end z} of the tributary's last stretch and where on m that is, or null
     * when m is too far away.
     */
    static double[] junction(RiverPiece m, double cx, double cz, double w, double level, double wet, long hash) {
        int bk = -1;
        double bt = 0, bd = Double.MAX_VALUE;
        for (int k = 0; k < m.segs; k++) {
            double ax = m.x[k], az = m.z[k], vx = m.x[k + 1] - ax, vz = m.z[k + 1] - az;
            double l2 = vx * vx + vz * vz;
            double t = l2 == 0 ? 0 : MathUtil.clamp(((cx - ax) * vx + (cz - az) * vz) / l2, 0, 1);
            double d = Math.hypot(ax + t * vx - cx, az + t * vz - cz);
            if (d < bd) {
                bd = d;
                bk = k;
                bt = t;
            }
        }
        if (bk < 0 || bd > 3 * G) return null;
        // Into a river that reaches the sea: join it on land, where its water is its own (out at
        // the coast it is the sea's).
        int last = m.segs - 1;
        if (m.coastal) {
            last = (int) Math.floor(m.coastTg * m.segs) - 2;
            if (last < 0) return null;
            if (bk > last) {
                bk = last;
                bt = 1;
            }
        }
        // Downstream along the river, so the tributary meets it at a slant.
        double shift = MathUtil.clamp(0.45 * bd, 6, 60);
        int k = bk;
        double t = bt;
        while (true) {
            double sl = Math.hypot(m.x[k + 1] - m.x[k], m.z[k + 1] - m.z[k]);
            double rest = (1 - t) * sl;
            if (rest >= shift || k == last) {
                t = sl == 0 ? 1 : Math.min(1, t + shift / sl);
                break;
            }
            shift -= rest;
            k++;
            t = 0;
        }
        // Not where the river still runs higher than the tributary begins: further down then.
        while (k < last && m.surface((k + t) / m.segs, 0, false) > level + 0.3) {
            k++;
            t = 0;
        }
        if (k == last && m.surface((k + t) / m.segs, 0, false) > level + 0.3) t = 1;
        double vx = m.x[k + 1] - m.x[k], vz = m.z[k + 1] - m.z[k], vl = Math.hypot(vx, vz);
        if (vl == 0) return null;
        vx /= vl;
        vz /= vl;
        double ex = m.x[k] + t * (m.x[k + 1] - m.x[k]), ez = m.z[k] + t * (m.z[k + 1] - m.z[k]);
        // Which side the tributary comes from, and its arrival direction: into the river and with it.
        double side = vx * (cz - ez) - vz * (cx - ex) >= 0 ? 1 : -1;
        double phi = Math.toRadians(MathUtil.lerp(wet, 45, 72) + 20 * (Hash.unit(hash) - 0.5));
        double nx = -vz, nz = vx;
        double ux = vx * Math.cos(phi) - side * nx * Math.sin(phi), uz = vz * Math.cos(phi) - side * nz * Math.sin(phi);
        double reach = 0.45 * Math.hypot(ex - cx, ez - cz) + 0.3 * w + 4;
        return new double[]{ex - ux * reach, ez - uz * reach, ex, ez, (k + t) / m.segs};
    }

    /** The river piece of node n (cached), or null when there is none. */
    RiverPiece cachedPiece(long n) {
        if (hub.drainage.ocean(n)) return null;
        if (!hub.streams.runs(n)) return null;
        double a = hub.levels.acc(n);
        Tile t = hub.nodes.tile(n);
        int k = idx(n);
        RiverPiece p = (RiverPiece) PIECES.getAcquire(t.piece, k);
        if (p == null) {
            p = hub.reaches.piece(n, a);
            if (p == null) p = Hydrology.NO_PIECE;
            PIECES.setRelease(t.piece, k, p);
        }
        return p == Hydrology.NO_PIECE ? null : p;
    }

    /** True when two parts of the piece far apart along it come within a channel's reach of each other. */
    static boolean pinched(RiverPiece p, double[] t, double wA, double wN, double wB) {
        int n = p.segs + 1;
        double[] s = new double[n], w = new double[n];
        for (int k = 0; k < n; k++) {
            w[k] = t[k] < 0.5 ? MathUtil.lerp(t[k] * 2, wA, wN) : MathUtil.lerp((t[k] - 0.5) * 2, wN, wB);
            if (k > 0) s[k] = s[k - 1] + Math.hypot(p.x[k] - p.x[k - 1], p.z[k] - p.z[k - 1]);
        }
        for (int i = 0; i < n; i++) {
            for (int j = i + 2; j < n; j++) {
                double ww = 0.5 * (w[i] + w[j]);
                if (s[j] - s[i] < 3 * ww + 24) continue;
                double dx = p.x[j] - p.x[i], dz = p.z[j] - p.z[i];
                double gap = ww + Math.max(8, ww);
                if (dx * dx + dz * dz < gap * gap) return true;
            }
        }
        return false;
    }

    /** True when n brings the most water into {@code down} (ties by id). */
    boolean isMainUpstream(long n, long down, double a) {
        for (int d = 0; d < 8; d++) {
            long u = Drainage.step(down, d);
            if (u == n || hub.drainage.ocean(u) || hub.drainage.next(u) != down) continue;
            double ua = hub.levels.acc(u);
            if ((ua > a || (ua == a && u < n)) && hub.streams.runs(u)) return false;
        }
        return true;
    }
}
