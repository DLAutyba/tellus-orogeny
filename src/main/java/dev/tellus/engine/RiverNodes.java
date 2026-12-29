package dev.tellus.engine;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** The lattice of nodes the water moves on, in tiles: where each node lies, its height, rain, warmth and rock. Everything found out about a node later is kept here as well. */
final class RiverNodes {
    private final Hydrology hub;
    private final TerrainEngine engine;
    private final long seed;
    private final Noise courseNoise;

    RiverNodes(Hydrology hub) {
        this.hub = hub;
        this.engine = hub.engine;
        this.seed = hub.seed;
        this.courseNoise = hub.courseNoise;
    }

    /** Node spacing in blocks. */
    static final int G = 128;
    /** Nodes per tile side (one tile = 8192 x 8192 blocks). */
    private static final int TILE = 32;
    /** Tiles kept at most, about 200 KB each: a tenth of the game's memory. (Long before that {@link #tidy} drops the old ones. With 256 of them a look at places far apart made each tile two or three times.) */
    private static final int MAX_TILES = Integer.getInteger("tellus.maxTiles", (int) Math.max(256, Math.min(1024, Runtime.getRuntime().maxMemory() >> 21)));
    /**
     * Discharge from which there is a river everywhere, in node areas of rain. Brooks start with
     * less, how much less depends on the place: see {@link Streams#head}.
     */
    static final double RIVER_MIN_ACC = 18;
    /** What runs at a node: not known yet, nothing, water, or a bed that is dry most of the year. */
    static final byte UNKNOWN = 0, NOTHING = 1, WATER = 2, DRY = 3;
    /** Distance from a brook where it can still shape the ground. */
    static final int BROOK_REACH = 140;
    /** A flood bigger than this is an endorheic basin: its lake keeps the level it reached. */
    static final int FLOOD_CAP = 20_000;
    /** Distance from a river where it can still shape the ground (widest half-width + valley). */
    static final int REACH = 420;
    /** A valley side reaches the land around it within about this many blocks (plus 3 widths). */
    static final double VALLEY_CLIMB = 50;
    /** How far from a wet node its water may reach, and the bank beyond that. */
    static final double LAKE_REACH = G * 1.33, LAKE_BANK = 40;
    /** Sediment floors fade out before this distance from their node. (The 4x4 window holds 1.65 G.) */
    static final double FILL_REACH = G * 1.4;
    /** No node farther than this is surely in the 4 x 4 window; no place is this far from every node. */
    static final double FILL_WIDE = G * 1.62;

    static final int[] DI = {1, 1, 0, -1, -1, -1, 0, 1};
    static final int[] DJ = {0, 1, 1, 1, 0, -1, -1, -1};
    static final byte DIR_UNKNOWN = -3, DIR_OCEAN = -2, DIR_PIT = -1;
    static final long SINK_UNKNOWN = Long.MIN_VALUE, SINK_OCEAN = Long.MIN_VALUE + 1;
    static final long NONE = Long.MIN_VALUE + 2;
    // Release/acquire for caches whose value depends on other writes (C2ME fills chunks in parallel).
    static final VarHandle FLOATS = MethodHandles.arrayElementVarHandle(float[].class);
    static final VarHandle PIECES = MethodHandles.arrayElementVarHandle(RiverPiece[].class);
    private static final VarHandle TILES = MethodHandles.arrayElementVarHandle(Tile[].class);
    static final VarHandle WET;

