package dev.tellus.engine;

import static dev.tellus.engine.RiverNodes.*;

import java.util.Arrays;

/** One smoothed piece of river around a node, as a short polyline. */
final class RiverPiece {
    /** Segments of a piece that does not meander (half on each side of its node). */
    static final int K = 8;
    /** Banks keep the level of the water this many blocks upstream, so a drop never leaks. */
    static final double LAG = 3;
    /** Height of the bank over the water in rapids (over the water {@link #LAG} blocks upstream, so it holds). */
    static final double RAPIDS_BANK = 0.2;
    /** Number of segments; the node's half point is always at segs / 2. */
    final int segs;
    final double[] x, z, w;

    RiverPiece() {
        this(K);
    }

    RiverPiece(int segs) {
        this.segs = segs;
        x = new double[segs + 1];
        z = new double[segs + 1];
        w = new double[segs + 1];
        k = new double[segs + 1];
        calm = new double[segs + 1];
        damp = new double[segs + 1];
        green = new double[segs + 1];
        vale = new double[segs + 1];
        slot = new double[segs + 1];
        canyon = new double[segs + 1];
        power = new double[segs + 1];
        load = new double[segs + 1];
    }

    /** The water {@code off} blocks downstream of tg (upstream when negative), also past the node. */
    private double along(double tg, double off) {
        if (tg < 0.5) {
            if (pa == null) return pb.top;
            double tau = 0.5 + tg + off / pa.len;
            return tau <= 1 ? pa.surface(tau, 0, false, 0) : pb.surface((tau - 1) * pa.len / pb.len, 0, false, 0);
        }
        double tau = down(tg) + off / pb.len;
        if (tau >= 0) return pb.surface(tau, 0, false, 0);
        return pa == null ? pb.top : pa.surface(1 + tau * pb.len / pa.len, 0, false, 0);
    }

    /** Fills calm and damp (wetness before, at and after the node). */
    void country(double wetA, double wetN, double wetB, double greenA, double greenN, double greenB) {
        for (int i = 0; i <= segs; i++) {
            double tg = i / (double) segs;
            green[i] = tg < 0.5 ? MathUtil.lerp(tg * 2, greenA, greenN) : MathUtil.lerp((tg - 0.5) * 2, greenN, greenB);
            boggy |= green[i] > 1;
            damp[i] = tg < 0.5 ? MathUtil.lerp(tg * 2, wetA, wetN) : MathUtil.lerp((tg - 0.5) * 2, wetN, wetB);
            calm[i] = falls() ? 0 : MathUtil.clamp(1.2 - 3 * (along(tg, -26) - along(tg, 26)), 0, 1);
        }
    }

    /** Signed curvature at each point (1/blocks): positive where the river turns left (+x to +z). */
    final double[] k;
    /** At each point: 1 where the water keeps one level, 0 in rapids; and how wet the country is. */
    final double[] calm, damp;
    /** How green the country is at each point (see {@link Hydrology#green}): sets the height of the banks. */
    final double[] green;
    /** Whether some of it lies in a swamp. */
    boolean boggy;
    /** How strong the valley is at each point (see {@link Hydrology#vale}). */
    final double[] vale;
    /** How much the valley is but the river's own cut, 0..1: without a broad floor, its sides close to the water and following every bend. */
    final double[] slot;
    /** How much its valley is a canyon, see {@link RiverLevels#canyon}. */
    final double[] canyon;
    /** How strong the current is at each point (see {@link Hydrology#strength}). */
    final double[] power;
    /** What the river has with it, 0 (fine mud) to 1 (stones), in each point: see {@link #load}. */
    final double[] load;
    /**
     * The valley around the river's bends, or null: at AXIS + 1 points of its middle line {@link #AT} numbers each:
     * x, z, the direction there (x, z), width of the floor to the left and right, of the terraces to the left and
     * right, depth below the land, how steep the sides are.
     */
    double[] axis;
    static final int AXIS = 12, AT = 10;
    /** How far the foot of its sides sways in and out at most, and how much of that each size of {@link Water#grain} makes. */
    double sway;
    final double[] mix = new double[Reaches.GRAINS];

    /** Noise with grains about size blocks wide, by so much: a blend of the two sizes next to it (see {@link Hydrology#grains}). */
    void mix(double size, double by) {
        double l = Math.log(size) / Math.log(2) - Reaches.FINEST;
        int i = Math.max(0, Math.min(Reaches.GRAINS - 2, (int) l));
        double t = MathUtil.clamp(l - i, 0, 1), n = by / Math.sqrt(t * t + (1 - t) * (1 - t));
        mix[i] += (1 - t) * n;
        mix[i + 1] += t * n;
    }

    /**
     * What the plain on the valley's floor goes by, along its middle line from half a piece above to half a piece
     * below, {@link #STEP} numbers for each point: x, z, level of the river, how green its banks are, strength of the valley.
     */
    double[] plain;
    static final int STEP = 5;
    /** The way the valley runs, all in all. */
    double leadX, leadZ;
    /** The lowest level of its plain, and how high its terraces go above that at least and at most. */
    double lowest, highLeast, highMost;

