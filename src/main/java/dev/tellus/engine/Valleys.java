package dev.tellus.engine;

import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Valleys cut into the sides of mountains, and with them the spurs, which are simply the land that
 * is left between two valleys. Water runs from many places on the slope, each time to the lowest
 * place next to it, so the lines it follows join on the way down like the twigs of a tree. A valley
 * is cut along every line. Then the same again, smaller, on the ground shaped this way: gullies run
 * down the sides of the spurs. Everything is known from the near surroundings alone.
 *
 * <p>That such a tree can be grown from scattered places, each joined to its lowest neighbour, and
 * refined size by size, was shown in "Dendry: A Procedural Model for Dendritic Patterns" by
 * Gaillard, Benes, Guerin, Galin, Rohmer and Cani (I3D 2019). The code here is our own.
 */
final class Valleys {
    /** Stands for this in what a thread remembers: a reference to the owner itself would keep a closed world in memory. */
    final Object mark = new Object();

    /** Distance between valleys of each size, in blocks. */
    private static final double[] SPACING = {560, 240, 104, 46};
    /** How far down from the crest (0 on it, 1 at the foot) valleys of a size have their full depth. */
    private static final double[] BEGIN = {0.34, 0.17, 0.09, 0.05};
    static final int SIZES = SPACING.length;
    /** So many of the biggest sizes belong to the land the rivers see and run down; the others stand on it like hills. */
    static final int BIG = 2;
    /** Depth of a valley for its spacing on a slope of 1. */
    private static final double DEPTH = 0.56;
    /** How far from its line a valley reaches, in spacings. */
    private static final double REACH = 0.72;
    /** Where valleys meet they are a little deeper than one alone: up to this many times. */
    static final double MOST = 1.15;
    static final double OUT = 0.35;
    /** How much deeper than the valley below it the hollow is that a glacier left at the head of a side valley. */
    private static final double BOWL = 0.42;
    /** On slopes gentler than this nothing is cut. */
    static final double LEAST = 0.03;
    /** Kept for each size: any 128 x 128 cells side by side. */
    private static final int WINDOW = 7, SLOTS = SIZES << 2 * WINDOW;

    /**
     * The mountains before any valley: height, steepness, distance from the crest, and how much ice
     * lay on them. alone: the places asked for lie far apart.
     */
    interface Range {
        void at(double x, double z, boolean alone, State st);
    }

    /** Scratch of one thread. */
    static final class State {
        double height, steep, crest, ice;
        /** After {@link #cut}: 1 on the floor of a valley that a glacier has widened, 0 on its sides and everywhere else. */
        double floor;
        /** After {@link #cut}: how much of the biggest valley there is, see {@link #share}. */
        double deep;
        final Macro.Sample macro;
        final Plates.Sample plates = new Plates.Sample();
        final Volcanoes.State volcano = new Volcanoes.State();
        final double[] edge = new double[1];
        // The valleys that can reach into the cell looked at last, for each size: columns come in runs.
        private final Line[][] near = new Line[SIZES][25];
        private final int[] count = new int[SIZES], ni = new int[SIZES], nj = new int[SIZES];
        private Object owner;
        /** For the places that have to be worked out on the way, so that they leave the above alone. */
        private State inner;

        /** For the thread that works with this column of big shapes. */
        State(Macro.Sample column) {
            this.macro = new Macro.Sample(column);
        }

        private State inner() {
            if (inner == null) inner = new State(macro);
            return inner;
        }
    }

    /** A place water starts from. */
    private record Place(int size, int i, int j, double x, double z, double height) {}

    /** The way of the water from one place to the next, and how deep the valley is at both ends (0..1). */
    private record Line(int size, int i, int j, double x, double z, double dx, double dz, double len2, double from, double to, double bowl) {}

    private final long seed;
    private final Range range;
    private final Noise bends;
    private final AtomicReferenceArray<Place> places = new AtomicReferenceArray<>(SLOTS);
    private final AtomicReferenceArray<Line> lines = new AtomicReferenceArray<>(SLOTS);

    void release() {
        for (int i = 0; i < SLOTS; i++) {
            places.set(i, null);
            lines.set(i, null);
        }
    }

