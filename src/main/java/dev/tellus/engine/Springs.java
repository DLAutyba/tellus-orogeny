package dev.tellus.engine;

import static dev.tellus.engine.RiverNodes.*;

import java.util.List;

/** Where brooks come out of the ground: bowls, springs in the rock, and arches a river goes through. */
final class Springs {
    private final Hydrology hub;
    private final TerrainEngine engine;
    private final Noise bedNoise;

    Springs(Hydrology hub) {
        this.hub = hub;
        this.engine = hub.engine;
        this.bedNoise = hub.bedNoise;
    }

    /**
     * How a river begins, by its ground. Where glaciers were, it often flows out of a tarn, a
     * small lake in a cirque. Elsewhere it seeps out of the ground as a trickle, or it comes out of the rock at the foot of
     * a slope and fills a pond there (see {@link #fount}): mostly in hills and mountains. In level country a pond is rare, and its
     * water wells up from a hole in its bed. (Without a spring it looked like a lake that nothing flows into.)
     */
    void source(RiverPiece p, long n, double a, int at, FallProfile head, long hash) {
        double r = Hash.unit(Hash.mix(hash + 4)), size = Hash.unit(Hash.mix(hash + 5));
        boolean flat = head != null ? head.drop < 8 : hub.nodes.steep(n) < 0.35;
        double pond;
        boolean tarn = false;
        // Most brooks just seep out of the ground; only some have a pool.
        double few = MathUtil.lerp(MathUtil.smoothstep(6, RIVER_MIN_ACC, a), 0.4, 1), ice = hub.nodes.wise(n).ice[idx(n)];
        if (p.dry) pond = 0;
        else if (ice > 0.3 && hub.nodes.steep(n) < 0.7 && r < (0.35 + 0.3 * ice) * few) {
            tarn = true;
            // A tarn. (Not on a steep slope: behind it the hill was cut off by a wall.)
            pond = (10 + 12 * size) * (0.4 + 0.6 * few) * (1 + 0.25 * ice) * MathUtil.lerp(MathUtil.smoothstep(0.35, 0.7, hub.nodes.steep(n)), 1, 0.5);
        } else if (hub.nodes.steep(n) < 1.3 && r < 0.8 && !hub.shores.byLake(p.x[at], p.z[at])) pond = 6.5 + 5.5 * size;
        else pond = 0;
        // (Only as wide as the ground around it is level: it would be dug into the slope behind. The rocks of a spring hide some of that.)
        // (And no longer than its water stands level: a step ran across the middle of it.)
        while (pond > 0 && (hub.shores.rim(p.x[at], p.z[at], 0.5 * pond + 2) > p.pb.top + (tarn ? 3 : 10) || Reaches.fallsWithin(p, at, pond + 1))) pond = pond < 6 ? 0 : 0.8 * pond;
        int[] fount = pond == 0 || tarn ? null : spring(p, at, pond, 2.5, hash);
        if (pond > 0 && !tarn && fount == null && r > 0.2 * few) pond = 0;
        // The hollow above carries no water.
        for (int k = 0; k < at; k++) p.w[k] = 0;
        if (!p.dry) {
            // The first water stands level with the grass in a small wet hollow, not in a slot.
            p.seep = new double[p.segs + 1];
            for (int k = 0; k <= p.segs; k++) {
                double away = Courses.half(p.x[k], p.z[k], p.x[at], p.z[at]);
                p.seep[k] = k < at ? MathUtil.smoothstep(9, 1, away) : MathUtil.smoothstep(44, 9, away);
            }
            if (pond == 0 && Hash.unit(Hash.mix(hash + 6)) < Grotto.SHARE && Grotto.hill(engine, p.x[at], p.z[at], p.pb.top)) p.niche = 1;
        }
        // It rises in a small bowl of the ground, wet and mossy all around; only where the slope is too steep for one it begins as a trickle.
        // (A block wide from the start it looked like a furrow, and three wide like a trench cut square across.)
        boolean bowl = false;
        if (pond == 0 && !p.dry && p.niche == 0) {
            pond = 8 + 3 * size;
            // (It lies above the point where the brook begins to come down, or its first step would run across it.)
            while (pond > 0 && (hub.shores.byLake(p.x[at], p.z[at]) || Reaches.fallsWithin(p, at, 1.5) || hub.shores.rim(p.x[at] + 0.6 * pond * up(p, at, true), p.z[at] + 0.6 * pond * up(p, at, false), 0.5 * pond + 1) > p.pb.top + 9)) pond = pond < 4.5 ? 0 : 0.85 * pond; // (the wet hollow around it is cut into the slope anyway)
            bowl = pond > 0;
            p.trickle = at;
        }
        if (pond == 0) return;
        if (bowl) {
            p.pool = true;
            double way = 0;
            for (int k = at; k >= 0 && way < 1.2 * pond; k--) {
                p.w[k] = pond * Math.sqrt(Math.max(0, 1 - MathUtil.sq((way - 0.6 * pond) / (0.72 * pond))));
                if (k > 0) way += Courses.half(p.x[k], p.z[k], p.x[k - 1], p.z[k - 1]);
            }
            p.minX -= pond;
            p.maxX += pond;
            p.minZ -= pond;
            p.maxZ += pond;
            return;
        }
        // (Longer than wide where the ground is level, and with an uneven shore: see poolShore.)
        p.pool = true;
        p.w[at] = flat ? pond * 0.8 : pond;
        if (at + 1 <= p.segs) p.w[at + 1] = Math.max(p.w[at + 1], pond * (flat ? 1 : 0.75));
        if (flat && at + 2 <= p.segs) p.w[at + 2] = Math.max(p.w[at + 2], pond * 0.6);
        p.minX -= pond;
        p.maxX += pond;
        p.minZ -= pond;
        p.maxZ += pond;
        p.fount = fount;
        if (!tarn && fount == null) p.eye = 1.5 + 0.3 * pond;
    }