    /** The point of the valley's middle line nearest to a column goes into {@code to}, with how far all of them are. Returns how far outside of the valley the column lies, or less. */
    double nearest(double px, double pz, Water to) {
        int near = 0;
        for (int i = 0, o = 0; i <= AXIS; i++, o += AT) {
            double ox = px - axis[o], oz = pz - axis[o + 1], d = ox * ox + oz * oz;
            to.apart[i] = d;
            if (d < to.apart[near]) near = i;
        }
        to.nearest = near;
        return Math.sqrt(to.apart[near]) - axisWide;
    }

    /** How far past the foot of its sides and past the terraces they are surely so high above the floor, on land that much higher than the floor. */
    double runUp(double high, double land) {
        double hill = MathUtil.clamp((land + 4 - highMost) / (VALLEY_CLIMB + 3 * w[segs / 2]), Math.min(steep, Reaches.GENTLE), Reaches.GENTLE);
        return 4 + (high <= highLeast ? Math.max(0, high) / Reaches.GENTLE : highMost / Reaches.GENTLE + (high - highLeast) / Math.max(1e-6, hill));
    }

    /**
     * The last three of them for a column, into {@code to}: a mean over the middle line, the nearer the more. (Neither
     * from the nearest point of the river, which leaps from bend to bend, nor from that of the middle line: where
     * they leap, the plain and the hills behind it had a straight step.)
     */
    void lay(double px, double pz, double[] to) {
        double sum = 0, level = 0, green = 0, strong = 0;
        for (int o = 0; o < plain.length; o += STEP) {
            double ox = px - plain[o], oz = pz - plain[o + 1], d = ox * ox + oz * oz + 64, near = 1 / (d * d);
            sum += near;
            level += near * plain[o + 2];
            green += near * plain[o + 3];
            strong += near * plain[o + 4];
        }
        to[0] = level / sum;
        to[1] = green / sum;
        to[2] = strong / sum;
    }

    /** The box around that middle line, and how far the floor and the terraces reach from it at most. */
    double axisX0, axisZ0, axisX1, axisZ1, axisWide;

    /** How far (x, z) lies outside of that valley, or less. */
    double outside(double px, double pz) {
        return Math.hypot(Math.max(0, Math.max(axisX0 - px, px - axisX1)), Math.max(0, Math.max(axisZ0 - pz, pz - axisZ1))) - axisWide;
    }

    /** Where the water comes down by a block: how many blocks along the river (see {@link #way}), and its level above each such step. */
    double[] stepAt;
    int[] stepFrom;
    /** Length of the river up to each point. */
    double[] way;

    /**
     * Finds the steps of the water. Each is a slide of a few blocks: the last of them before the step hold
     * flowing water, lower and lower, as it would run by itself (see {@link #slide}).
     */
    void steps() {
        way = new double[segs + 1];
        for (int i = 1; i <= segs; i++) way[i] = way[i - 1] + Math.hypot(x[i] - x[i - 1], z[i] - z[i - 1]);
        if (dry || way[segs] < 1) return;
        // (And a little further both ways: a slide may begin before the next piece does, or the last step lie in the one before.)
        double[] at = new double[8];
        int[] from = new int[8];
        int n = 0;
        double last = pa == null || spring ? 0 : -9, before = waterAt(tg(last)), end = way[segs] + (trib || sea ? 0 : 9);
        for (double l = last + 1.5; l <= end; l += 1.5) {
            double here = waterAt(tg(l));
            for (int y = (int) Math.floor(before + 1e-4), to = (int) Math.floor(here + 1e-4); y > to; y--) {
                double a = last, b = l;
                for (int q = 0; q < 5; q++) {
                    double mid = 0.5 * (a + b);
                    if (Math.floor(waterAt(tg(mid)) + 1e-4) >= y) a = mid;
                    else b = mid;
                }
                if (n == at.length) {
                    at = Arrays.copyOf(at, 2 * n);
                    from = Arrays.copyOf(from, 2 * n);
                }
                at[n] = b;
                from[n++] = y;
            }
            before = here;
            last = l;
        }
        stepAt = Arrays.copyOf(at, n);
        stepFrom = Arrays.copyOf(from, n);
        if (stand != null || slim) lips();
    }

    /** The small falls of a steep reach: how far along the river each is, a point of its lip, and the way over it (along x or along z). */
    private double[] lipAt, lipX, lipZ, lipDx, lipDz;

