package dev.tellus.engine;

import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Volcanoes: mountains that stand alone, each around a crater of its own. Where a plate of the ocean
 * dives under another one they stand in a row behind the edge (Andes, Japan); some grow where a
 * continent is torn apart (East Africa), a few far from any edge (Hawaii). First comes what suits
 * the place, then chance: most are steep cones; broad low shields belong to rifts and to the open
 * sea; now and then a top has fallen in and left a wide hollow behind (Crater Lake).
 *
 * <p>In every square of the world there is room for one. Whether it stands there, and how it looks,
 * depends on the seed and the square alone.
 */
final class Volcanoes {
    /** Stands for this in what a thread remembers: a reference to the owner itself would keep a closed world in memory. */
    final Object mark = new Object();

    private static final int CELL = 2600;
    /** Kept: any 64 x 64 squares side by side. */
    private static final int WINDOW = 6, SLOTS = 1 << 2 * WINDOW;
    private static final int STEEP = 0, BROAD = 1, HOLLOW = 2;
    /** Craters smaller than this are too small for a lake: the rivers know nothing of them. */
    private static final double SMALL = 100;

    /** Height of the range at a place, without volcanoes. */
    interface Land {
        double at(double x, double z);
    }

    /** foot and rim: distances from the middle; gap: the direction in which the crater is open; age: 0 smooth and bare, 1 old, grown over, cut by gullies. */
    record Volcano(int i, int j, int kind, double x, double z, double foot, double height, double rim, double deep, double gap, double age, boolean lava) {
        /** The lava has grown cold: a level black floor with a few glowing cracks. */
        boolean asleep() {
            return kind != HOLLOW && !lava && age < 0.52;
        }

        /** For long nothing has happened, but in the crater there is only ash so far. The older ones are green. */
        boolean quiet() {
            return kind != HOLLOW && !lava && age >= 0.52 && age < 0.74;
        }
    }

    private record Cell(int i, int j, Volcano volcano) {}

    /** What there is of a volcano at one place. Reused by one thread, never shared. */
    static final class State {
        /** 1 where all the ground is the volcano's, 0 beyond its foot. */
        double part;
        /** What it adds to the height of the land, in blocks. */
        double lift;
        /** How far up its side: 0 at the foot, 1 in the middle. */
        double up;
        /** Distance from the middle in widths of the crater. */
        double inside;
        Volcano volcano;

        /** In a crater with lava: too hot for snow and trees. */
        boolean hot() {
            return volcano != null && (volcano.lava() || volcano.asleep()) && inside < 1.05;
        }

        /** In a crater where nothing grows. */
        boolean bare() {
            return hot() || volcano != null && volcano.quiet() && inside < 1.05;
        }

        private final Volcano[] near = new Volcano[9];
        private int count, ci, cj;
        private Object owner;
    }

    private final long seed;
    private final Plates plates;
    private final Land land;
    private final Noise shape;
    private final AtomicReferenceArray<Cell> cells = new AtomicReferenceArray<>(SLOTS);

    void release() {
        for (int i = 0; i < SLOTS; i++) cells.set(i, null);
    }

    Volcanoes(long seed, Plates plates, Land land) {
        this.seed = seed;
        this.plates = plates;
        this.land = land;
        this.shape = new Noise(Hash.derive(seed, 1));
    }