    /** Which way a piece comes from at a point of it: one part of the direction up along it. */
    private static double up(RiverPiece p, int at, boolean x) {
        int k = Math.max(0, at - 1);
        double vx = p.x[k] - p.x[k + 1], vz = p.z[k] - p.z[k + 1];
        return (x ? vx : vz) / Math.max(1e-9, Math.hypot(vx, vz));
    }

    /** Where the water of a pond comes out of the slope behind it, or null where there is none: on its upper side, never where the brook leaves it. */
    private int[] spring(RiverPiece p, int at, double pond, double rise, long hash) {
        TerrainEngine.Column c = new TerrainEngine.Column();
        int[] found = null;
        int far = (int) Math.ceil(0.63 * pond + 0.5), cx = (int) Math.floor(p.x[at]), cz = (int) Math.floor(p.z[at]), out = Math.min(p.segs, at + 3);
        double best = p.pb.top + rise, vx = p.x[out] - p.x[at], vz = p.z[out] - p.z[at], v = Math.max(1e-9, Math.hypot(vx, vz));
        for (int q = 0; q < 4; q++) {
            int dx = q == 0 ? 1 : q == 1 ? -1 : 0, dz = q == 2 ? 1 : q == 3 ? -1 : 0;
            double high = hub.falls.groundAt(cx + dx * (far + 7), cz + dz * (far + 7), c) - 12 * Math.max(0, (dx * vx + dz * vz) / v + 0.2);
            if (high <= best || hub.falls.groundAt(cx + dx * (far + 2), cz + dz * (far + 2), c) < p.pb.top + 0.8) continue;
            if (pond < 3 && hub.falls.groundAt(cx + dx * (far + 4), cz + dz * (far + 4), c) < p.pb.top + 3) continue;
            best = high;
            long s = Hash.mix(hash + 21);
            int up = 1 + (int) (Hash.unit(s) * MathUtil.clamp(high - p.pb.top - 3.5, 0, 3));
            // (On a gentle slope the stones are low, or they stood there like a monument.)
            found = new int[]{cx + dx * far, cz + dz * far, -dx, -dz, up, pond > 3 && Hash.unit(Hash.mix(s + 1)) >= 0.55 ? 1 : 0, (int) MathUtil.clamp(high - p.pb.top - 3, -1, 1)};
        }
        return found;
    }

