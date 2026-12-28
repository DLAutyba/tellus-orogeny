package dev.tellus.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Gorges without a river, cut from the edge of a plateau back into it by water that runs no more: it sank into the rock,
 * another river took it away, or it only comes after rain. One is there only if
 * <ul><li>a plateau falls by some two dozen blocks or more within a few hundred, so that there was something to cut into,
 * <li>no river, brook or lake is near it (where one runs through the plateau, that has its own canyon, see
 * {@link RiverLevels#canyon}); only at the mouth a river may pass, below its floor,
 * <li>it is deep and long enough to be more than a notch.</ul>
 * Its floor only ever falls, from a gully on the plateau down to the land before it. In dry country half of them are slits
 * a few blocks wide.
 */
final class Gorges {
    /** One place for a gorge in so many blocks each way; most of them do not suit. */
    private static final int CELL = 950;
    /** So far from its line a gorge can reach. */
    private static final int REACH = 75;
    /** Blocks between the points of its line. */
    private static final double STEP = 8;
    private static final Gorge NONE = new Gorge(new double[0], new double[0], new double[0], new double[0], false, 0, 0, 0, 0);

    /** Its line from the head to the mouth, the floor and half its width at every point, and the box it lies in. */
    record Gorge(double[] x, double[] z, double[] floor, double[] half, boolean slit, int x0, int z0, int x1, int z1) {}

    private final TerrainEngine engine;
    private final long seed;
    private final Noise bends;
    private final ConcurrentHashMap<Long, Gorge> known = new ConcurrentHashMap<>();

    Gorges(long seed, TerrainEngine engine) {
        this.seed = Hash.derive(seed, 0x60);
        this.engine = engine;
        this.bends = new Noise(Hash.derive(seed, 0x61));
    }

    void release() {
        known.clear();
    }

    /** All that reach into a box of blocks; null if there are none. */
    List<Gorge> near(int x0, int z0, int x1, int z1) {
        if (engine.settings().country().canyons() <= 0) return null;
        List<Gorge> l = null;
        for (int i = Math.floorDiv(x0, CELL) - 1; i <= Math.floorDiv(x1, CELL) + 1; i++) {
            for (int j = Math.floorDiv(z0, CELL) - 1; j <= Math.floorDiv(z1, CELL) + 1; j++) {
                Gorge g = at(i, j);
                if (g == NONE || g.x1 < x0 || g.x0 > x1 || g.z1 < z0 || g.z0 > z1) continue;
                if (l == null) l = new ArrayList<>(2);
                l.add(g);
            }
        }
        return l;
    }

    private Gorge at(int i, int j) {
        long key = (long) i << 32 | j & 0xffffffffL;
        Gorge g = known.get(key);
        if (g != null) return g;
        if (known.size() > 4096) known.clear();
        g = make(i, j);
        known.put(key, g); // the same whoever makes it
        return g;
    }

    private Gorge make(int i, int j) {
        long h = Hash.cell(seed, i, j);
        double often = engine.settings().country().canyons();
        double sx = (i + 0.2 + 0.6 * Hash.unit(h)) * CELL, sz = (j + 0.2 + 0.6 * Hash.unit(Hash.mix(h + 1))) * CELL;
        TerrainEngine.Column c = new TerrainEngine.Column();
        double top = land(sx, sz, c);
        if (c.plateau < 0.5 || top < EngineSettings.SEA_LEVEL + 30) return NONE;
        engine.climate().sample(sx, sz, c);
        boolean dry = c.humidity < 0.4;
        if (Hash.unit(Hash.mix(h + 2)) > (dry ? 0.8 : 0.45) * often) return NONE;
        // The way down from here: the direction in which the land falls soonest.
        double dirX = 0, dirZ = 0, out = 0, best = 0;
        for (int q = 0; q < 16; q++) {
            double vx = StrictMath.cos(q * Math.PI / 8), vz = StrictMath.sin(q * Math.PI / 8);
            for (int d = 60; d <= 420; d += 60) {
                double drop = top - land(sx + vx * d, sz + vz * d, c);
                if (drop < 24 || drop / (d + 120) <= best) continue;
                best = drop / (d + 120);
                dirX = vx;
                dirZ = vz;
                out = d;
            }
        }
        if (best == 0) return NONE;
        boolean slit = dry && Hash.unit(Hash.mix(h + 3)) < 0.5;
        double back = slit ? 40 + 120 * Hash.unit(Hash.mix(h + 4)) : 90 + 230 * Hash.unit(Hash.mix(h + 4)), length = back + out + 30;
        int n = (int) (length / STEP) + 1;
        double[] x = new double[n], z = new double[n], ground = new double[n], floor = new double[n], half = new double[n];
        double sway = (slit ? 9 : 20) + 14 * Hash.unit(Hash.mix(h + 5));
        for (int k = 0; k < n; k++) {
            double t = k * STEP - back, off = sway * (bends.sample(sx / 50 + t / (slit ? 62 : 85), h % 1000 + 0.5) + 0.8 * bends.sample(sz / 50 + t / (slit ? 150 : 210), h % 1000 + 40.5));
            x[k] = sx + dirX * t - dirZ * off;
            z[k] = sz + dirZ * t + dirX * off;
            ground[k] = land(x[k], z[k], c);
        }
        // The floor begins at the land before the plateau and rises from there, slower than the plateau, up to its head.
        double most = (slit ? 14 + 20 * Hash.unit(Hash.mix(h + 6)) : 20 + 24 * Hash.unit(Hash.mix(h + 6))) * Math.min(1.3, 0.5 + 0.5 * often), rate = 0.035 + 0.05 * Hash.unit(Hash.mix(h + 7)), deepest = 0;
        double wide = slit ? 1.4 + 1.2 * Hash.unit(Hash.mix(h + 8)) : 2.5 + 4 * Hash.unit(Hash.mix(h + 8));
        int deep = 0;
        for (int k = n - 1; k >= 0; k--) {
            double head = MathUtil.smoothstep(0, 60, k * STEP), mouth = MathUtil.smoothstep(70, 0, (n - 1 - k) * STEP);
            double low = k == n - 1 ? ground[k] : Math.max(floor[k + 1] + rate * STEP, ground[k] - most);
            floor[k] = k == n - 1 ? low : Math.max(floor[k + 1], MathUtil.lerp(head, ground[k] + 1, Math.min(low, ground[k] + 1)));
            half[k] = wide * (0.35 + 0.65 * head) * (1 + mouth) * (1 + 0.3 * bends.sample(x[k] / 40, z[k] / 40));
            if (floor[k] > ground[k] + 4) return NONE; // (a hollow lies on the way: it would begin in the air)
            deepest = Math.max(deepest, ground[k] - floor[k]);
            if (ground[k] - floor[k] > 8) deep++;
        }
        // (Between its ends it is a gorge all along: one that crossed a valley was two of them, one on each side.)
        int from = 0, to = n - 1;
        while (from < n && ground[from] - floor[from] < 8) from++;
        while (to > from && ground[to] - floor[to] < 8) to--;
        for (int k = from; k <= to; k++) if (ground[k] - floor[k] < 5) return NONE;
        if (deepest < (slit ? 11 : 15) || deep * STEP < 70) return NONE;
        if (floor[0] - floor[n - 1] > 0.42 * length) return NONE; // (down the side of a mountain: a gully, no gorge)
        double x0 = 1e18, z0 = 1e18, x1 = -1e18, z1 = -1e18;
        for (int k = 0; k < n; k++) {
            x0 = Math.min(x0, x[k]);
            x1 = Math.max(x1, x[k]);
            z0 = Math.min(z0, z[k]);
            z1 = Math.max(z1, z[k]);
        }
        Gorge g = new Gorge(x, z, floor, half, slit, (int) x0 - REACH, (int) z0 - REACH, (int) x1 + REACH, (int) z1 + REACH);
        return watered(g) ? NONE : g;
    }

    /**
     * The side of a gorge or canyon near its rim, where it stands {@code wall} high over the floor {@code low} and the land {@code land}: short
     * gullies run back into the land, and the edge itself has crumbled. (It ended like a board cut with a saw.) {@code much}: how big they are.
     */
    static double rim(Noise n, double x, double z, double wall, double land, double low, double much) {
        double deep = land - low, over = wall - land;
        if (deep < 10 || over > 40) return wall;
        double near = over > 0 ? 1 - over / 40 : MathUtil.smoothstep(0.1, 0.7, (wall - low) / deep);
        double line = Math.abs(n.sample(x / 62 + 40.7, z / 62 - 19.2) + 0.12 * n.sample(x / 13 - 6.1, z / 13 + 2.8));
        double gully = Math.min(17, 0.42 * deep) * MathUtil.smoothstep(0.16, 0.01, line) * MathUtil.smoothstep(-0.25, 0.1, n.sample(x / 170 - 8.8, z / 170 + 55.1));
        double crumbled = 4.2 * Math.max(0, n.sample(x / 12 + 17.3, z / 12 + 81.4) + 0.3 * n.sample(x / 5.3 - 3.7, z / 5.3 + 9.9) + 0.1) * (over > 0 ? Math.max(0, 1 - over / 16) : 1);
        double cut = much * near * gully + near * crumbled;
        // (Only where there is something to cut: a side just as high as the land drew a line around the whole canyon.)
        return over <= 0 ? wall - cut : MathUtil.lerp(MathUtil.smoothstep(0, 2.5, cut), wall, land - cut);
    }

    /** Fallen rock that leans on the foot of a wall, {@code back} blocks from it (below 0: out on the floor) and {@code room} from the middle or the water: here a cone, there none. */
    static double cone(Noise n, double x, double z, double back, double room) {
        double high = 15 * MathUtil.smoothstep(0.02, 0.5, n.sample(x / 34 + 60.4, z / 34 - 12.9));
        return high <= 0 ? 0 : Math.max(0, high + 0.75 * Math.min(back, 5) + 0.8 * n.sample(x / 6.0, z / 6.0 + 7.7)) * MathUtil.smoothstep(1, 7, room);
    }

    private double land(double x, double z, TerrainEngine.Column c) {
        engine.sampleBase((int) Math.round(x), (int) Math.round(z), c);
        return c.height;
    }

    /** Whether water runs or stands where a gorge would be. (A river before its mouth, lower than its floor, is welcome.) */
    private boolean watered(Gorge g) {
        Hydrology water = engine.hydrology();
        if (water.shores.lakesNear(g.x0, g.z0, g.x1, g.z1).length > 0) return true;
        for (int i = Math.floorDiv(g.x0, RiverNodes.G); i <= Math.floorDiv(g.x1, RiverNodes.G) + 1; i++) {
            for (int j = Math.floorDiv(g.z0, RiverNodes.G); j <= Math.floorDiv(g.z1, RiverNodes.G) + 1; j++) {
                long n = RiverNodes.id(i, j);
                if (water.drainage.ocean(n) || water.drainage.wetLakeAt(n) != null) return true;
            }
        }
        boolean[] wet = {false};
        water.forEachRiver(g.x0, g.z0, g.x1, g.z1, p -> {
            for (int s = 0; s <= p.segs && !wet[0]; s++) {
                for (int k = 0; k < g.x.length; k++) {
                    double d = Math.hypot(p.x[s] - g.x[k], p.z[s] - g.z[k]) - p.w[s] / 2;
                    if (d > REACH) continue;
                    if (k < 0.8 * g.x.length || d < 26 || p.surface((double) s / p.segs, 0, true) > g.floor[k] - 1) {
                        wet[0] = true;
                        break;
                    }
                }
            }
        });
        return wet[0];
    }

    /** The ground at (x, z) with the gorges in it that reach there. */
    double cut(int x, int z, double land, List<Gorge> near, TerrainEngine.Column out) {
        double ground = land;
        for (Gorge g : near) {
            if (x < g.x0 || x > g.x1 || z < g.z0 || z > g.z1) continue;
            double rough = bends.sample(x / 17.0 + 3.3, z / 17.0 - 8.1), fine = bends.sample(x / 7.0 - 21.7, z / 7.0 + 14.9), fold = Strata.fold(x, z), crack = 3.2 * MathUtil.smoothstep(0.13, 0.03, Math.abs(bends.sample(x / 15.0 + 31.1, z / 15.0 + 2.6)));
            // (The lowest that any part of the line gives: the nearest part alone changes in a jump inside of a bend.)
            for (int k = 0; k + 1 < g.x.length; k++) {
                double vx = g.x[k + 1] - g.x[k], vz = g.z[k + 1] - g.z[k], dx = x - g.x[k], dz = z - g.z[k];
                double t = MathUtil.clamp((dx * vx + dz * vz) / (vx * vx + vz * vz), 0, 1);
                double d = (dx - t * vx) * (dx - t * vx) + (dz - t * vz) * (dz - t * vz), low = MathUtil.lerp(t, g.floor[k], g.floor[k + 1]) + 0.7 * fine;
                if (d > REACH * REACH || low >= land) continue;
                double gap = Math.sqrt(d) - MathUtil.lerp(t, g.half[k], g.half[k + 1]) - (g.slit ? 0.9 * rough + 0.5 * fine : 3.2 * rough + 1.1 * fine + crack), wall = low, fallen = 0;
                if (gap < 70) out.canyon = true;
                // (A slit goes up in smooth waves, a little wider above; a gorge like the side of a canyon, with fallen rock at its foot.)
                if (gap > 0 && g.slit) wall = low + 5.5 * gap + 2.5 * gap * rough;
                else if (gap > 0 && low + 0.5 * gap > land + 40) continue;
                else if (!g.slit) {
                    fallen = low + cone(bends, x, z, gap, Math.sqrt(d) - 1);
                    wall = Math.max(fallen, low + Strata.terraces(low + fold, gap / 0.62));
                }
                // (In its last blocks from the edge of what is looked at it has long reached the plateau.)
                wall = rim(bends, x, z, wall + 0.05 * Math.max(0, gap - 45) * (gap - 45), land, low, g.slit ? 0.4 : 1);
                if (wall < ground) {
                    ground = wall;
                    out.scree = fallen > low + 0.6 && wall < fallen + 0.5;
                }
            }
        }
        return ground;
    }
}