    Valleys(long seed, Range range) {
        this.seed = seed;
        this.range = range;
        this.bends = new Noise(Hash.derive(seed, 1));
    }

    /** Full depth of the valleys of a size, in blocks. */
    static double depth(int size, double steep) {
        return steep <= LEAST ? 0 : DEPTH * SPACING[size] * (steep - LEAST);
    }

    /**
     * What valleys of the sizes {@code from} to {@code to} - 1 take away at (x, z), in blocks. On the
     * spurs between them it is less than nothing: they stand out from the slope by {@link #OUT} of
     * the depth. Otherwise the whole side would sink where the valleys begin, and the mountain
     * would become a dome.
     *
     * <p>Where ice lay (ice 0..1), the valleys are the work of glaciers: broad floors, steep walls,
     * and between two of them a sharp ridge. They reach up into the crest and begin there in deep
     * hollows. The big glacier cut deeper than the small one beside it, so side valleys end high
     * above its floor. The small ones on the slopes are the work of water everywhere.
     */
    double cut(int from, int to, double x, double z, double steep, double crest, double glacier, State st) {
        double cut = 0, floor = 0;
        if (from == 0) st.deep = 0;
        for (int q = from; q < to; q++) {
            double ice = q < BIG ? glacier : 0, begin = MathUtil.smoothstep(0, BEGIN[q], 1 - crest);
            if (ice > 0 && q == 1) begin = MathUtil.lerp(ice, begin, 0.12 + 0.88 * MathUtil.smoothstep(0, 0.18, 1 - crest));
            // (Broad as it is, a glacier's valley need not be as deep as one of water: its walls would stand upright.)
            double depth = depth(q, steep) * begin * (1 - floor) * (1 - 0.36 * ice);
            if (depth < 0.05) continue;
            double share = share(q, x, z, ice, st);
            if (q == 0) st.deep = share;
            cut += depth * (share - OUT);
            if (ice > 0) floor = Math.max(floor, ice * Math.min(1, 4 * begin) * MathUtil.smoothstep(0.68, 0.97, share));
        }
        st.floor = floor;
        return cut;
    }

    private static int slot(int size, int i, int j) {
        int mask = (1 << WINDOW) - 1;
        return ((size << WINDOW | i & mask) << WINDOW) | j & mask;
    }

    private Place place(int size, int i, int j, State st) {
        int slot = slot(size, i, j);
        Place p = places.get(slot);
        if (p != null && p.size == size && p.i == i && p.j == j) return p;
        long h = Hash.cell(seed + 7919L * size, i, j);
        double x = (i + 0.12 + 0.76 * Hash.unit(h)) * SPACING[size], z = (j + 0.12 + 0.76 * Hash.unit(Hash.mix(h + 1))) * SPACING[size];
        range.at(x, z, size < BIG, st);
        double height = st.height - (size == 0 ? 0 : cut(0, size, x, z, st.steep, st.crest, st.ice, st));
        p = new Place(size, i, j, x, z, height);
        places.set(slot, p);
        return p;
    }

    /** The lowest neighbour (steepest way down) as 0..8, or 4 when there is none lower. */
    private int down(int size, int i, int j, State st) {
        Place p = place(size, i, j, st);
        int best = 4;
        double steepest = 0;
        for (int q = 0; q < 9; q++) {
            if (q == 4) continue;
            Place n = place(size, i + q / 3 - 1, j + q % 3 - 1, st);
            double drop = p.height - n.height;
            if (drop <= 0) continue;
            drop /= Math.sqrt((n.x - p.x) * (n.x - p.x) + (n.z - p.z) * (n.z - p.z));
            if (drop > steepest) {
                steepest = drop;
                best = q;
            }
        }
        return best;
    }