    /** Lays the lip of every small fall along the grid of blocks: square to a winding brook each of them was a jagged stair of its own. */
    private void lips() {
        int n = 0;
        double[] at = new double[stepAt.length];
        for (int i = 1; i < stepAt.length; i++) {
            if (stepAt[i] - stepAt[i - 1] < 1 && (n == 0 || stepAt[i] - at[n - 1] > 1)) at[n++] = stepAt[i];
        }
        if (n == 0) return;
        lipX = new double[n];
        lipZ = new double[n];
        lipDx = new double[n];
        lipDz = new double[n];
        for (int i = 0; i < n; i++) {
            lipX[i] = pointAt(x, at[i]);
            lipZ[i] = pointAt(z, at[i]);
            double dx = pointAt(x, at[i] + 6) - pointAt(x, at[i] - 6), dz = pointAt(z, at[i] + 6) - pointAt(z, at[i] - 6);
            if (Math.abs(dx) >= Math.abs(dz)) lipDx[i] = Math.signum(dx);
            else lipDz[i] = Math.signum(dz);
        }
        lipAt = Arrays.copyOf(at, n);
    }

    /** One coordinate of the middle line so many blocks along the river, straight on past its ends. */
    private double pointAt(double[] v, double l) {
        int i = 0;
        while (i < segs - 1 && way[i + 1] < l) i++;
        return v[i] + (v[i + 1] - v[i]) * (l - way[i]) / Math.max(1e-6, way[i + 1] - way[i]);
    }

    /** Place along the piece (0..1) that counts for the water at x, z, which lies d blocks from the middle line beside tg: see {@link #lips}. */
    double square(double tg, double x, double z, double d, double half) {
        if (lipAt == null || d > half + 10) return tg;
        int k = Math.min(segs - 1, Math.max(0, (int) (tg * segs)));
        double l = MathUtil.lerp(tg * segs - k, way[k], way[k + 1]), room = slim ? 11 : 7;
        int i = 0;
        for (int j = 1; j < lipAt.length; j++) if (Math.abs(lipAt[j] - l) < Math.abs(lipAt[i] - l)) i = j;
        if (i > 0) room = Math.min(room, 0.5 * (lipAt[i] - lipAt[i - 1]));
        if (i + 1 < lipAt.length) room = Math.min(room, 0.5 * (lipAt[i + 1] - lipAt[i]));
        double off = Math.abs(l - lipAt[i]);
        if (off >= room) return tg;
        double past = (x - lipX[i]) * lipDx[i] + (z - lipZ[i]) * lipDz[i];
        return MathUtil.clamp(tg(MathUtil.lerp(MathUtil.smoothstep(room, 0.5 * room, off) * MathUtil.smoothstep(half + 10, half + 5, d), l, lipAt[i] + past)), 0, 1);
    }

    /** Up to which width a river counts as a brook here, see {@link #slim}. */
    private static final double SLIM = 8;

    /** Whether a small fall of a steep reach is near: its water is too fast for ice. (The lip froze, and the fall below ran dry.) */
    boolean byLip(double tg) {
        if (stand == null || lipAt == null) return false;
        double l = along(tg);
        for (double at : lipAt) if (l - at > -11 && l - at < 14) return true;
        return false;
    }

    /** Whether the place along it has to be squared first: see {@link #square}. */
    boolean squared() {
        return lipAt != null;
    }

    /** How full the last block before a fall is at least, one less. */
    static final int BENT = 4;

    /** The levels where the water stands on its way down a steep reach, from the highest on, or null: see {@link #gather}. */
    double[] stand;

    /**
     * Gathers the way down of a steep reach into small falls with quiet pools between them, as mountain rivers do.
     * How high they are depends on how steep the reach is, how broad the river and how strong its current; on a
     * gentle reach it stays with a block now and then. (Everywhere a block down every third block, the whole width of the
     * river was a flight of stairs.) Both ends and the node keep their level, for there other pieces meet it.
     */
    void gather() {
        double[] levels = new double[32];
        int n = 0;
        for (int half = spring || pa == null ? 1 : 0; half < 2; half++) {
            if ((half == 0 ? pa : pb).at.length > 0) continue;
            double from = 0.5 * half, high = surface(from, 0, true), low = surface(from + 0.5, 0, true), drop = high - low;
            if (drop < 1.6) continue;
            int first = 0, last = 24;
            while (first < 23 && surface(from + (first + 1) / 48.0, 0, true) > high - 0.05) first++;
            while (last > first + 1 && surface(from + (last - 1) / 48.0, 0, true) < low + 0.05) last--;
            double far = 0;
            for (int i = half * segs / 2; i < (half + 1) * segs / 2; i++) far += Math.hypot(x[i + 1] - x[i], z[i + 1] - z[i]);
            double run = Math.max(1, (last - first) / 24.0 * far), wide = w[half == 0 ? segs / 4 : segs * 3 / 4];
            double each = Math.min(3.4 + 0.02 * wide + 7 * MathUtil.smoothstep(0.25, 0.6, drop / run), drop / run * (7 + 0.5 * wide + 7 * MathUtil.smoothstep(0.25, 0.5, drop / run)) * MathUtil.lerp(power[half == 0 ? segs / 4 : segs * 3 / 4], 0.8, 1.2));
            // (On a slope that gives every block four blocks of way or more the water glides down: see slide.)
            if (each < 1.6 || drop < 0.27 * run) continue;
            int m = (int) MathUtil.clamp(Math.round(drop / each), 1, 12);
            if (n == 0) levels[n++] = high;
            long s = Hash.mix(Double.doubleToLongBits(high) ^ Double.doubleToLongBits(low));
            for (int i = 1; i <= m; i++) levels[n++] = i == m ? low : high - drop * (i + 0.4 * (Hash.unit(Hash.mix(s + i)) - 0.5)) / m;
        }
        if (n > 0) stand = Arrays.copyOf(levels, n);
    }