    /** craters: with the small ones too. */
    void at(double x, double z, boolean craters, State st) {
        int ci = (int) Math.floor(x / CELL), cj = (int) Math.floor(z / CELL);
        if (st.owner != mark || st.ci != ci || st.cj != cj) gather(ci, cj, st);
        st.part = st.lift = st.up = 0;
        st.volcano = null;
        for (int k = 0; k < st.count; k++) {
            Volcano v = st.near[k];
            double dx = x - v.x, dz = z - v.z, d = Math.sqrt(dx * dx + dz * dz);
            if (d >= 1.3 * v.foot) continue;
            // (Nothing in nature is a circle.)
            double r = d * (1 + 0.17 * shape.sample(x / 540, z / 540) + 0.06 * shape.sample(x / 170 + 8.1, z / 170));
            double q = r / v.foot;
            if (q >= 1) continue;
            double steep = v.kind == BROAD ? 1.3 : 1.9, up = Math.pow(1 - q, steep), lift = v.height * up, c = r / v.rim;
            if (c < 2.4 && (craters || v.rim >= SMALL)) {
                // The rim goes up and down, and on one side it is low: there the crater is open.
                double top = v.height * Math.pow(1 - v.rim / v.foot, steep);
                double low = v.deep * (0.7 * MathUtil.smoothstep(0.5, 0.98, (dx * Math.cos(v.gap) + dz * Math.sin(v.gap)) / (d + 1)) + 0.1 + 0.2 * shape.sample(x / 60 - 4.7, z / 60));
                if (c < 1) lift = top - v.deep + v.deep * c * c * c - low * c * c * c * c;
                else lift -= low * (1 - MathUtil.smoothstep(1, 2.4, c));
            } else if (c < 1) {
                lift = v.height * Math.pow(1 - v.rim / v.foot, steep);
            }
            st.part = Math.max(st.part, MathUtil.smoothstep(1, v.kind == BROAD ? 0.72 : 0.55, q));
            if (st.volcano != null && lift <= st.lift) continue;
            st.lift = lift;
            st.up = up;
            st.inside = c;
            st.volcano = v;
        }
    }

    private void gather(int ci, int cj, State st) {
        st.owner = mark;
        st.ci = ci;
        st.cj = cj;
        st.count = 0;
        for (int i = ci - 1; i <= ci + 1; i++) {
            for (int j = cj - 1; j <= cj + 1; j++) {
                Volcano v = volcano(i, j);
                if (v != null) st.near[st.count++] = v;
            }
        }
    }

    /** The volcano of a square, or null. */
    Volcano volcano(int i, int j) {
        int mask = (1 << WINDOW) - 1, slot = (i & mask) << WINDOW | j & mask;
        Cell c = cells.get(slot);
        if (c == null || c.i != i || c.j != j) cells.set(slot, c = new Cell(i, j, grow(i, j)));
        return c.volcano;
    }

    private Volcano grow(int i, int j) {
        long h = Hash.cell(seed, i, j);
        double x = (i + 0.3 + 0.4 * Hash.unit(h)) * CELL, z = (j + 0.3 + 0.4 * Hash.unit(Hash.mix(h + 1))) * CELL;
        Plates.Sample p = new Plates.Sample();
        plates.sample(x, z, p);
        double torn = p.continent > 0 ? p.rift : 0, chance = 0.9 * p.arc + 0.8 * torn + 0.007;
        if (Hash.unit(Hash.mix(h + 2)) >= chance) return null;
        double u = Hash.unit(Hash.mix(h + 3)), size = Hash.unit(Hash.mix(h + 4)), age = Hash.unit(Hash.mix(h + 5));
        // (Rows behind an edge are mostly steep cones, the lonely ones mostly shields.)
        double range = land.at(x, z);
        int kind = range > 110 ? STEEP : u < 0.14 ? HOLLOW : u < (p.arc > 0.2 ? 0.24 : 0.6) ? BROAD : STEEP;
        double foot = kind == BROAD ? 800 + 320 * size : kind == HOLLOW ? 680 + 300 * size : 500 + 330 * size;
        double height = foot * (kind == BROAD ? 0.12 : 0.35 + 0.05 * Hash.unit(Hash.mix(h + 6)));
        // On a range it stands above the peaks around it. (The highest leave no room for one under the sky.)
        height = Math.max(height, TerrainEngine.UNDER * range + 90);
        if (height + (1 - TerrainEngine.UNDER) * range > 500) return null;
        foot = Math.max(foot, 2.6 * height);
        double rim = kind == HOLLOW ? foot * (0.2 + 0.07 * age) : kind == BROAD ? 45 + 40 * size : 24 + 20 * size;
        double deep = kind == HOLLOW ? 0.3 * height : kind == BROAD ? 12 + 8 * size : 13 + 10 * size;
        return new Volcano(i, j, kind, x, z, foot, height, rim, deep, 2 * Math.PI * Hash.unit(Hash.mix(h + 7)), age, kind != HOLLOW && age < 0.25);
    }
}