    private Line line(int size, int i, int j, State st) {
        int slot = slot(size, i, j);
        Line l = lines.get(slot);
        if (l != null && l.size == size && l.i == i && l.j == j) return l;
        Place p = place(size, i, j, st);
        int d = down(size, i, j, st);
        if (d == 4) {
            l = new Line(size, i, j, p.x, p.z, 0, 0, 0, 0, 0, 0);
        } else {
            Place n = place(size, i + d / 3 - 1, j + d % 3 - 1, st);
            double dx = n.x - p.x, dz = n.z - p.z;
            // A valley begins small; where others have joined it, it is deep.
            boolean fed = false;
            for (int q = 0; q < 9 && !fed; q++) {
                if (q != 4) fed = down(size, i + q / 3 - 1, j + q % 3 - 1, st) == 8 - q;
            }
            // Ice lasted longest in the shade: hollows that open to the north are the deepest.
            double len2 = dx * dx + dz * dz, bowl = fed || size != 1 ? 0 : BOWL * (0.75 - 0.45 * dz / Math.sqrt(len2));
            l = new Line(size, i, j, p.x, p.z, dx, dz, len2, fed ? 1 : size < 2 ? 0.25 : 0.5, 1, bowl);
        }
        lines.set(slot, l);
        return l;
    }

    /** How much of a valley there is at (x, z): 1 on its line (more in the hollows where glaciers began), 0 on the spurs. */
    private double share(int size, double x, double z, double ice, State st) {
        double s = SPACING[size], f = 1 / (1.7 * s);
        // (The lines wind instead of running straight from place to place.)
        double px = x + 0.24 * s * bends.sample(x * f, z * f), pz = z + 0.24 * s * bends.sample(x * f + 57.3, z * f - 91.8);
        int ci = (int) Math.floor(px / s), cj = (int) Math.floor(pz / s);
        if (st.owner != mark) {
            st.owner = mark;
            java.util.Arrays.fill(st.count, -1);
        }
        if (st.count[size] < 0 || st.ni[size] != ci || st.nj[size] != cj) gather(size, ci, cj, st);
        double sum = 0, reach = REACH * s, reach2 = reach * reach;
        Line[] near = st.near[size];
        for (int k = st.count[size] - 1; k >= 0; k--) {
            Line l = near[k];
            double dx = px - l.x, dz = pz - l.z, t = MathUtil.clamp((dx * l.dx + dz * l.dz) / l.len2, 0, 1);
            dx -= t * l.dx;
            dz -= t * l.dz;
            double d2 = dx * dx + dz * dz;
            if (d2 >= reach2) continue;
            // Steep at the bottom, flattening towards the top of the spur.
            double u = 1 - Math.sqrt(d2) / reach, deep = l.from + t * (l.to - l.from), v = u * (0.6 + 0.4 * u);
            if (ice > 0) {
                // Of ice: a flat floor and straight walls up to the ridge, a little steeper towards the
                // top. (As deep a parabola made walls out of whole mountains.)
                double w = MathUtil.clamp((0.9 - u) / 0.82, 0, 1);
                v += ice * (1 - w * (0.72 + 0.28 * w) - v);
                // The floor of the hollow at its head lies almost level, although the mountain slopes.
                if (l.from < 1) deep += ice * (size == 0 ? 0.35 * (1 - t) : 1 + Math.max(0, l.bowl - t * Math.sqrt(l.len2) / (DEPTH * s)) - deep);
            }
            v *= deep;
            v *= v;
            sum += v * v;
        }
        return Math.min(MOST + ice * BOWL, Math.sqrt(Math.sqrt(sum)));
    }

    /** The lines whose valleys reach into a cell. */
    private void gather(int size, int ci, int cj, State st) {
        double s = SPACING[size], reach = REACH * s, x0 = ci * s - reach, z0 = cj * s - reach, x1 = (ci + 1) * s + reach, z1 = (cj + 1) * s + reach;
        State inner = st.inner();
        int n = 0;
        for (int i = ci - 2; i <= ci + 2; i++) {
            for (int j = cj - 2; j <= cj + 2; j++) {
                Line l = line(size, i, j, inner);
                if (l.len2 == 0 || Math.max(l.x, l.x + l.dx) < x0 || Math.min(l.x, l.x + l.dx) > x1
                        || Math.max(l.z, l.z + l.dz) < z0 || Math.min(l.z, l.z + l.dz) > z1) continue;
                st.near[size][n++] = l;
            }
        }
        st.count[size] = n;
        st.ni[size] = ci;
        st.nj[size] = cj;
    }
}