    private double stands(double s) {
        if (s > stand[0]) return s;
        for (int i = 0; i < stand.length; i++) if (s >= stand[i] - 0.02) return i == 0 ? stand[0] : stand[i] + glide(i, s, 0);
        return s;
    }

    /** How much of the way from one small fall to the next the water comes down by gliding, block by block, before it falls. (Level from fall to fall it was a flight of stairs.) */
    private double glide(int i, double s, double late) {
        double high = stand[i - 1], low = stand[i], whole = Math.floor(high + 1e-4) - Math.floor(low + 1e-4);
        int n = whole < 2 ? 0 : whole < 4 ? 1 : 2;
        double past = (high - s) / Math.max(1e-6, high - low) - late;
        // (A higher one comes down in a smooth slope and has its pool under that: in one sheet it stood in the hillside like a door.)
        if (whole >= 4) return whole - 1 - Math.floor(MathUtil.smoothstep(0, SLOPING, past) * (whole - 1) + 0.5);
        return n == 0 ? 0 : n - Math.min(n, Math.max(0, Math.floor(past * (n + 1) + 0.25)));
    }

    /** Which part of its way a higher one of the small falls slopes; the rest is its pool. */
    private static final double SLOPING = 0.6;

    private double waterAt(double tg) {
        return surface(tg, 0, true) - (tribToSea > 0 ? tribToSea * MathUtil.clamp((tg - 0.5) / (coastTg - 0.5), 0, 1) : 0);
    }

    /** Where on the piece (0..1) the river is after so many blocks. */
    double tg(double l) {
        if (l < 0) return l * 0.5 / Math.max(1, way[segs / 2]);
        int i = 0;
        while (i < segs - 1 && way[i + 1] < l) i++;
        double len = way[i + 1] - way[i];
        // (Past its end at the pace of its second half.)
        if (l > way[segs]) return 1 + (l - way[segs]) * 0.5 / Math.max(1, way[segs] - way[segs / 2]);
        return (i + (len < 1e-9 ? 0 : (l - way[i]) / len)) / segs;
    }

    /**
     * How full the top block of water is, 1..8 (8: a whole one, still water), l blocks along the river where its
     * level is y. {@code pace}: how much of a block along the river one block along x or z is; water that runs
     * by itself loses one eighth with each of those.
     */
    int slide(double l, int y, double pace) {
        if (stepAt == null) return 8;
        for (int i = 0; i < stepAt.length; i++) {
            if (stepAt[i] <= l) continue;
            if (stepFrom[i] != y) return 8;
            double run = i > 0 && stepFrom[i - 1] == y + 1 ? stepAt[i] - stepAt[i - 1] : 1e9;
            // (Right under a step the water is whole again, or it would have no source there.)
            if (run < 2 || run < 1e8 && l - stepAt[i - 1] < 1.2 * pace) return 8;
            // (Before a small fall it only bends down to the edge, by half a block.)
            // (And in the first trickle of a brook, which looked like a dry furrow with water on its floor.)
            boolean thread = trickle >= 0 && stand == null && !falls() && l - way[trickle] < 26;
            int least = thread || i + 1 < stepAt.length && stepAt[i + 1] - stepAt[i] < 1 ? BENT : 0;
            return (int) MathUtil.clamp(least + Math.ceil((stepAt[i] - l) / pace * Math.max(1, (8 - least) * pace / run)), 1, 8);
        }
        return 8;
    }

    /** How much wider the water is on each side where a small fall of a steep reach has worn out a pool. */
    double worn(double tg) {
        if (stand == null || stepAt == null) return 0;
        int k = Math.min(segs - 1, (int) (tg * segs));
        double l = MathUtil.lerp(tg * segs - k, way[k], way[k + 1]), more = 0;
        for (int i = 1; i < stepAt.length; i++) {
            double past = l - stepAt[i];
            double reach = 6 + 5 * Hash.unit(Hash.mix((long) Math.floor(stepAt[i] * 8) + 71));
            if (past > 1 && past < reach && stepAt[i] - stepAt[i - 1] < 1) more = Math.max(more, MathUtil.smoothstep(1, 2.5, past) * MathUtil.smoothstep(reach, reach - 3, past));
        }
        return 1.4 * more;
    }

    /** How many blocks along the river that place is. */
    double along(double tg) {
        int k = Math.min(segs - 1, Math.max(0, (int) (tg * segs)));
        return MathUtil.lerp(tg * segs - k, way[k], way[k + 1]);
    }

    /** How uneven its edges are: where it comes down in small falls the steps are unrest enough. */
    double frayed() {
        return stand == null ? 1 : 0.6;
    }