    /**
     * The spring that fills a pond: at the foot of the slope behind it stands a face of rock, and the water comes out of a crack
     * in it, one to three blocks over the pond. For a column that is otherwise done; what is rock or water here does not
     * depend on anything around.
     */
    void fount(int x, int z, List<RiverPiece> rivers, TerrainEngine.Column out) {
        for (RiverPiece p : rivers) {
            if (p.fount == null || Math.abs(x - p.fount[0]) > 8 || Math.abs(z - p.fount[1]) > 8) continue;
            // Blocks towards the pond, and to the side.
            int a = (x - p.fount[0]) * p.fount[2] + (z - p.fount[1]) * p.fount[3], b = Math.abs((x - p.fount[0]) * p.fount[3] - (z - p.fount[1]) * p.fount[2]);
            int level = (int) Math.floor(p.surface(0.5, 0, true) + 1e-4);
            int from = level + p.fount[4], wide = p.fount[5];
            if (a >= 1 && a <= (p.pool ? 6 : 3) && b <= wide + (p.pool ? a / 2 : a > 1 ? 1 : 0)) {
                // The pond reaches up to the foot of the rock.
                if (a == 1 && b <= wide) out.spout = -from;
                if (out.waterTop > out.height) continue;
                out.waterTop = level;
                out.height = Math.min(out.height, level - 1.5);
                out.riverWidth = 3;
                out.bank = 0;
                out.flood = out.damp = false;
                out.slide = 8;
                out.apron = 0;
            } else if (a <= 2) {
                // The rock: broken at its edges, and going over into the slope behind and beside it.
                double beside = Math.max(0, b - wide - 1), top = from + 1.3 + p.fount[6] + 1.1 * bedNoise.sample(x * 0.23 + 5.3, z * 0.23 - 8.1) - 0.85 * beside - 2.4 * Math.max(0, a) - 0.4 * Math.max(0, -a - 2);
                boolean crack = a == 0 && b <= wide;
                // (Sunk into the slope by a small spring: standing free they looked like a well.)
                if (!p.pool || p.fount[6] < 1) top = Math.min(top, from + 1.2 - 0.7 * beside);
                if (crack) top = Math.max(top, from + 1.2);
                if (out.waterTop > Math.max(out.height, top)) continue;
                boolean bare = a >= -1 && beside < 2.6 || top > out.height;
                out.height = Math.max(out.height, top);
                if (crack) out.spout = from;
                if (!bare) continue;
                out.riverWidth = 0;
                out.bank = a >= -1 && beside < 2 ? Surface.ROCKS : Surface.CRAG;
                out.flood = out.damp = false;
            }
        }
    }

    /**
     * Where a river has cut through a narrow ridge the ridge may still stand over it as a natural bridge or a short cave
     * (see {@link Reaches#under}): the stretch with the land high over the water, low before and behind it. In three of four such places,
     * the others are open gaps.
     */
    double[] arch(RiverPiece p, long hash) {
        if (p.stepAt == null) return null;
        TerrainEngine.Column c = new TerrainEngine.Column();
        double[] great = greatArch(p, hash, c);
        if (great != null) return great;
        if (Hash.unit(Hash.mix(hash + 31)) > 0.75) return null;
        double from = -1, high = 0, all = p.way[p.segs];
        for (double l = 6; l < all - 6; l += 4) {
            double tg = p.tg(l);
            int k = Math.min(p.segs - 1, (int) (tg * p.segs));
            double t = tg * p.segs - k, w = MathUtil.lerp(t, p.w[k], p.w[k + 1]);
            double over = w < 2.2 || w > 9 ? 0 : hub.falls.groundAt(MathUtil.lerp(t, p.x[k], p.x[k + 1]), MathUtil.lerp(t, p.z[k], p.z[k + 1]), c) - p.surface(tg, 0, true);
            if (over >= ROOF && l > 14) {
                if (from < 0) from = l;
                high = Math.max(high, over);
            } else if (from >= 0) {
                if (l - from >= 12 && l - from <= 76 && l < all - 14 && high > ROOF + 1.5 && glides(p, from - 8, l + 4)) {
                    int k0 = 0, k1 = p.segs;
                    while (p.way[k0 + 1] < from - 1) k0++;
                    while (p.way[k1 - 1] > l - 3) k1--;
                    return new double[]{k0, k1, high};
                }
                from = -1;
                high = 0;
            } else if (l <= 14 && over >= ROOF) return null; // it begins in the piece before
        }
        return null;
    }

