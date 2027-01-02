package dev.tellus.engine;

import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Small lakes in the hollows between the spurs of {@link Peaks}, where a glacier once began: a level floor, steep behind,
 * with a low bar of rubble before it that holds the water. Each is known from its own surroundings alone; none lies where a
 * river runs or another lake is.
 */
final class Tarns {
    private static final int KEPT = 1024;
    /** Shares of the hollow: the water, the level ground around it, and the whole of it. */
    private static final double WATER = 0.44, FLOOR = 0.6, EDGE = 0.8;
    /** On a mere slope there is no hollow: its lake would be a balcony. */
    private static final double STEEP = 58;
    /** How high the land behind it stands over it at least: in a meadow it was a ring of stones. */
    private static final double WALL = 38;
    /** Where the land below the lake is looked at, in sizes of the hollow. */
    private static final double OUTSIDE = 1.7;

    /** Middle and size of the hollow with its walls; level: the top block of the water; none where there is no lake. */
    private record Tarn(long own, double x, double z, double size, int level, boolean none) {}

    private final TerrainEngine engine;
    private final Noise shape;
    private final AtomicReferenceArray<Tarn> tarns = new AtomicReferenceArray<>(KEPT);

    Tarns(long seed, TerrainEngine engine) {
        this.engine = engine;
        this.shape = new Noise(seed);
    }

    void release() {
        for (int k = 0; k < KEPT; k++) tarns.set(k, null);
    }

    private Tarn of(Peaks.Bowl b) {
        int slot = (int) (b.own() & KEPT - 1);
        Tarn t = tarns.get(slot);
        if (t == null || t.own != b.own()) tarns.set(slot, t = find(b));
        return t;
    }

    /** The best place of this ground, if it will hold a lake: level, with a wall behind it. */
    private Tarn find(Peaks.Bowl b) {
        double size = b.size() * (0.44 + 0.2 * Hash.unit(Hash.mix(b.own() + 4))), away = b.size() - size, most = -STEEP;
        Tarn best = new Tarn(b.own(), b.x(), b.z(), size, 0, true);
        TerrainEngine.Column c = new TerrainEngine.Column();
        c.tarnless = true;
        for (int k = 0; k < 13; k++) {
            double a = k * Math.PI / 4 + (k > 8 ? k * Math.PI / 4 : 0), d = k == 0 ? 0 : k > 8 ? 0.5 * away : away, x = b.x() + d * Math.cos(a), z = b.z() + d * Math.sin(a);
            double low = 9999, high = -9999, rim = 9999, out = 9999, wall = -9999;
            boolean fit = true;
            for (int ring = 0; ring < 4 && fit; ring++) {
                int n = ring == 0 ? 1 : ring == 1 ? 8 : 12;
                for (int q = 0; q < n && fit; q++) {
                    double t = 2 * Math.PI * q / n, r = size * (ring == 0 ? 0 : ring == 1 ? FLOOR : ring == 2 ? 1 : OUTSIDE);
                    engine.sampleFar((int) Math.floor(x + r * Math.cos(t)), (int) Math.floor(z + r * Math.sin(t)), c);
                    if (c.waterTop > c.height || c.beside < 20 || c.riverWidth > 0 || c.volcano.part > 0) fit = false;
                    if (ring == 0 && (c.macro.v[Macro.ICE] < 0.35 || c.height < 130)) fit = false;
                    if (ring < 2) {
                        low = Math.min(low, c.height);
                        high = Math.max(high, c.height);
                        if (high - low >= STEEP) fit = false;
                    } else if (ring == 2) rim = Math.min(rim, c.height);
                    else {
                        out = Math.min(out, c.height);
                        wall = Math.max(wall, c.height);
                    }
                }
            }
            // (Dug into the land, not heaped up on it: higher than the land before it, its bank was a ring wall in the meadow.)
            int level = (int) Math.floor(Math.min(low + 0.12 * (high - low) - 1, rim + 1));
            // (Not on the shoulder of a mountain, where the land breaks off right behind its bar: it looked like a shelf over a pit.)
            if (!fit || low - level > 14 || out < level - 30 || wall < level + WALL) continue;
            double good = Math.min(wall - level, 90) - (high - low);
            if (good <= most) continue;
            most = good;
            best = new Tarn(b.own(), x, z, size, level, false);
        }
        return best;
    }

    /** The ground at a dry column with a lake of the hollow b in it; sets {@code out.tarn} to the top block of its water. */
    double at(int x, int z, double ground, Peaks.Bowl b, TerrainEngine.Column out) {
        Tarn t = of(b);
        if (t.none) return ground;
        double dx = x - t.x, dz = z - t.z, r = Math.sqrt(dx * dx + dz * dz) / t.size;
        // (Bays and points.)
        r *= 1 + 0.26 * shape.sample(x / 41.0 + 3.7, z / 41.0) + 0.1 * shape.sample(x / 13.0, z / 13.0 - 6.1);
        if (r >= 1) return ground;
        double top = t.level + 1;
        if (r < WATER) {
            out.tarn = t.level;
            double in = 1 - r / WATER;
            return top - 0.6 - (3 + 6 * Hash.unit(Hash.mix(b.own() + 2))) * Math.min(1, 1.9 * in);
        }
        // Pebbles by the water, then up to the foot of the walls; and nowhere lower than the water.
        double away = (r - WATER) * t.size;
        out.shore = away < 2.5 + 2 * shape.sample(x / 17.0, z / 17.0 + 9.9);
        // (Arms of rock on both sides and behind; before it only a low bar.)
        double d = Math.sqrt(dx * dx + dz * dz), front = d < 1 ? 0 : (dx * b.ux() + dz * b.uz()) / d;
        double arm = MathUtil.lerp(MathUtil.smoothstep(0.35, 0.8, front + 0.2 * shape.sample(x / 23.0 - 5.2, z / 23.0)), 11 + 8 * Hash.unit(Hash.mix(b.own() + 3)) + 5 * shape.sample(x / 19.0, z / 19.0 + 2.8), 2.5);
        // (They are what stood there already; where the land is low there is a bank, no wall.)
        arm = MathUtil.smoothstep(0.54, 0.76, r) * Math.min(arm, Math.max(1.5, ground - top));
        double floor = Math.max(Math.min(ground, top + 0.3 + 0.1 * away + 0.025 * away * away), top + 0.3 + arm);
        // (By the true distance too: the ground that was looked at ends there.)
        return MathUtil.lerp(Math.max(MathUtil.smoothstep(EDGE, 1, r), MathUtil.smoothstep(0.84, 0.99, d / t.size)), floor, ground);
    }
}