    /** Whether the water comes down a block less than {@code within} blocks up or down the river from there. */
    boolean stepBy(double l, double within) {
        for (int i = 0; stepAt != null && i < stepAt.length; i++) if (Math.abs(stepAt[i] - l) < within) return true;
        return false;
    }

    /** Segments per block of the coarse index that lets a column skip far parts of a piece. */
    static final int B = 8;
    /** Per block of B segments: bounding box, widest point, lowest bank level it can have. */
    double[] bx0, bz0, bx1, bz1, bw, bBank;
    /** Per block of a piece with falls: the lowest level of the even slope its valley sides follow. */
    double[] bEven;
    /** Per block: how wet it is at most, and the least height of the land over its bank level. */
    double[] bDamp, bRise;
    /** Highest bank level anywhere along the piece (also looking back past its start). */
    double bankTop;
    /** Bank level at each point, and the lowest of them. */
    double[] bankAt;
    double bankLow;

    /** Fills the block index; called once the piece is complete (widths, coast). */
    void blocks() {
        int nb = (segs + B - 1) / B;
        bx0 = new double[nb];
        bz0 = new double[nb];
        bx1 = new double[nb];
        bz1 = new double[nb];
        bw = new double[nb];
        bBank = new double[nb];
        bEven = falls() ? new double[nb] : null;
        bDamp = new double[nb];
        bRise = new double[nb];
        // The bank falls downstream within each half, so a block's lowest bank is at its end
        // (or just before the node, where the upstream link hands over to the downstream one).
        double beforeNode = pa == null ? pb.top : bank(0.4999999);
        for (int b = 0; b < nb; b++) {
            int k0 = b * B, k1 = Math.min(segs, k0 + B);
            double x0 = Double.MAX_VALUE, z0 = Double.MAX_VALUE, x1 = -Double.MAX_VALUE, z1 = -Double.MAX_VALUE, wm = 0;
            for (int i = k0; i <= k1; i++) {
                x0 = Math.min(x0, x[i]);
                z0 = Math.min(z0, z[i]);
                x1 = Math.max(x1, x[i]);
                z1 = Math.max(z1, z[i]);
                wm = Math.max(wm, w[i]);
            }
            if (pool) wm *= 1 + LakeShores.POOL_SHORE;
            bx0[b] = x0;
            bz0[b] = z0;
            bx1[b] = x1;
            bz1[b] = z1;
            bw[b] = wm;
            double low = bank((double) k1 / segs);
            if (2 * k0 < segs && 2 * k1 >= segs) low = Math.min(low, beforeNode);
            bBank[b] = low;
            if (bEven != null) bEven[b] = 2 * k0 < segs && 2 * k1 >= segs ? Math.min(even((double) k1 / segs), even(0.4999999)) : even((double) k1 / segs);
        }
        bankTop = Math.max(pb.top, pa == null ? pb.top : pa.top);
        bankAt = new double[segs + 1];
        bankLow = Double.MAX_VALUE;
        for (int i = 0; i <= segs; i++) {
            bankAt[i] = bank((double) i / segs);
            bankLow = Math.min(bankLow, bankAt[i]);
        }
        for (int b = 0; b < nb; b++) {
            int k0 = b * B, k1 = Math.min(segs, k0 + B);
            // (Level water: its fraction is known; otherwise it may be anything below one.)
            double frac = bankAt[k0] - bBank[b] < 1e-6 ? bBank[b] - Math.floor(bBank[b] + 1e-4) : 1, low = RAPIDS_BANK;
            for (int i = k0; i <= k1; i++) {
                low = Math.min(low, RAPIDS_BANK + calm[i] * ((green[i] > 1 ? -1.3 : 0.1) - frac - RAPIDS_BANK));
                bDamp[b] = Math.max(bDamp[b], damp[i]);
            }
            bRise[b] = low - 1e-3;
        }
    }

    /** How the river bends where the piece meets the next ones, the same for both of them (see {@link #sway}), or NaN. */
    double bendA = Double.NaN, bendB = Double.NaN;