    static {
        try {
            WET = MethodHandles.lookup().findVarHandle(Basin.class, "wet", byte.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** A pit's basin after flooding. */
    static final class Lake {
        final long pit;
        final double level;
        /** Where a lake's water stands: at the lowest gap in its shore, never above {@link #level}. */
        final double water;
        /** Node outside the basin that the water spills into, or NONE for endorheic basins. */
        final long outlet;
        /** Way out: pit, nodes inside the basin, rim, then the outlet (if any). */
        final long[] path;
        final Map<Long, Integer> pathIndex;
        final int area;
        final double depth;
        /** True: water stands up to {@link #level}. False: the river cuts through the rim. */
        final boolean wet;
        /**
         * For deep dry basins: the flat floor of sediment that filled them, so the river only
         * cuts a few blocks through the rim. NaN when the basin is not filled.
         */
        final double sediment;
        /** Water level this basin's rivers end at: its lake, or the next lake downstream (minus infinity: the sea). */
        final double base;
        /** 0: a lake in gentle country, 1: a mountain lake (rocky, uneven shores; a ridge of rubble at its outlet). */
        final double rough;

        Lake(long pit, double level, double water, long outlet, long[] path, int area, double depth, boolean wet, double sediment, double base, double rough) {
            this.rough = rough;
            this.base = base;
            this.pit = pit;
            this.level = level;
            this.water = water;
            this.outlet = outlet;
            this.path = path;
            this.pathIndex = new HashMap<>(path.length * 2);
            for (int k = 0; k < path.length; k++) pathIndex.putIfAbsent(path[k], k);
            this.area = area;
            this.depth = depth;
            this.wet = wet;
            this.sediment = sediment;
        }
    }

    /** The shape of a pit's basin alone: found by one flood, whatever stands in it later. */
    static final class Basin {
        final double level;
        final long outlet;
        final long[] path;
        final int area;
        /** Whether a lake stands here: 0 not known yet, 1 no, 2 yes. */
        byte wet;
        /** The level of that lake. (Written before {@link Drainage#wet}.) */
        double water;

        Basin(double level, long outlet, long[] path, int area) {
            this.level = level;
            this.outlet = outlet;
            this.path = path;
            this.area = area;
        }
    }

    static final class Tile {
        final float[] h = new float[TILE * TILE];
        /** For each 8 x 8 nodes whose climate nobody has asked for yet: see {@link #learn}. */
        final AtomicReferenceArray<double[]> raw = new AtomicReferenceArray<>(16);
        /** Where the node lies, measured from its lattice point. */
        final float[] dx = new float[TILE * TILE], dz = new float[TILE * TILE];
        final float[] rain = new float[TILE * TILE];
        /** Rain left over for the rivers' beds after the sun took its part, and the temperature on the ground. */
        final float[] moist = new float[TILE * TILE], heat = new float[TILE * TILE];
        final float[] steep = new float[TILE * TILE];
        final float[] plateau = new float[TILE * TILE];
        /** Deepest cut a river may make here before a lake forms instead. */
        final float[] maxCut = new float[TILE * TILE];
        /** How much ice lay here when the world was colder, 0..1. */
        final float[] ice = new float[TILE * TILE];
        /** Whether the crust rises here (uplands) or sinks, which makes rivers cut or drop their load; and how the land resists a broad valley, 0..1: hard rock does, and young land where the river had little time. */
        final float[] lift = new float[TILE * TILE], hard = new float[TILE * TILE];
        /** What drives a river to cut a valley here, without its own size (see {@link RiverLevels#vale}): NaN unknown. */
        final float[] vale = new float[TILE * TILE];
        /** Width of the valley's level floor to the left and right of the river's course: NaN unknown. */
        final float[] floorL = new float[TILE * TILE], floorR = new float[TILE * TILE];
        /** See {@link RiverLevels#cut}: NaN unknown. */
        final float[] cut = new float[TILE * TILE];
        /** See {@link Reaches#strength}: NaN unknown. */
        final float[] power = new float[TILE * TILE];
        final float[] load = new float[TILE * TILE];
        final byte[] dir = new byte[TILE * TILE];
        final long[] sink = new long[TILE * TILE];
        final long[] next = new long[TILE * TILE];
        final float[] acc = new float[TILE * TILE];
        final float[] surf = new float[TILE * TILE];
        /** The river's real level at the node (see grade), NaN until known. */
        final float[] level = new float[TILE * TILE];
        final Basin[] basin = new Basin[TILE * TILE];
        final Lake[] lake = new Lake[TILE * TILE];
        final Lake[] wetAt = new Lake[TILE * TILE];
        final RiverPiece[] piece = new RiverPiece[TILE * TILE];
        /** Profile of the link to the downstream node (immutable, so safe to share). */
        final FallProfile[] profile = new FallProfile[TILE * TILE];
        /** The waterfalls of that link, or NO_FALL. (Known before the river's course, which avoids them.) */
        final FallProfile[] fall = new FallProfile[TILE * TILE];
        /** River mouth at the node (immutable), NO_MOUTH when there is none. */
        final RiverMouth[] mouth = new RiverMouth[TILE * TILE];
        /** Sediment floor at the node: NaN unknown, -inf none. */
        final float[] sedAt = new float[TILE * TILE];
        /** Whether that sediment is a salt pan: WATER yes, NOTHING no. */
        final byte[] pan = new byte[TILE * TILE];
        /** For low ground: WATER when it is the sea, NOTHING when it is a hollow on land. */
        final byte[] sea = new byte[TILE * TILE];
        /** What runs at the node, see {@link Streams#stream}. */
        final byte[] stream = new byte[TILE * TILE];
        /** How far the river's course passes from the node (see shifted): NaN unknown, infinite where it may not move. */
        final float[] moveX = new float[TILE * TILE], moveZ = new float[TILE * TILE];
        /** Room for bends to the left and right of the river at the node, 0..1: NaN unknown. */
        final float[] roomL = new float[TILE * TILE], roomR = new float[TILE * TILE];
        /** Water of the highest lake downstream of the node: NaN unknown, -inf none. */
        final float[] lakeBelow = new float[TILE * TILE];

        final int ti, tj;
        /** What the {@link #clock} showed when somebody needed it last. */
        int used;

        Tile(int ti, int tj) {
            this.ti = ti;
            this.tj = tj;
            Arrays.fill(sedAt, Float.NaN);
            Arrays.fill(moveX, Float.NaN);
            Arrays.fill(moveZ, Float.NaN);
            Arrays.fill(roomL, Float.NaN);
            Arrays.fill(roomR, Float.NaN);
            Arrays.fill(floorL, Float.NaN);
            Arrays.fill(floorR, Float.NaN);
            Arrays.fill(cut, Float.NaN);
            Arrays.fill(power, Float.NaN);
            Arrays.fill(load, Float.NaN);
            Arrays.fill(vale, Float.NaN);
            Arrays.fill(lakeBelow, Float.NaN);
            Arrays.fill(dir, DIR_UNKNOWN);
            Arrays.fill(sink, SINK_UNKNOWN);
            Arrays.fill(next, SINK_UNKNOWN);
            Arrays.fill(acc, Float.NaN);
            Arrays.fill(level, Float.NaN);
        }
    }
    private final Map<Long, Tile> tiles = new HashMap<>();

    // ---------------------------------------------------------------- nodes

    static long id(int i, int j) {
        return ((long) i << 32) | (j & 0xffffffffL);
    }

    static int ni(long id) {
        return (int) (id >> 32);
    }

    static int nj(long id) {
        return (int) id;
    }

    double nodeX(int i, int j) {
        return i * (double) G + tile(i, j).dx[Math.floorMod(i, TILE) * TILE + Math.floorMod(j, TILE)];
    }

    double nodeZ(int i, int j) {
        return j * (double) G + tile(i, j).dz[Math.floorMod(i, TILE) * TILE + Math.floorMod(j, TILE)];
    }

    /** Nodes keep within this distance of their lattice point along each axis. */
    private static final double SPREAD = G * 0.35;
    /** A hollow has to be this deep (blocks) for the node to move into it. */
    private static final double HOLLOW = 1.2;

    /**
     * Puts node k of a tile on the floor of the valley that crosses its cell. At a random place it
     * would often stand on the valley's side: rivers would run along slopes in ditches, and a lake
     * would be filled above a gap in its shore that no node has seen. Where the land has no
     * hollow (an even slope), the place stays random, so nothing lines up with the lattice.
     */
    private void settle(Tile t, int k, int i, int j, TerrainEngine.Column c) {
        long r = Hash.cell(seed, i, j);
        double x = 2 * Hash.unit(r) - 1, z = 2 * Hash.unit(Hash.mix(r + 1)) - 1;
        t.dx[k] = (float) (SPREAD * x);
        t.dz[k] = (float) (SPREAD * z);
        // (Out at sea there are no valleys.)
        double middle = low(i * (double) G + spot(0, x), j * (double) G + spot(0, z), c);
        if (middle < EngineSettings.SEA_LEVEL - 12) return;
        // The corners first: most cells are an even slope, where the other places tell nothing new.
        double[] h = new double[9];
        h[4] = middle;
        for (int q = 0; q < 9; q += q == 2 ? 4 : 2) h[q] = low(i * (double) G + spot(q / 3 - 1, x), j * (double) G + spot(q % 3 - 1, z), c);
        double corners = (h[0] + h[2] + h[6] + h[8]) / 4;
        if (Math.abs(middle - corners) < 0.5 * HOLLOW && Math.abs(h[0] + h[8] - h[2] - h[6]) / 4 < 0.5 * HOLLOW) return;
        for (int q = 1; q < 9; q += 2) h[q] = low(i * (double) G + spot(q / 3 - 1, x), j * (double) G + spot(q % 3 - 1, z), c);
        double mean = 0, gx = 0, gz = 0;
        for (int q = 0; q < 9; q++) {
            int a = q / 3 - 1, b = q % 3 - 1;
            mean += h[q] / 9;
            gx += a * h[q] / 6;
            gz += b * h[q] / 6;
        }
        int best = -1;
        double deep = HOLLOW;
        for (int q = 0; q < 9; q++) {
            int a = q / 3 - 1, b = q % 3 - 1;
            double d = mean + a * gx + b * gz - h[q];
            if (d > deep) {
                deep = d;
                best = q;
            }
        }
        if (best < 0) return;
        t.dx[k] = (float) spot(best / 3 - 1, x);
        t.dz[k] = (float) spot(best % 3 - 1, z);
    }

    private static double spot(int a, double jitter) {
        return SPREAD * (0.8 * a + 0.2 * jitter);
    }

    double low(double x, double z, TerrainEngine.Column c) {
        return engine.bare((int) Math.round(x), (int) Math.round(z), c);
    }

    double nodeX(long n) {
        return nodeX(ni(n), nj(n));
    }

    double nodeZ(long n) {
        return nodeZ(ni(n), nj(n));
    }

    Tile tile(long n) {
        return tile(ni(n), nj(n));
    }

    /** Lock-free front cache: tile per hash slot. A stale entry is still correct data. */
    private final Tile[] fast = new Tile[1024];

    private static int slot(int ti, int tj) {
        return (ti * 31 + tj) & 1023;
    }

    Tile tile(int i, int j) {
        int ti = Math.floorDiv(i, TILE), tj = Math.floorDiv(j, TILE);
        int slot = slot(ti, tj);
        Tile t = (Tile) TILES.getAcquire(fast, slot);
        if (t == null || t.ti != ti || t.tj != tj) {
            t = kept(ti, tj);
            if (t == null) t = making(ti, tj);
            TILES.setRelease(fast, slot, t); // release: readers also see the heights inside
        }
        if (t.used != clock) t.used = clock;
        return t;
    }

    /** Goes on by one with every new tile and every call of {@link #tidy}. (Plain: a tile that looks a little older than it is does no harm.) */
    private int clock;
    /** What the clock showed at the last calls of {@link #tidy}, and how many there were. */
    private final int[] past = new int[8];
    private int calls;

    /**
     * Drops the tiles nobody needed since the last {@code old} calls (7 at most); whoever comes back gets the same ones
     * made anew. Returns how many are left that were needed in that time.
     */
    int tidy(int old) {
        synchronized (tiles) {
            past[++calls & 7] = ++clock;
            if (calls > old) drop(past[calls - old & 7], Integer.MAX_VALUE);
            return tiles.size();
        }
    }

    /** Drops tiles not needed since the clock showed {@code since}, {@code most} of them at most, from the front cache too (or that kept them for good). */
    private void drop(int since, int most) {
        for (var it = tiles.values().iterator(); most > 0 && it.hasNext(); ) {
            Tile t = it.next();
            if (t.used >= since) continue;
            it.remove();
            TILES.compareAndSet(fast, slot(t.ti, t.tj), t, null);
            most--;
        }
    }

    /** Drops everything: see {@link TerrainEngine#release}. */
    void release() {
        synchronized (tiles) {
            tiles.clear();
        }
        for (int i = 0; i < fast.length; i++) TILES.setRelease(fast, i, null);
        hub.shores.forget();
        for (int i = 0; i < hub.shores.airs.length(); i++) hub.shores.airs.set(i, null);
    }

    private final Teams<Tile> teams = new Teams<>();

    private Tile kept(int ti, int tj) {
        synchronized (tiles) {
            return tiles.get(id(ti, tj));
        }
    }

    private Tile making(int ti, int tj) {
        return teams.get(id(ti, tj), () -> kept(ti, tj), team -> {
            Tile t = new Tile(ti, tj);
            // In squares of 8 x 8 nodes: neighbours ask for the same valleys.
            team.each(16, q -> survey(t, (q >> 2) * 8, (q & 3) * 8));
            synchronized (tiles) {
                t.used = ++clock;
                tiles.put(id(ti, tj), t);
                // Too many: an eighth of them go, those that nobody needed for longest.
                if (tiles.size() > MAX_TILES) drop(tiles.values().stream().mapToInt(q -> q.used).sorted().toArray()[MAX_TILES / 8] + 1, MAX_TILES / 8);
            }
            return t;
        });
    }

    /** Places 8 x 8 nodes of a new tile and looks at the land and the climate there. */
    private void survey(Tile t, int a0, int b0) {
        TerrainEngine.Column c = new TerrainEngine.Column();
        double[] raw = new double[64 * RAW];
        for (int a = a0; a < a0 + 8; a++) {
            for (int b = b0; b < b0 + 8; b++) {
                int i = t.ti * TILE + a, j = t.tj * TILE + b;
                int k = a * TILE + b;
                settle(t, k, i, j, c);
                double x = i * (double) G + t.dx[k], z = j * (double) G + t.dz[k];
                engine.sampleNode((int) Math.round(x), (int) Math.round(z), c);
                t.h[k] = (float) (c.height - c.detail);
                double[] v = c.macro.v;
                int m = RAW * ((a - a0) * 8 + b - b0);
                raw[m] = c.rugged;
                raw[m + 1] = c.plateau;
                raw[m + 2] = v[Macro.ICE];
                raw[m + 3] = v[Macro.HIGH];
                raw[m + 4] = v[Macro.FORELAND];
                raw[m + 5] = v[Macro.RIFT];
                raw[m + 6] = v[Macro.UPLIFT];
                raw[m + 7] = v[Macro.OLD];
                double up = MathUtil.clamp(c.rugged, 0, 1);
                // Valley wall steepness: gentle in lowlands, steep in mountains, canyons in plateaus.
                t.steep[k] = (float) (0.22 + 0.95 * up + 1.6 * c.plateau);
                t.plateau[k] = (float) MathUtil.clamp(c.plateau, 0, 1);
            }
        }
        t.raw.set((a0 >> 3) * 4 + (b0 >> 3), raw);
    }

    /** What {@link #learn} needs of the land at a node: how rugged it is, how much of a plateau, and six of the big fields. */
    private static final int RAW = 8;

    /** The tile of a node, with the climate there. */
    Tile wise(long n) {
        Tile t = tile(n);
        int k = idx(n), q = (k / TILE >> 3) * 4 + (k % TILE >> 3);
        double[] raw = t.raw.get(q);
        if (raw != null) learn(t, q, raw);
        return t;
    }

    /**
     * Rain, warmth, ice and rock at 8 x 8 nodes of a tile, when somebody asks for them. (Looking for the way a basin runs out
     * leads over a lot of land of which only the height matters, and the climate took almost half the time that a new country
     * needs. Several threads may do the same here at once: each writes the same numbers.)
     */
    private void learn(Tile t, int q, double[] raw) {
        TerrainEngine.Column c = new TerrainEngine.Column();
        int a0 = (q >> 2) * 8, b0 = (q & 3) * 8;
        for (int a = a0; a < a0 + 8; a++) {
            for (int b = b0; b < b0 + 8; b++) {
                int k = a * TILE + b, m = RAW * ((a - a0) * 8 + b - b0);
                double x = (t.ti * TILE + a) * (double) G + t.dx[k], z = (t.tj * TILE + b) * (double) G + t.dz[k], up = MathUtil.clamp(raw[m], 0, 1);
                // Rain: from the same humidity that decides the biomes, more on mountains.
                engine.climate().sample(x, z, c);
                double wet = c.humidity;
                t.rain[k] = (float) MathUtil.clamp(0.12 + 1.25 * wet * wet + 0.5 * raw[m], 0.08, 1.6);
                // In cool country little of the rain dries up: brooks run there all year where in a hot
                // land with as much rain only dry beds are left. (In a cool steppe here and there one.)
                double heat = engine.climate().at(c.temperature, t.h[k]);
                double gully = MathUtil.smoothstep(0.24, 0.42, courseNoise.sample(x / 1100 + 19.7, z / 1100 - 63.1)) * MathUtil.smoothstep(3, 6, heat);
                t.heat[k] = (float) heat;
                t.moist[k] = (float) (t.rain[k] + 0.45 * (1 - MathUtil.smoothstep(9, 17, heat)) * (1 - 0.8 * gully));
                // Rivers may cut a little deeper in mountains and much deeper through plateaus
                // (rare canyons); elsewhere a deeper obstacle makes a lake.
                // (Not where ice lay: it left hollows and bars that no river had the time to cut
                // through. Most lakes of the Earth are such.)
                double ice = Math.max(raw[m + 2], 0.8 * MathUtil.smoothstep(7, -1, heat));
                t.ice[k] = (float) ice;
                t.maxCut[k] = (float) ((12 + 6 * up + 22 * raw[m + 1]) * (1 - 0.55 * ice));
                if (t.h[k] < EngineSettings.SEA_LEVEL - 4) continue;
                // (Where ice lay the rivers are young. In dry country few plants hold back the cutting.)
                t.lift[k] = (float) (0.2 * raw[m + 3] - 0.35 * raw[m + 4] - 0.25 * MathUtil.clamp(raw[m + 5], 0, 1)
                        - 0.22 * ice + 0.12 * (1 - MathUtil.smoothstep(0.2, 0.9, t.rain[k])));
                t.hard[k] = (float) MathUtil.clamp(Strata.hard(t.h[k] - 4 + Strata.fold(x, z)) + 0.35 * ice + 0.4 * MathUtil.clamp(raw[m + 6], 0, 1)
                        - 0.35 * raw[m + 7], 0, 1);
            }
        }
        t.raw.set(q, null);
    }

    static int idx(long n) {
        return Math.floorMod(ni(n), TILE) * TILE + Math.floorMod(nj(n), TILE);
    }

    /** Whether a node lies on the water of a fjord. (Those are narrow: here and there no two nodes in one lie side by side.) */
    boolean fjord(long n) {
        int x = (int) Math.round(nodeX(n)), z = (int) Math.round(nodeZ(n));
        Fjords.Line[] near = engine.fjords().near(x, z);
        if (near.length == 0) return false;
        TerrainEngine.Column c = new TerrainEngine.Column();
        engine.fjords().cut(x, z, 1000, near, c);
        return c.fjord < 0;
    }

    double h(long n) {
        return tile(n).h[idx(n)];
    }

    double rain(long n) {
        return wise(n).rain[idx(n)];
    }

    /** What of the rain at a node runs off over the land: hard rock and young ground shed it, soft and old soil lets it seep away. */
    double runoff(long n) {
        Tile t = wise(n);
        int k = idx(n);
        return t.rain[k] * (0.78 + 0.4 * t.hard[k]) * (1 + melt(t.heat[k], t.steep[k]));
    }

    /**
     * How much more water comes down from land with snow: little of it dries up over the winter, and it all runs off when it
     * melts. High in cold mountains glaciers add theirs, the whole summer long.
     */
    private static double melt(double heat, double steep) {
        return 0.4 * MathUtil.smoothstep(4, -4, heat) + 0.6 * MathUtil.smoothstep(-2, -9, heat) * MathUtil.smoothstep(0.4, 0.9, steep);
    }

    /** Rain that counts for how long water lasts: more in cool country, see {@link Tile#moist}. */
    double moist(long n) {
        return wise(n).moist[idx(n)];
    }

    /** Hot country so dry that no lake lasts there (about where the desert biomes are). */
    boolean desert(long n) {
        Tile t = wise(n);
        int k = idx(n);
        return t.heat[k] > 14 && t.rain[k] < MathUtil.lerp(MathUtil.smoothstep(18, 22, t.heat[k]), 0.17, 0.26);
    }

    double steep(long n) {
        return tile(n).steep[idx(n)];
    }
}