    /**
     * A tunnel under a gentle mountain ({@link Downs}) that stands right across the river and is too high for a valley with even
     * sides (Pont d'Arc is a short one): the mountain is whole, and the river goes through a ring in the rock at its foot. Four numbers
     * instead of three.
     */
    private double[] greatArch(RiverPiece p, long hash, TerrainEngine.Column c) {
        double all = p.way[p.segs], best = 0, at = 0, thick = 0, much = 0.85 + 0.3 * Hash.unit(Hash.mix(hash + 34));
        for (double l = 48; l <= all - 48; l += 6) {
            double tg = p.tg(l);
            int k = Math.min(p.segs - 1, (int) (tg * p.segs));
            double t = tg * p.segs - k, w = MathUtil.lerp(t, p.w[k], p.w[k + 1]);
            if (w < 4 || w > 18) continue;
            double x = MathUtil.lerp(t, p.x[k], p.x[k + 1]), z = MathUtil.lerp(t, p.z[k], p.z[k + 1]), vx = p.x[k + 1] - p.x[k], vz = p.z[k + 1] - p.z[k], len = Math.max(1e-6, Math.hypot(vx, vz)), off = 0.5 * w + 34;
            // (Only in one small window of every square of the world: three of them stood in a row on one river.)
            int i = (int) Math.floor(x / ARCHES), j = (int) Math.floor(z / ARCHES);
            long own = Hash.cell(Hash.derive(hub.seed, 71), i, j);
            boolean outside = Math.abs(x - (i + 0.2 + 0.6 * Hash.unit(own)) * ARCHES) > 170 || Math.abs(z - (j + 0.2 + 0.6 * Hash.unit(Hash.mix(own))) * ARCHES) > 170;
            hub.falls.groundAt(x, z, c);
            double here = c.down;
            if (here < 75) continue;
            // (The higher the mountain, the longer: over a short one a high mountain would fall to the river like a wall.)
            double reach = Math.min(MathUtil.clamp(much * here, 56, 160), 2 * Math.min(l, all - l) - 30);
            if (reach + 0.3 * here <= best) continue;
            hub.falls.groundAt(x - vz / len * off, z + vx / len * off, c);
            double left = c.down;
            hub.falls.groundAt(x + vz / len * off, z - vx / len * off, c);
            double right = c.down, most = Math.max(here, Math.max(left, right));
            for (int q = -1; q <= 1; q += 2) {
                hub.falls.groundAt(x - q * vz / len * 110, z + q * vx / len * 110, c);
                most = Math.max(most, c.down);
            }
            // How steep the sides of an open valley would be: steep ones mostly get a tunnel, gentle ones none, and now and then a steep side stays.
            double steep = 1.5 * most / Math.min(250, p.reach);
            if (steep < STEEP || outside && Hash.unit(Hash.mix(hash + 35)) > MathUtil.smoothstep(1.3, 2.7, steep / STEEP)) continue;
            if (Math.min(left, right) < 60 || !glides(p, l - reach / 2 - 8, l + reach / 2 + 8)) continue;
            best = reach + 0.3 * here;
            thick = reach;
            at = l;
        }
        if (best == 0) return null;
        int k0 = 0, k1 = p.segs;
        while (p.way[k0 + 1] < at - thick / 2) k0++;
        while (p.way[k1 - 1] > at + thick / 2) k1--;
        // (A river, not its source: before the mouth there has to be water.)
        return p.way[k1] - p.way[k0] > thick + 40 || Math.min(p.w[k0], p.w[k1]) < 3 ? null : new double[]{k0, k1, best, 1};
    }

    /** Whether the water comes down block by block at most between these places on the river, without a fall. */
    private static boolean glides(RiverPiece p, double from, double to) {
        for (int i = 1; i < p.stepAt.length; i++) if (p.stepAt[i] > from && p.stepAt[i - 1] < to && p.stepAt[i] - p.stepAt[i - 1] < 2.5) return false;
        return true;
    }

    /** A side of a valley that goes up so fast (blocks up for one sideways) is too steep to stay open. */
    private static final double STEEP = 0.62;

    /** In every square this wide there is room for one great arch. */
    private static final double ARCHES = 520;

    /** How high the land has to stand over a river to bridge it. */
    private static final double ROOF = 11.5;
}