    /** Fills {@link #k}, smoothed over neighbouring points. */
    void bends() {
        for (int i = 1; i < segs; i++) {
            double ax = x[i] - x[i - 1], az = z[i] - z[i - 1], bx = x[i + 1] - x[i], bz = z[i + 1] - z[i];
            double la = Math.hypot(ax, az), lb = Math.hypot(bx, bz);
            if (la == 0 || lb == 0) continue;
            double turn = Math.atan2(ax * bz - az * bx, ax * bx + az * bz);
            k[i] = turn / (0.5 * (la + lb));
        }
        if (segs > 1) {
            k[0] = k[1];
            k[segs] = k[segs - 1];
        }
        double[] tmp = new double[segs + 1];
        // (On a big river the points lie closer together than its bends need.)
        for (int pass = 0; pass < (bar == null ? 2 : 12); pass++) {
            for (int i = 0; i <= segs; i++) {
                double l = k[Math.max(0, i - 1)], r = k[Math.min(segs, i + 1)];
                tmp[i] = 0.25 * l + 0.5 * k[i] + 0.25 * r;
            }
            System.arraycopy(tmp, 0, k, 0, segs + 1);
        }
        // (Each piece by itself saw another bend there: the bed and the banks had a straight step across the river.)
        for (int i = 0; i <= segs; i++) {
            double at = i / (double) segs;
            if (at < 0.25 && !Double.isNaN(bendA)) k[i] = MathUtil.lerp(MathUtil.smoothstep(0, 0.25, at), bendA, k[i]);
            if (at > 0.75 && !Double.isNaN(bendB)) k[i] = MathUtil.lerp(MathUtil.smoothstep(1, 0.75, at), bendB, k[i]);
        }
    }
    /** Link from the main upstream node (null at a source) and the link downstream. */
    FallProfile pa, pb;
    /** A tributary runs its whole link into the junction instead of half of it. */
    boolean trib;
    /** The stream begins at the node: the piece's first half is a hollow without water. */
    boolean spring;
    /** How far the valley sides stray from their even distance (steep ones less). */
    double spurs;
    /** Whether it crosses a hollow that sediment has filled: at its start, node and end, 0 or 1; or null. */
    double[] fill;
    /** Big rivers: how much of a point bar lies in the bend at each point, 0..1, negative where the river turns the other way (as {@link #k}); or null. */
    double[] bar;
    /** With a pool at that source, wider than the brook. */
    boolean pool;
    /** An old arm beside it, or null: centre, radius, half width, how far it opens, which way it lies, level, how long and how askew the loop is. */
    double[] arm;
    /** A side arm that leaves it and comes back, or null: see {@link Mouths#branch}. */
    double[] branch;
    /** How much each point belongs to the wet hollow around that source, 0..1, or null. */
    double[] seep;
    /** 1 where the spring has washed a niche with a steep back wall into its hill (see {@link Grotto}), else 0. */
    double niche;
    /** The spring that fills the pool: where it is (x, z) and which way its water falls (x, z), how far over the pool it comes out and over how many blocks to each side, or null. See {@link Hydrology#fount}. */
    int[] fount;
    /** The point where it begins as a trickle, or -1. */
    int trickle = -1;
    /** Where the river goes through a hill underground, or null: from which of its points to which, how high the hill stands over the water. */
    double[] arch;
    /** In level country the water wells up in the pool itself: how deep the hole is that it comes from. */
    double eye;
    /** The cave the stream flows out of, or null; worked out when a chunk close by asks for it. */
    private Grotto grotto;
    private volatile boolean asked;

    Grotto grotto(TerrainEngine engine) {
        if (!asked) {
            int s = segs / 2;
            grotto = niche == 0 ? null : Grotto.dig(engine, x, z, s, Hash.mix(Double.doubleToLongBits(x[s]) ^ Hash.mix(Double.doubleToLongBits(z[s]) + 0x6707L)));
            asked = true;
        }
        return grotto;
    }
    /** A bed without water: a gully or a seasonal stream. */
    boolean dry;
    /** How far the dry bed reaches beyond the water on each side, where one passes into the other, or null. */
    double[] margin;
    /** How far from it the piece can shape the ground, and over which last stretch its valley ends. */
    double reach = REACH, rim = 140;
    /** Ends in the sea (not in a delta): its channel fades out towards the end. */
    boolean sea;
    /** Runs into the sea, through a delta or not. */
    boolean coastal;
    /** Coastal: where along the piece (0..1) it reaches the sea, and its length in blocks. */
    double coastTg = 1, length;
    /** A stream crossing the beach: how far its junction lies above the sea (lowered evenly). */
    double tribToSea;
    /** Level (whole blocks) of the lake the river stands in or runs into here, or NaN. */
    double lakeAt = Double.NaN;
    double steep;
    double minX, minZ, maxX, maxZ;

    /** Width of the water on segment k at t (0..1). Above a spring none: a pool there ends round, not in a tongue. */
    double wide(int k, double t) {
        return spring && !dry && k < segs / 2 ? 0 : MathUtil.lerp(t, w[k], w[k + 1]);
    }

    /** Water surface at piece parameter tg (0..1), d blocks from the middle line. */
    double surface(double tg, double d, boolean channel) {
        return surface(tg, d, channel, 0, 0);
    }

    /** The same with a waterfall's lip lying back by this much (see lip), u blocks from the middle line (its sign is the side). */
    double surface(double tg, double d, boolean channel, double back, double u) {
        // (Above a spring only its own pool can hold water, and that is level.)
        double s = tg >= 0.5 ? pb.surface(down(tg), d, channel, 0, back, turnB, u) : pa == null || spring && !dry ? pb.top : pa.surface(0.5 + tg, d, channel, 0, back, turnA, u);
        if (lakeCap != null) s = overLake(s, tg);
        return stand == null ? s : stands(s);
    }

    /**
     * Coming down steeply to a lake: the highest level the water may have at each point, and which share of what is over it stays.
     * (Told to every column by its own way to the shore, the steps lay along the shore and cut the pools of the brook aslant.)
     */
    double[] lakeCap, lakeFree;

    private double overLake(double s, double tg) {
        double at = MathUtil.clamp(tg, 0, 1) * segs;
        int k = Math.min(segs - 1, (int) at);
        return LakeShores.atMost(s, MathUtil.lerp(at - k, lakeCap[k], lakeCap[k + 1]), MathUtil.lerp(at - k, lakeFree[k], lakeFree[k + 1]));
    }

    /** For each waterfall of the links above and below: how far its lip lies back with every block across the river. Null: there is none. */
    private double[] turnA, turnB;

    /** A brook with falls: their lips lie as straight as those of a steep reach, see {@link #lips}. */
    private boolean slim;

    /**
     * Turns the waterfalls so that each stands along the blocks, however the river comes to it: square to a river that
     * runs askew its lip was a saw, and the water came down in as many strips as it is broad.
     */
    void turn() {
        slim = falls() && !dry;
        for (int k = 0; k <= segs && slim; k++) slim = w[k] < SLIM;
        if (slim) {
            if (pa != null) turnA = new double[pa.at.length];
            turnB = new double[pb.at.length];
            return;
        }
        if (pa != null) turnA = turned(pa, true);
        turnB = turned(pb, false);
    }

    private double[] turned(FallProfile q, boolean above) {
        if (q.at.length == 0) return null;
        double[] by = new double[q.at.length];
        for (int i = 0; i < by.length; i++) {
            double tg = above ? q.at[i] - 0.5 : trib ? 0.5 + 0.5 * q.at[i] : 0.5 + q.at[i];
            if (tg < 0 || tg > 1) continue; // it lies in the next piece
            int k = Math.min(segs - 1, (int) (tg * segs));
            double vx = x[k + 1] - x[k], vz = z[k + 1] - z[k], wide = MathUtil.lerp(tg * segs - k, w[k], w[k + 1]);
            if (vx == 0 && vz == 0) continue;
            // (Of a great river only the middle part of the way: askew over all its width one end would lie far below the other.)
            by[i] = (Math.abs(vx) >= Math.abs(vz) ? vz / vx : -vx / vz) * Math.min(1, 18 / Math.max(1, wide));
        }
        return by;
    }

    /** Whether the falls of this piece come down a slope and not as sheets. */
    boolean slopes() {
        return (pb.at.length > 0 ? pb.kind : pa.kind) == FallProfile.SLOPE;
    }

    /**
     * How many blocks a waterfall's lip lies back at this offset from the middle line (its sign is the
     * side): an uneven edge. By the offset alone, so that the water never climbs on its way down.
     */
    double lip(double u, double w) {
        long s = pb.at.length > 0 ? pb.salt : pa.salt;
        double form = Hash.unit(Hash.mix(s + 501)), v = MathUtil.clamp(2 * u / Math.max(1, w), -1.3, 1.3), side = Hash.unit(Hash.mix(s + 502)) < 0.5 ? -1 : 1;
        // (On a brook the middle of the lip lies back by one block, or it lies straight.)
        boolean slope = slopes();
        if (slim) return w < 5 || form > 0.6 || slope ? 0 : 0.9 * Math.max(0, 1 - v * v);
        // One easy line over the whole river: bowed, askew, or bowed one way and then the other. It steps back by a block at most every
        // third block. (Steeper, single columns of water stood out of the sheet. On a slope those steps are what stood out: there it goes on evenly.)
        double wide = slope ? u : 3 * Math.round(u / 3), most = 0.27 * MathUtil.smoothstep(4, 9, w), half = 0.5 * w;
        if (form < 0.35) return Math.max(0, most * (half - Math.abs(wide)));
        if (form < 0.75) return Math.max(0, most * (half + side * wide));
        return Math.max(0, most * 0.35 * w * (1 + side * StrictMath.sin(2.6 * wide / Math.max(1, half))));
    }

    private static double wave(long s, double v) {
        double i = Math.floor(v);
        return MathUtil.lerp(MathUtil.smoothstep(0, 1, v - i), Hash.unit(Hash.mix(s + (long) i)), Hash.unit(Hash.mix(s + 1 + (long) i)));
    }

    /** Half width of the water: wider in the pool under a fall. */
    double basin(double tg, double half, double rough) {
        if (tg < 0.5) return pa == null ? half : pa.basin(0.5 + tg, half, rough);
        return pb.basin(down(tg), half, rough);
    }

    /**
     * The land beside a fall: rock right by the water only, and from there on a slope that comes down
     * along the river, no steeper than a wooded hillside. (It used to be a half circle of cliffs.)
     */
    double beside(double tg, double side, double crag, double cleft, double evenOut, double u) {
        // (Further out it begins further down: in a bend it must not undercut the bank above the lip.)
        // (Right by the water it comes down with the fall, in ledges whose edges are broken: standing on, it made a slot with walls like planks.)
        // (The broken edge comes on top of the limit: with it below, all the side of the valley dropped along one straight line.)
        double late = Math.min(8.5, 1.3 + 1.1 * Math.max(0, side)) + 5.5 * crag * MathUtil.smoothstep(0.4, 2.6, side), level;
        if (tg < 0.5) {
            level = pa == null ? pb.top : pa.eased(0.5 + tg, -late, side, crag, cleft, turnA, u);
        } else {
            double tau = down(tg);
            level = pb.eased(tau, -late, side, crag, cleft, turnB, u);
            // (The slope of a fall just above the node goes on below it.)
            if (pa != null && !spring) level += pa.eased(1, tau * pb.len - late, side, crag, cleft, turnA, u) - pa.surface(1, 0, false, 0);
        }
        // (Beside the water the rock steps down to it, here by a block and there by two or three: as high as the rest it was a frame of boards.)
        level -= 4 * crag * crag * MathUtil.smoothstep(4, 0.8, side);
        return MathUtil.lerp(evenOut, Math.max(bank(tg), level), even(tg));
    }

    /** How far a place is from the falls of the piece, 0..1: right by them the rock decides, beyond them it is a brook like any other. */
    double free(double tg) {
        if (!falls()) return 1;
        double by = past(tg);
        return MathUtil.smoothstep(3, 7, by > 0 ? 0.6 * by : -by);
    }

    /** Whether its banks have bays there, 0..1: none by a fall, where they would cut into the high bank beside its pool. */
    double bays(double tg) {
        return falls() ? MathUtil.smoothstep(0.7, 1, free(tg)) : stand != null && stepBy(along(tg), 6) ? 0 : 1;
    }

    /** Blocks past the nearest lip along the river, negative above it. */
    double past(double tg) {
        double best = 1e9;
        for (int side = 0; side < 2; side++) {
            FallProfile p = side == 0 ? pa : pb;
            if (p == null || side == 0 && spring) continue;
            double way = side == 0 ? tg < 0.5 ? (0.5 + tg) * p.len : p.len + down(tg) * pb.len
                    : tg < 0.5 ? pa == null ? 0 : (tg - 0.5) * pa.len : down(tg) * p.len;
            for (double at : p.at) if (Math.abs(way - at * p.len) < Math.abs(best)) best = way - at * p.len;
        }
        return best;
    }

    /**
     * Where on the downstream link (0..1) the piece is at tg >= 0.5. A river running into the
     * sea comes down to the sea's level by the shoreline, not out at the next node in the sea:
     * otherwise it would reach the coast standing blocks above the sea.
     */
    double down(double tg) {
        if (coastal && coastTg > 0.5) return Math.min(1, (tg - 0.5) / (coastTg - 0.5));
        return trib ? (tg - 0.5) * 2 : tg - 0.5;
    }

    /** Level the banks must hold here: the water a few blocks upstream. */
    double bank(double tg) {
        return bank(tg, LAG);
    }

    /** The water {@code lag} blocks upstream. */
    double bank(double tg, double lag) {
        // (The dry hollow above a spring has none to hold either: three blocks of its slope stood behind the first water as a wall.)
        double s = before(tg, lag);
        if (lakeCap != null) s = overLake(s, tg - lag / Math.max(1, length));
        if (stand == null || s > stand[0]) return s;
        // (Beside a small fall the bank comes down over the first third of the pool below it: dropping with the water it was a wall,
        // and half of it at once let the water out.)
        for (int i = 1; i < stand.length; i++) {
            double high = stand[i - 1], low = stand[i];
            if (s < low - 0.02) continue;
            double past = (high - s) / Math.max(1e-6, high - low);
            if (high - low >= 4) return Math.max(MathUtil.lerp(MathUtil.smoothstep(0, SLOPING, past - 0.06), high, low), low + glide(i, s, 0));
            return MathUtil.lerp(MathUtil.smoothstep(0, 0.3, past), high, low + Math.min(1, glide(i, s, 0.06)));
        }
        return s;
    }

    private double before(double tg, double lag) {
        if (tg < 0.5) return pa == null ? pb.top : pa.surface(0.5 + tg, 0, false, spring && !dry ? 0 : lag);
        double tau = down(tg), before = lag - tau * pb.len;
        // Looking back past the node, into the link above it. (Or the banks would step there.)
        // (Not above a spring: there is no water to hold, and its first pool got walls of three blocks.)
        if (before > 0 && pa != null && !spring) return pa.surface(1, 0, false, before);
        return pb.surface(tau, 0, false, lag);
    }

    boolean falls() {
        return pb.at.length > 0 || (pa != null && pa.at.length > 0);
    }

    /** The surface as if it sloped evenly, without falls: what the valley sides follow. */
    double even(double tg) {
        if (tg < 0.5) return pa == null ? pb.top : pa.even(0.5 + tg);
        return pb.even(down(tg));
    }

    /** Extra depth of plunge pools under falls. */
    double pool(double tg, double d, double u) {
        if (tg < 0.5) return pa == null ? 0 : pa.pool(0.5 + tg, d, turnA, u);
        return pb.pool(down(tg), d, turnB, u);
    }
}
