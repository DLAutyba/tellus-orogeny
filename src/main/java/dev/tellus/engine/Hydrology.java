package dev.tellus.engine;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Rivers and lakes from real drainage.
 *
 * <p>Water moves on a lattice of nodes (one per {@link #G} blocks, each on the valley floor of its
 * cell, if there is one). Every node
 * drains to its steepest lower neighbour. A node with no lower neighbour is a pit: its basin is
 * flooded in height order until the water finds a way out. A shallow basin is breached: the river
 * cuts through its rim, never deeper than a few blocks (no needless gorges). A basin that would
 * need a deeper cut keeps a lake, and the water spills over the lowest pass.
 *
 * <p>Each node knows how much water gathers above it (discharge, which sets river width) and the
 * river surface there, which never rises downstream. Everything comes from local rules plus
 * deterministic floods, so the result does not depend on which chunk is generated first, and
 * rivers continue across tile borders.
 */
final class Hydrology {
    /** Node spacing in blocks. */
    static final int G = 128;
    /** Nodes per tile side (one tile = 8192 x 8192 blocks). */
    private static final int TILE = 32;
    /** Tiles kept at most, about 200 KB each: a tenth of the game's memory. (Long before that {@link #tidy} drops the old ones. With 256 of them a look at places far apart made each tile two or three times.) */
    private static final int MAX_TILES = Integer.getInteger("tellus.maxTiles", (int) Math.max(256, Math.min(1024, Runtime.getRuntime().maxMemory() >> 21)));
    /**
     * Discharge from which there is a river everywhere, in node areas of rain. Brooks start with
     * less, how much less depends on the place: see {@link #head}.
     */
    static final double RIVER_MIN_ACC = 18;
    /** What runs at a node: not known yet, nothing, water, or a bed that is dry most of the year. */
    static final byte UNKNOWN = 0, NOTHING = 1, WATER = 2, DRY = 3;
    /** Distance from a brook where it can still shape the ground. */
    private static final int BROOK_REACH = 140;
    /** A flood bigger than this is an endorheic basin: its lake keeps the level it reached. */
    private static final int FLOOD_CAP = 20_000;
    /** Distance from a river where it can still shape the ground (widest half-width + valley). */
    static final int REACH = 420;
    /** A valley side reaches the land around it within about this many blocks (plus 3 widths). */
    private static final double VALLEY_CLIMB = 50;
    /** How far from a wet node its water may reach, and the bank beyond that. */
    private static final double LAKE_REACH = G * 1.33, LAKE_BANK = 40;
    /** Sediment floors fade out before this distance from their node. (The 4x4 window holds 1.65 G.) */
    private static final double FILL_REACH = G * 1.4;
    /** No node farther than this is surely in the 4 x 4 window; no place is this far from every node. */
    private static final double FILL_WIDE = G * 1.62;

    private static final int[] DI = {1, 1, 0, -1, -1, -1, 0, 1};
    private static final int[] DJ = {0, 1, 1, 1, 0, -1, -1, -1};
    private static final byte DIR_UNKNOWN = -3, DIR_OCEAN = -2, DIR_PIT = -1;
    private static final long SINK_UNKNOWN = Long.MIN_VALUE, SINK_OCEAN = Long.MIN_VALUE + 1;
    static final long NONE = Long.MIN_VALUE + 2;
    // Release/acquire for caches whose value depends on other writes (C2ME fills chunks in parallel).
    private static final VarHandle FLOATS = MethodHandles.arrayElementVarHandle(float[].class);
    private static final VarHandle PIECES = MethodHandles.arrayElementVarHandle(Piece[].class);
    private static final VarHandle TILES = MethodHandles.arrayElementVarHandle(Tile[].class);
    private static final VarHandle WET;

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
    private static final class Basin {
        final double level;
        final long outlet;
        final long[] path;
        final int area;
        /** Whether a lake stands here: 0 not known yet, 1 no, 2 yes. */
        byte wet;
        /** The level of that lake. (Written before {@link #wet}.) */
        double water;

        Basin(double level, long outlet, long[] path, int area) {
            this.level = level;
            this.outlet = outlet;
            this.path = path;
            this.area = area;
        }
    }

    private static final class Tile {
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
        /** What drives a river to cut a valley here, without its own size (see {@link #vale}): NaN unknown. */
        final float[] vale = new float[TILE * TILE];
        /** Width of the valley's level floor to the left and right of the river's course: NaN unknown. */
        final float[] floorL = new float[TILE * TILE], floorR = new float[TILE * TILE];
        /** See {@link #cut}: NaN unknown. */
        final float[] cut = new float[TILE * TILE];
        /** See {@link #strength}: NaN unknown. */
        final float[] power = new float[TILE * TILE];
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
        final Piece[] piece = new Piece[TILE * TILE];
        /** Profile of the link to the downstream node (immutable, so safe to share). */
        final Profile[] profile = new Profile[TILE * TILE];
        /** The waterfalls of that link, or NO_FALL. (Known before the river's course, which avoids them.) */
        final Profile[] fall = new Profile[TILE * TILE];
        /** River mouth at the node (immutable), NO_MOUTH when there is none. */
        final Mouth[] mouth = new Mouth[TILE * TILE];
        /** Sediment floor at the node: NaN unknown, -inf none. */
        final float[] sedAt = new float[TILE * TILE];
        /** Whether that sediment is a salt pan: WATER yes, NOTHING no. */
        final byte[] pan = new byte[TILE * TILE];
        /** For low ground: WATER when it is the sea, NOTHING when it is a hollow on land. */
        final byte[] sea = new byte[TILE * TILE];
        /** What runs at the node, see {@link #stream}. */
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
            Arrays.fill(vale, Float.NaN);
            Arrays.fill(lakeBelow, Float.NaN);
            Arrays.fill(dir, DIR_UNKNOWN);
            Arrays.fill(sink, SINK_UNKNOWN);
            Arrays.fill(next, SINK_UNKNOWN);
            Arrays.fill(acc, Float.NaN);
            Arrays.fill(level, Float.NaN);
        }
    }

    private final TerrainEngine engine;
    private final long seed;
    private final Noise deltaNoise;
    /** Shapes river beds: where the deepest line runs, pools and riffles, bumps, bars. */
    private final Noise bedNoise;
    /** Bends river courses on a scale larger than meanders, away from the node lattice. */
    private final Noise courseNoise;
    private final Map<Long, Tile> tiles = new HashMap<>();

    Hydrology(long seed, TerrainEngine engine) {
        this.engine = engine;
        this.seed = Hash.derive(seed, 40);
        this.deltaNoise = new Noise(Hash.derive(seed, 42));
        this.bedNoise = new Noise(Hash.derive(seed, 43));
        this.courseNoise = new Noise(Hash.derive(seed, 44));
    }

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

    private double low(double x, double z, TerrainEngine.Column c) {
        return engine.bare((int) Math.round(x), (int) Math.round(z), c);
    }

    double nodeX(long n) {
        return nodeX(ni(n), nj(n));
    }

    double nodeZ(long n) {
        return nodeZ(ni(n), nj(n));
    }

    private Tile tile(long n) {
        return tile(ni(n), nj(n));
    }

    /** Lock-free front cache: tile per hash slot. A stale entry is still correct data. */
    private final Tile[] fast = new Tile[1024];

    private static int slot(int ti, int tj) {
        return (ti * 31 + tj) & 1023;
    }

    private Tile tile(int i, int j) {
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
        for (int i = 0; i < airs.length(); i++) airs.set(i, null);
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
    private Tile wise(long n) {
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
                double heat = Climate.at(c.temperature, t.h[k]);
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

    private static int idx(long n) {
        return Math.floorMod(ni(n), TILE) * TILE + Math.floorMod(nj(n), TILE);
    }

    double h(long n) {
        return tile(n).h[idx(n)];
    }

    double rain(long n) {
        return wise(n).rain[idx(n)];
    }

    /** What of the rain at a node runs off over the land: hard rock and young ground shed it, soft and old soil lets it seep away. */
    private double runoff(long n) {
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
    private boolean desert(long n) {
        Tile t = wise(n);
        int k = idx(n);
        return t.heat[k] > 14 && t.rain[k] < MathUtil.lerp(MathUtil.smoothstep(18, 22, t.heat[k]), 0.17, 0.26);
    }

    double steep(long n) {
        return tile(n).steep[idx(n)];
    }

    /** Low ground joined to fewer nodes of low ground than this (about 4 square km) is no sea. */
    private static final int SEA_NODES = 256;

    /**
     * Whether a node lies in the sea or a big inland sea. A small hollow below sea level is land:
     * water gathers there, but the rivers run on through it instead of ending in a pond.
     */
    boolean ocean(long n) {
        Tile t = tile(n);
        int k = idx(n);
        if (t.h[k] >= EngineSettings.SEA_LEVEL) return false;
        byte c = t.sea[k];
        if (c != UNKNOWN) return c == WATER;
        // How far low ground goes from here. (The same answer for all of it, whoever asks first.)
        ArrayList<Long> seen = new ArrayList<>();
        HashSet<Long> known = new HashSet<>();
        seen.add(n);
        known.add(n);
        boolean sea = false;
        for (int q = 0; q < seen.size() && !sea; q++) {
            for (int d = 0; d < 8 && !sea; d++) {
                long m = step(seen.get(q), d);
                if (h(m) >= EngineSettings.SEA_LEVEL || !known.add(m)) continue;
                seen.add(m);
                sea = seen.size() >= SEA_NODES || tile(m).sea[idx(m)] == WATER;
            }
        }
        c = sea ? WATER : NOTHING;
        for (long m : seen) tile(m).sea[idx(m)] = c;
        return sea;
    }

    /** Steepest-descent neighbour index 0..7, DIR_PIT or DIR_OCEAN. */
    private byte dir(long n) {
        Tile t = tile(n);
        int k = idx(n);
        byte d = t.dir[k];
        if (d != DIR_UNKNOWN) return d;
        double h0 = t.h[k];
        if (ocean(n)) {
            d = DIR_OCEAN;
        } else {
            int i = ni(n), j = nj(n);
            d = DIR_PIT;
            double best = 0, x0 = nodeX(i, j), z0 = nodeZ(i, j);
            for (int q = 0; q < 8; q++) {
                long m = id(i + DI[q], j + DJ[q]);
                double drop = h0 - h(m);
                if (drop <= 0) continue;
                double dx = nodeX(m) - x0, dz = nodeZ(m) - z0;
                double slope = drop / Math.sqrt(dx * dx + dz * dz);
                if (slope > best) {
                    best = slope;
                    d = (byte) q;
                }
            }
        }
        t.dir[k] = d;
        return d;
    }

    private static long step(long n, int d) {
        return id(ni(n) + DI[d], nj(n) + DJ[d]);
    }

    /** The pit (or SINK_OCEAN) at the end of this node's steepest-descent path. */
    private long sinkOf(long n) {
        List<Long> path = null;
        long cur = n;
        long result;
        while (true) {
            Tile t = tile(cur);
            int k = idx(cur);
            long s = t.sink[k];
            if (s != SINK_UNKNOWN) {
                result = s;
                break;
            }
            byte d = dir(cur);
            if (d == DIR_OCEAN) {
                result = SINK_OCEAN;
                t.sink[k] = result;
                break;
            }
            if (d == DIR_PIT) {
                result = cur;
                t.sink[k] = result;
                break;
            }
            if (path == null) path = new ArrayList<>();
            path.add(cur);
            cur = step(cur, d);
        }
        if (path != null) {
            for (long p : path) tile(p).sink[idx(p)] = result;
        }
        return result;
    }

    /** Strict total order of pits: lower first, ties by id. The ocean comes before all. */
    private boolean before(long a, long b) {
        if (a == SINK_OCEAN) return b != SINK_OCEAN;
        if (b == SINK_OCEAN) return false;
        double ha = h(a), hb = h(b);
        return ha < hb || (ha == hb && a < b);
    }

    Lake lake(long pit) {
        Tile t = tile(pit);
        int k = idx(pit);
        Lake l = t.lake[k];
        if (l == null) {
            l = fill(pit);
            t.lake[k] = l;
        }
        return l;
    }

    private Basin basin(long pit) {
        Tile t = tile(pit);
        int k = idx(pit);
        Basin b = t.basin[k];
        if (b == null) {
            b = flood(pit);
            t.basin[k] = b;
        }
        return b;
    }

    /**
     * Floods a pit's basin in height order. The water rises over rims; the first node below the
     * current level that drains to a lower pit (or the sea) is where it spills.
     */
    private Basin flood(long pit) {
        record Entry(double h, long id) {}
        PriorityQueue<Entry> queue = new PriorityQueue<>((a, b) ->
                a.h != b.h ? Double.compare(a.h, b.h) : Long.compare(a.id, b.id));
        HashMap<Long, Long> parent = new HashMap<>();
        List<Long> popped = new ArrayList<>();
        double level = h(pit);
        queue.add(new Entry(level, pit));
        parent.put(pit, NONE);
        while (!queue.isEmpty()) {
            Entry e = queue.poll();
            if (e.id != pit && (ocean(e.id) || (e.h < level && before(sinkOf(e.id), pit)))) {
                return finish(pit, level, e.id, parent, popped);
            }
            level = Math.max(level, e.h);
            popped.add(e.id);
            if (popped.size() > FLOOD_CAP) return finish(pit, level, NONE, parent, popped);
            for (int d = 0; d < 8; d++) {
                long m = step(e.id, d);
                if (!parent.containsKey(m)) {
                    parent.put(m, e.id);
                    queue.add(new Entry(h(m), m));
                }
            }
        }
        return finish(pit, level, NONE, parent, popped);
    }

    private Basin finish(long pit, double level, long outlet, Map<Long, Long> parent, List<Long> popped) {
        if (outlet != NONE) {
            Basin closed = closed(pit, level, popped);
            if (closed != null) return closed;
        }
        int area = 0;
        for (long m : popped) if (h(m) < level) area++;
        long[] path;
        if (outlet == NONE) {
            path = new long[]{pit};
        } else {
            ArrayList<Long> rev = new ArrayList<>();
            for (long cur = outlet; cur != NONE; cur = parent.get(cur)) rev.add(cur);
            path = new long[rev.size()];
            for (int k = 0; k < path.length; k++) path[k] = rev.get(rev.size() - 1 - k);
        }
        return new Basin(level, outlet, path, area);
    }

    /**
     * In dry country a basin may never fill to its rim: the sun takes as much as the rivers bring.
     * Its lake lies well below the rim, the rivers end there and none leaves (the Dead Sea, the
     * Great Salt Lake). Returns that basin, or null when the water runs on towards the sea.
     * Only in warm dry grassland; in a real desert the lake is gone for good (see {@link #pan}).
     */
    private Basin closed(long pit, double rim, List<Long> inside) {
        double bottom = h(pit), arid = (1 - MathUtil.smoothstep(0.26, 0.42, rain(pit))) * MathUtil.smoothstep(11, 15, wise(pit).heat[idx(pit)]);
        // Only wide basins gather enough water to have a lake at all.
        if (arid <= 0 || inside.size() < 30 || rim - bottom < 8 || desert(pit)) return null;
        long hash = Hash.mix(pit ^ seed ^ 0xD5EAL);
        if (Hash.unit(hash) >= arid * MathUtil.lerp(MathUtil.smoothstep(30, 300, inside.size()), 0.35, 0.7)) return null;
        // The more rain, the bigger the part of the basin that is under water.
        double[] heights = new double[inside.size()];
        for (int k = 0; k < heights.length; k++) heights[k] = h(inside.get(k));
        Arrays.sort(heights);
        double part = MathUtil.lerp(Hash.unit(Hash.mix(hash + 1)), 0.1, 0.4) * MathUtil.lerp(arid, 1.5, 0.7);
        int area = (int) MathUtil.clamp(part * heights.length, 4, heights.length - 1);
        double level = Math.max(Math.min(heights[area], rim - 2.5), bottom + 3);
        // (The sea's level is the lowest that water has in this world.)
        level = Math.max(level, EngineSettings.SEA_LEVEL + 0.2);
        if (level > rim - 1.5) return null;
        return new Basin(level, NONE, new long[]{pit}, area);
    }

    /** Whether a lake stands in a pit's basin. (Asks only about lower pits, so it always ends.) */
    private boolean wet(long pit) {
        return decided(pit).wet == 2;
    }

    /**
     * The basin of a pit, with {@link Basin#wet} and {@link Basin#water} known. Always use the
     * basin this returns: asking the cache again may give another copy where they are not yet.
     */
    private Basin decided(long pit) {
        Basin b = basin(pit);
        if ((byte) WET.getAcquire(b) != 0) return b;
        // A lake where breaching would cut too deep, in endorheic basins, and now and then a
        // wide shallow lake on the plains.
        // Shallow basins are breached. Deeper ones become a lake or fill with sediment into a
        // flat valley floor. Now and then a wide shallow basin on the plains keeps a lake too.
        double depth = b.level - h(pit), maxCut = maxCut(pit);
        double roll = Hash.unit(Hash.mix(pit ^ seed)), ice = wise(pit).ice[idx(pit)];
        boolean wet;
        if (b.outlet == NONE) {
            wet = depth >= 2;
        } else if (depth > maxCut) {
            // Dry country evaporates its lakes, and inland seas are rare.
            // (Beyond some twelve square kilometres hardly ever, and only in really wet country: one slope that ran out a little further made a sea of a whole lowland.)
            double chance = MathUtil.lerp(ice, 0.3, 0.85) * MathUtil.smoothstep(0.16, 0.4, moist(pit)) * (b.area > 250 ? 0.4 * (1 - MathUtil.smoothstep(450, 800, b.area) * (1 - 0.3 * MathUtil.smoothstep(0.45, 0.6, moist(pit)))) : 1);
            wet = roll < chance && !desert(pit);
        } else {
            wet = b.area >= MathUtil.lerp(ice, 20, 2) && depth >= 4 - ice && roll < MathUtil.lerp(ice, 0.15, 0.5) && !desert(pit);
        }
        if (wet && b.outlet != NONE && crossed(pit, b)) wet = false;
        double water = b.level;
        if (wet && b.outlet != NONE) {
            // The land itself has to hold the lake. Where its shore has a gap lower than the
            // nodes tell, the water stands at that gap instead of behind a bank built for it. No
            // lake at all when little is left of it, or its river would have to cut too deep.
            water = Math.min(b.level, spill(pit, b));
            if (water - h(pit) < Math.min(4 - ice, depth) || b.level - water > maxCut) wet = false;
            // The sea comes in through such a gap: no lake of its own.
            if (water < EngineSettings.SEA_LEVEL + 1) wet = false;
        }
        if (wet && b.outlet == NONE && b.area < FLOOD_CAP / 2) water = Math.max(Math.min(b.level, spill(pit, b)), Math.max(h(pit) + 2, EngineSettings.SEA_LEVEL + 0.2));
        b.water = water;
        WET.setRelease(b, (byte) (wet ? 2 : 1));
        return b;
    }

    /**
     * The height of the lowest gap in the shore of a pit's basin. Floods the land itself on a
     * grid much finer than the nodes, until the water runs down to a node outside the basin.
     */
    private double spill(long pit, Basin b) {
        record Cell(double h, long id) {}
        int step = b.area <= 100 ? 16 : b.area <= 500 ? 32 : 64;
        PriorityQueue<Cell> queue = new PriorityQueue<>((p, q) -> p.h != q.h ? Double.compare(p.h, q.h) : Long.compare(p.id, q.id));
        HashSet<Long> seen = new HashSet<>();
        TerrainEngine.Column c = new TerrainEngine.Column();
        long start = id((int) Math.round(nodeX(pit) / step), (int) Math.round(nodeZ(pit) / step));
        double level = Math.min(b.level, low(ni(start) * (double) step, nj(start) * (double) step, c));
        queue.add(new Cell(level, start));
        seen.add(start);
        while (!queue.isEmpty() && seen.size() < 60_000) {
            Cell e = queue.poll();
            if (e.h >= b.level) return b.level;
            level = Math.max(level, e.h);
            long n = nearestNode(ni(e.id) * (double) step, nj(e.id) * (double) step);
            if (e.h < level && h(n) < level && n != pit && !contains(pit, b, n)) return level;
            for (int d = 0; d < 8; d += 2) {
                long m = step(e.id, d);
                if (seen.add(m)) queue.add(new Cell(low(ni(m) * (double) step, nj(m) * (double) step, c), m));
            }
        }
        return b.level;
    }

    /** Level of the lake in a wet basin. */
    double water(long pit) {
        return decided(pit).water;
    }

    private double maxCut(long n) {
        return wise(n).maxCut[idx(n)];
    }

    /** What stands in a pit's basin: water, sediment, or a river that cuts through its rim. */
    private Lake fill(long pit) {
        Basin b = decided(pit);
        boolean wet = b.wet == 2;
        double depth = b.level - h(pit), sediment = Double.NaN, base = Double.NEGATIVE_INFINITY;
        if (wet) {
            base = Math.floor(b.water) - 0.01;
        } else if (b.outlet != NONE) {
            if (depth > maxCut(pit)) sediment = b.level - maxCut(pit);
            // The lakes this basin's river runs through on its way out, and the first one after that.
            base = base(b.outlet);
            // (Not for a hollow in the bed of a bigger lake, right in it or behind other hollows:
            // it is under water.)
            double over = b.level;
            long into = sinkOf(b.outlet);
            for (int guard = 0; guard < 32 && into != SINK_OCEAN; guard++) {
                if (wet(into) && water(into) >= over) {
                    return new Lake(pit, b.level, b.level, b.outlet, b.path, b.area, depth, false, Double.NaN, base, 0);
                }
                Basin in = basin(into);
                over = Math.max(over, in.level);
                if (in.outlet == NONE) break;
                into = sinkOf(in.outlet);
            }
            for (long m : b.path) {
                double need = h(m);
                long p = sinkOf(m);
                for (int guard = 0; guard < 32 && p != pit && p != SINK_OCEAN; guard++) {
                    Basin in = basin(p);
                    if (in.level >= need && wet(p)) base = Math.max(base, Math.floor(water(p)) - 0.01);
                    need = Math.max(need, in.level);
                    if (in.outlet == NONE) break;
                    p = sinkOf(in.outlet);
                }
            }
        }
        // A river cannot cut its way to a lake deeper than that lake's water: the basin above it
        // fills up with sediment to the lake's level. (Otherwise the river would cross the lake in
        // a ditch below its surface.)
        if (!wet && base > h(pit) - 2) sediment = Double.isNaN(sediment) ? base + 2 : Math.max(sediment, base + 2);
        // Since the basin filled up the water has worn its way out deeper, the more the higher the basin lies over the
        // sea: the rivers have cut into the old level floor.
        if (!Double.isNaN(sediment)) {
            double since = 8 * MathUtil.smoothstep(4, 20, sediment - EngineSettings.SEA_LEVEL) * MathUtil.smoothstep(0.1, 0.75, Hash.unit(Hash.mix(pit ^ seed ^ 0x51F7L)));
            sediment += Math.max(0, Math.min(since, b.level - 1.5 - sediment));
        }
        double rough = wet ? Math.max(MathUtil.smoothstep(0.25, 0.7, steep(pit)), MathUtil.smoothstep(10, 30, depth)) : 0;
        return new Lake(pit, b.level, wet ? b.water : b.level, b.outlet, b.path, b.area, depth, wet, sediment, base, rough);
    }

    /**
     * True when the river of a bigger, breached basin runs out through this one: it cuts its way
     * below this basin's rim, so no lake can stand here.
     */
    private boolean crossed(long pit, Basin b) {
        double need = b.level;
        long p = sinkOf(b.outlet);
        for (int guard = 0; guard < 32 && p != SINK_OCEAN; guard++) {
            Basin l = basin(p);
            if (l.level >= need) {
                if (wet(p) && water(p) >= need) return false; // its lake covers this one
                for (long m : l.path) if (contains(pit, b, m)) return true;
            }
            need = Math.max(need, l.level);
            if (l.outlet == NONE) return false;
            p = sinkOf(l.outlet);
        }
        return false;
    }

    /** True when node m lies in the flooded basin b of a pit (the same rule as {@link #chain}). */
    private boolean contains(long pit, Basin b, long m) {
        double need = h(m);
        if (need >= b.level) return false;
        long p = sinkOf(m);
        for (int guard = 0; guard < 32 && p != SINK_OCEAN; guard++) {
            if (p == pit) return b.level >= need;
            Basin l = basin(p);
            need = Math.max(need, l.level);
            if (need > b.level || l.outlet == NONE) return false;
            p = sinkOf(l.outlet);
        }
        return false;
    }

    /** Level of the first lake downstream of a node (or around it), minus infinity when there is none before the sea. */
    private double base(long n) {
        long p = sinkOf(n);
        return p == SINK_OCEAN ? Double.NEGATIVE_INFINITY : lake(p).base; // (each pit is lower than the last, so this ends)
    }

    /**
     * Lakes whose flooded basin contains this node, innermost first. Follows where the water
     * spills, basin after basin; a basin contains the node when its level is above the node and
     * above every rim the water crossed on the way there.
     */
    private List<Lake> chain(long n) {
        long p = sinkOf(n);
        if (p == SINK_OCEAN) return List.of();
        List<Lake> out = new ArrayList<>(2);
        double need = h(n);
        for (int guard = 0; guard < 32; guard++) {
            Lake l = lake(p);
            if (l.level >= need) out.add(l);
            need = Math.max(need, l.level);
            if (l.outlet == NONE) break;
            p = sinkOf(l.outlet);
            if (p == SINK_OCEAN) break;
        }
        return out;
    }

    /** The node this one drains into; NONE for the sea and endorheic lakes. Cached. */
    long next(long n) {
        Tile t = tile(n);
        int k = idx(n);
        long c = t.next[k];
        if (c != SINK_UNKNOWN) return c;
        long r;
        byte d = dir(n);
        if (d == DIR_OCEAN) {
            r = NONE;
        } else {
            r = d >= 0 ? step(n, d) : NONE;
            // On the way out of a basin, follow it; the outermost basin wins.
            List<Lake> ch = chain(n);
            for (int q = ch.size() - 1; q >= 0; q--) {
                Lake l = ch.get(q);
                Integer at = l.pathIndex.get(n);
                if (at != null) {
                    r = at + 1 < l.path.length ? l.path[at + 1] : NONE;
                    break;
                }
            }
        }
        t.next[k] = r;
        return r;
    }

    private static final Lake NO_LAKE = new Lake(NONE, 0, 0, NONE, new long[0], 0, 0, false, Double.NaN, Double.NEGATIVE_INFINITY, 0);

    /** Wet lake whose water covers this node, or null. Cached. */
    Lake wetLakeAt(long n) {
        Tile t = tile(n);
        int k = idx(n);
        Lake c = t.wetAt[k];
        if (c != null) return c == NO_LAKE ? null : c;
        Lake found = NO_LAKE;
        if (!ocean(n)) {
            // A lake inside a basin that filled with sediment is buried under the floor.
            double hn = Math.max(h(n), sediment(n) + 1);
            List<Lake> ch = chain(n);
            for (int q = ch.size() - 1; q >= 0; q--) {
                Lake l = ch.get(q);
                if (l.wet && l.water > hn) {
                    found = l;
                    break;
                }
            }
        }
        t.wetAt[k] = found;
        return found == NO_LAKE ? null : found;
    }

    /** Sediment floor over this node, or -infinity. Cached. */
    double sediment(long n) {
        Tile t = tile(n);
        int k = idx(n);
        float c = t.sedAt[k];
        if (!Float.isNaN(c)) return c;
        double best = Double.NEGATIVE_INFINITY;
        if (!ocean(n)) {
            double hn = h(n);
            for (Lake l : chain(n)) {
                if (!Double.isNaN(l.sediment) && l.sediment > hn) best = Math.max(best, l.sediment);
            }
        }
        float v = (float) best;
        t.sedAt[k] = v;
        return v; // the same rounded value the cache gives later, or results depend on order
    }

    /**
     * Whether the flat floor over this node is a salt pan: some of the filled basins of hot deserts,
     * where every lake dried up long ago and left its salt. Cached.
     */
    boolean pan(long n) {
        Tile t = tile(n);
        int k = idx(n);
        byte p = t.pan[k];
        if (p == UNKNOWN) {
            p = NOTHING;
            double floor = sediment(n);
            if (floor > Double.NEGATIVE_INFINITY && desert(n)) {
                for (Lake l : chain(n)) {
                    // (Only the lowest part of the basin, where the last water stood.)
                    if ((float) l.sediment == (float) floor && l.area >= 12 && desert(l.pit) && Hash.unit(Hash.mix(l.pit ^ seed ^ 0x5A17L)) < 0.3
                            && Math.hypot(nodeX(n) - nodeX(l.pit), nodeZ(n) - nodeZ(l.pit)) < 430) p = WATER;
                }
            }
            t.pan[k] = p; // the same value whoever computes it
        }
        return p == WATER;
    }

    /** The river at a node cannot lie lower than a lake it runs into further down. Cached. */
    private double lakeBelow(long n) {
        List<Long> path = null;
        long cur = n;
        double v = Double.NEGATIVE_INFINITY;
        while (cur != NONE && !ocean(cur)) {
            float c = tile(cur).lakeBelow[idx(cur)];
            if (!Float.isNaN(c)) {
                v = c;
                break;
            }
            if (path == null) path = new ArrayList<>();
            path.add(cur);
            cur = next(cur);
        }
        if (path != null) {
            for (int q = path.size() - 1; q >= 0; q--) {
                long m = path.get(q);
                Lake l = wetLakeAt(m);
                if (l != null) v = Math.max(v, Math.floor(l.water) - 0.01);
                tile(m).lakeBelow[idx(m)] = (float) v;
                v = (float) v;
            }
        }
        return v;
    }

    /** Node height with sediment filled in: what the rivers actually flow on. */
    double ground(long n) {
        return Math.max(h(n), sediment(n));
    }

    // ------------------------------------------------- discharge and surface

    /** Water gathered at this node from everything upstream, in node areas of rain. */
    double acc(long n) {
        Tile t = tile(n);
        float v = (float) FLOATS.getAcquire(t.acc, idx(n));
        return Float.isNaN(v) ? solve(n, new HashMap<>())[0] : v;
    }

    /** River surface Y at this node; never higher than upstream. */
    double surf(long n) {
        float v = tile(n).level[idx(n)];
        return Float.isNaN(v) ? grade(n) : v;
    }

    /**
     * The level a river really has at a node. Just under the ground everywhere it would step down a
     * block every hundred blocks even on a plain, like a mountain stream. A real river in calm
     * country keeps one level for a long way, cutting into rising land (its valley gets deeper
     * upstream), and comes down in short rapids between such reaches. So: going up from the sea or
     * a lake, the river keeps the level of the node below for as long as it can cut that deep,
     * and then climbs up to its land again.
     */
    private double grade(long n) {
        List<Long> path = new ArrayList<>();
        long cur = n;
        double below = Double.NEGATIVE_INFINITY;
        while (true) {
            float v = tile(cur).level[idx(cur)];
            if (!Float.isNaN(v)) {
                below = v;
                break;
            }
            path.add(cur);
            if (wetLakeAt(cur) != null || path.size() > 8192) break;
            long d = next(cur);
            if (d == NONE) break;
            if (ocean(d)) {
                below = EngineSettings.SEA_LEVEL - 1;
                break;
            }
            cur = d;
        }
        Map<Long, double[]> done = new HashMap<>();
        for (int i = path.size() - 1; i >= 0; i--) {
            long m = path.get(i);
            double[] u = known(m, done);
            if (u == null) u = solve(m, done);
            double top = wetLakeAt(m) != null || below == Double.NEGATIVE_INFINITY ? u[1] : Math.min(u[1], valleyLevel(m, u[0]));
            float v = (float) levelAt(m, u[0], top, below);
            Tile t = tile(m);
            t.level[idx(m)] = v; // the same value whoever computes it, so a race does no harm
            below = v;
        }
        return below;
    }

    /**
     * The highest a stream can lie at a node (discharge a) in the valley of a bigger river: on the
     * floodplain it runs at that river's level, and it comes down the valley's side like the land.
     * Infinite where no bigger river is near. (A bigger river never asks for a smaller one's
     * level, so this always ends.)
     */
    private double valleyLevel(long n, double a) {
        return valleyLevel(n, nodeX(n), nodeZ(n), a);
    }

    /** The same for a stream that passes node n at (x, z). */
    private double valleyLevel(long n, double x, double z, double a) {
        double best = Double.POSITIVE_INFINITY, land = Double.NaN;
        for (int i = -2; i <= 2; i++) {
            for (int j = -2; j <= 2; j++) {
                if (i == 0 && j == 0) continue;
                long m = id(ni(n) + i, nj(n) + j);
                if (ocean(m) || wetLakeAt(m) != null) continue;
                double am = acc(m);
                if (am <= 1.3 * a || !runs(m)) continue;
                long d = next(m);
                if (d == NONE) continue;
                double ax = nodeX(m), az = nodeZ(m), vx = nodeX(d) - ax, vz = nodeZ(d) - az;
                double t = MathUtil.clamp(((x - ax) * vx + (z - az) * vz) / Math.max(1, vx * vx + vz * vz), 0, 1);
                double ox = x - ax - t * vx, oz = z - az - t * vz, dist = Math.hypot(ox, oz), w = width(am);
                double from = surf(m), to = ocean(d) ? EngineSettings.SEA_LEVEL - 1 : surf(d);
                double level = MathUtil.lerp(t, from, to);
                if (level >= best) continue;
                if (Double.isNaN(land)) land = ground(n);
                boolean left = vx * oz - vz * ox > 0;
                double out = Math.max(0, dist - (ocean(d) ? valleyFoot(m, left) : MathUtil.lerp(t, valleyFoot(m, left), valleyFoot(d, left))));
                best = Math.min(best, level + upFrom(out) * Math.max(steep(m), (land - level - 1) / (VALLEY_CLIMB + 3 * w)));
            }
        }
        return best;
    }

    /** How far the level ground of the valley of the river at node n, with its terraces, reaches from the river's course on one side. */
    private double valleyFoot(long n, boolean left) {
        double w = width(acc(n)), wide = floor(n, left);
        return Math.max(w * 0.5 + floodplain(w, steep(n), wetness(n)), wide <= 0 ? 0 : wide + terraces(vale(n, w), wide) + 10);
    }

    /** Level at node n with discharge a, its highest possible level and the level downstream. */
    private double levelAt(long n, double a, double top, double below) {
        if (below == Double.NEGATIVE_INFINITY || wetLakeAt(n) != null) return top;
        double w = width(a), cut = incision(n, w);
        if (below >= top - cut) return below;
        // Up a stretch of rapids: sometimes most of the way that the valley's depth allows, sometimes
        // less, so valleys differ in depth.
        double r = Hash.unit(Hash.mix(n ^ seed ^ 0x9A71D5L)), calm = 1 - MathUtil.smoothstep(0.32, 0.8, steep(n));
        double least = MathUtil.lerp(calm, 0, Math.min(cut, Math.max(0, shallowest(cut(n)) - bankCut(w))));
        double level = MathUtil.lerp(calm, Math.max(top - cut, MathUtil.lerp(Math.min(1, 0.45 + 0.9 * r), below, top)), MathUtil.lerp(0.15 + 0.55 * r, top - cut, top - least));
        // In calm country half a block above a whole level: far from flickering between two.
        if (calm > 0.5) {
            level = Math.floor(level) + 0.5;
            if (level > top) level -= 1;
        }
        // (Over a long steep drop it has cut itself a gorge from the edge back: less steep, and it does not begin all at once.)
        return Math.max(below, level - (1 - calm) * MathUtil.clamp(0.4 * (level - below - 22), 0, 9));
    }

    /** How far the water of a river of width w always lies below its land. */
    private static double bankCut(double w) {
        return 1.2 + 0.04 * w;
    }

    /**
     * How strong the valley of a river of width w is at node n: 0 none to speak of, the water a block or two below
     * the land; 1/2 an ordinary one, two to five blocks deep with a small floodplain; 1 a deep one, five to ten
     * blocks, with a broad floor and terraces. Nothing here is left to chance: it takes water, land that stands high
     * over the sea or the lake the river runs to, and a slope on the way there. (Streams between mountains 1/2:
     * there the slopes decide.)
     */
    private double vale(long n, double w) {
        Tile t = tile(n);
        int k = idx(n);
        float drive = t.vale[k];
        if (Float.isNaN(drive)) t.vale[k] = drive = (float) drive(n); // the same value whoever computes it
        double v = drive * (0.5 + 0.6 * MathUtil.smoothstep(2, 12, w));
        return MathUtil.lerp(MathUtil.smoothstep(0.34, 0.7, t.steep[k]) * (1 - MathUtil.smoothstep(8, 20, w)), MathUtil.clamp(v, 0, 1) * MathUtil.smoothstep(1.2, 4.5, w), 0.5);
    }

    /** What drives the rivers around node n to cut into their land. */
    private double drive(long n) {
        double land = ground(n), high = land - Math.max(EngineSettings.SEA_LEVEL - 1, lakeBelow(n));
        // How far the land falls within about two thousand blocks down the river, or until its lake.
        long at = n;
        for (int i = 0; i < 16; i++) {
            long d = next(at);
            if (d == NONE) break;
            at = d;
            if (ocean(d) || wetLakeAt(d) != null) break;
        }
        double fall = land - (ocean(at) ? EngineSettings.SEA_LEVEL - 1 : ground(at));
        // (High level country is cut deep as well, not only slopes; low plains by the sea never.)
        return 0.5 * MathUtil.smoothstep(2, 14, high) + 0.35 * MathUtil.smoothstep(14, 30, high) + 0.6 * MathUtil.smoothstep(1, 12, fall) + wise(n).lift[idx(n)];
    }

    /**
     * The same as the depth of the valley follows it: a river that has cut deep further up has done so here as well,
     * or it could not flow. (A weak place down the river held up all of the valley above it.) Cached.
     */
    private double cut(long n) {
        List<Long> path = new ArrayList<>();
        float v = 0;
        for (long cur = n; cur != NONE && wetLakeAt(cur) == null; cur = mainUpstream(cur)) {
            float c = tile(cur).cut[idx(cur)];
            if (!Float.isNaN(c)) {
                v = c;
                break;
            }
            path.add(cur);
        }
        for (int i = path.size() - 1; i >= 0; i--) {
            long m = path.get(i);
            v = (float) Math.max(vale(m, width(acc(m))), v - 0.012);
            tile(m).cut[idx(m)] = v; // the same value whoever computes it
        }
        return v;
    }

    /** The least and the greatest depth of such a valley, in blocks from the land down to the water. */
    private static double shallowest(double vale) {
        return vale < 0.5 ? 4 * vale : 2 + 6 * (vale - 0.5);
    }

    private static double deepest(double vale) {
        return vale < 0.5 ? 2 + 6 * vale : 5 + 10 * (vale - 0.5);
    }

    /**
     * How far the level floor of the valley reaches from the river's course on its left or right: as far as the
     * river's bends swing where the valley is strong, broader in soft rock and old quiet land than in hard rock and
     * young land, and seldom alike on both sides. Another river of about the same size keeps its own land. Cached.
     */
    private double floor(long n, boolean left) {
        Tile t = wise(n);
        int k = idx(n);
        float v = left ? t.floorL[k] : t.floorR[k];
        if (!Float.isNaN(v)) return v;
        double l = 0, r = 0, a = acc(n), w = width(a), x = nodeX(n), z = nodeZ(n);
        double wide = stream(n) != WATER ? 0 : MathUtil.smoothstep(0.25, 0.95, vale(n, w)) * (1 - MathUtil.smoothstep(0.34, 0.62, t.steep[k]));
        long d = next(n), m = mainUpstream(n);
        if (wide > 0 && d != NONE && m != NONE) {
            // (A river of middle size has mostly cut straight down: the sides of its valley follow every bend of it. Only
            // in soft rock, or when it is big, it has swept a broad floor.)
            wide *= (0.85 * bendSize(bendLength(w), w) + 0.5 * w + 6) * MathUtil.lerp(MathUtil.smoothstep(10, 22, w), 0.7 * MathUtil.smoothstep(0.42, 0.2, t.hard[k]), MathUtil.lerp(t.hard[k], 1.25, 0.65));
            // (Towards the sea the land is too low for a valley.)
            if (ocean(d)) wide *= 0.35;
            else if (next(d) != NONE && ocean(next(d))) wide *= 0.7;
            double tilt = MathUtil.clamp(1.7 * courseNoise.sample(x / 900 + 3.3, z / 900 - 77.1), -1, 1);
            l = Math.min(FLOOR, wide * (1 + 0.55 * tilt));
            r = Math.min(FLOOR, wide * (1 - 0.55 * tilt));
            long dd = next(d), mm = mainUpstream(m);
            double vx = nodeX(d) - nodeX(m), vz = nodeZ(d) - nodeZ(m);
            for (int i = -2; i <= 2; i++) {
                for (int j = -2; j <= 2; j++) {
                    long o = id(ni(n) + i, nj(n) + j);
                    if (o == n || o == d || o == m || o == dd || o == mm || ocean(o) || !runs(o) || 1.3 * acc(o) < a) continue;
                    double ox = nodeX(o) - x, oz = nodeZ(o) - z, most = Math.max(0, 0.42 * Math.hypot(ox, oz) - w);
                    if (vx * oz - vz * ox > 0) l = Math.min(l, most);
                    else r = Math.min(r, most);
                }
            }
        }
        t.floorL[k] = (float) l;
        t.floorR[k] = (float) r;
        return left ? (float) l : (float) r;
    }

    /** The widest that floor may be on one side, and the widest its terraces there. */
    private static final double FLOOR = 130, TERRACES = 80;

    /** The widest that the terraces of such a valley are on one side, all together. */
    private static double terraces(double vale, double floor) {
        return floor <= 0 ? 0 : MathUtil.smoothstep(0.52, 0.95, vale) * Math.min(TERRACES, 14 + 0.6 * floor);
    }

    /** How wet the country around a node is, 0 dry .. 1 marshy. */
    private double wetness(long n) {
        return MathUtil.smoothstep(0.2, 0.9, rain(n));
    }

    /** From 0 in a desert to 1 in meadows and forests: how well the banks here are held by grass. Up to 2 where the country is a swamp (see {@link #boggy}). */
    private double green(long n) {
        Tile t = wise(n);
        int k = idx(n);
        // (As the swamps of {@link Biomes}: warm, hardly above the sea, and wet, also by what the river itself gives: see {@link #moisten}.)
        double bog = MathUtil.smoothstep(7.5, 8.3, t.heat[k]) * MathUtil.smoothstep(0.6, 0.45, t.steep[k]);
        if (bog > 0) bog *= MathUtil.smoothstep(8, 6.5, surf(n) - EngineSettings.SEA_LEVEL);
        if (bog > 0) {
            double wet = Math.sqrt(Math.max(0, t.rain[k] - 0.12 - 0.5 * Math.max(0, t.steep[k] - 0.22)) / 1.25);
            wet += MathUtil.lerp(MathUtil.smoothstep(1.5, 12, 0.5 * width(acc(n))), 0.11, 0.3) * (1 - MathUtil.smoothstep(0.4, 0.6, wet));
            bog *= MathUtil.smoothstep(0.62, 0.66, wet);
        }
        return MathUtil.smoothstep(0.16, 0.56, moist(n)) + bog;
    }

    /**
     * How high the land beside a river stands over its water in a swamp, where it is {@code rise} elsewhere: a third of
     * it lies under water, up to a block deep. {@code green}: see {@link #green}.
     */
    private static double boggy(double rise, double green, double lie) {
        return green <= 1 ? rise : MathUtil.lerp(green - 1, rise, Math.min(rise, MathUtil.clamp(-0.2 + 1.5 * lie, -1.3, 1.2)));
    }

    /** How deep a river may run below its land here to keep its level. */
    private double incision(long n, double w) {
        Tile t = tile(n);
        int k = idx(n);
        double calm = 1 - MathUtil.smoothstep(0.32, 0.8, t.steep[k]);
        // (A brook has no strength for a deep cut: that would be a crack in the plain.)
        double strong = MathUtil.smoothstep(1.8, 4, w);
        // (A big river goes on cutting where it breaks through a range of hills: that is how it drains the land behind.)
        return MathUtil.lerp(Math.max(calm, MathUtil.smoothstep(8, 20, w)), 2, Math.max(0.7, deepest(cut(n)) - bankCut(w))) + 9 * t.plateau[k] * (0.3 + 0.7 * strong);
    }

    /** Known {acc, surface} of a node: from its tile, or from this solve if the tile was evicted. */
    private double[] known(long n, Map<Long, double[]> done) {
        Tile t = tile(n);
        int k = idx(n);
        float a = (float) FLOATS.getAcquire(t.acc, k);
        if (!Float.isNaN(a)) return new double[]{a, t.surf[k]};
        return done.get(n);
    }

    /**
     * Computes discharge and surface for n and everything above it (iterative post-order). Results
     * also stay in a local map, so a tile evicted from the cache mid-way loses nothing.
     */
    private double[] solve(long n, Map<Long, double[]> done) {
        ArrayDeque<Long> stack = new ArrayDeque<>();
        HashSet<Long> onStack = new HashSet<>();
        List<Long> ups = new ArrayList<>(8);
        stack.push(n);
        onStack.add(n);
        while (!stack.isEmpty()) {
            long cur = stack.peek();
            if (known(cur, done) != null) {
                stack.pop();
                onStack.remove(cur);
                continue;
            }
            ups.clear();
            upstream(cur, ups);
            boolean ready = true;
            for (long u : ups) {
                if (known(u, done) == null && !onStack.contains(u)) {
                    stack.push(u);
                    onStack.add(u);
                    ready = false;
                }
            }
            if (!ready) continue;
            double sum = runoff(cur);
            double upSurf = Double.MAX_VALUE;
            for (long u : ups) {
                double[] uk = known(u, done);
                if (uk == null) continue; // only on a cycle, which the rules should prevent
                sum += (float) uk[0];
                upSurf = Math.min(upSurf, (float) uk[1]);
            }
            double s;
            Lake wet = wetLakeAt(cur);
            if (wet != null) {
                // (The height the lake's water really has, or its outlet would start a block above it.)
                s = Math.min(Math.floor(wet.water) - 0.01, upSurf);
            } else {
                s = Math.min(Math.max(ground(cur) - bankCut(width(sum)), lakeBelow(cur)), upSurf);
            }
            float fs = (float) Math.max(EngineSettings.SEA_LEVEL - 1, s);
            float fa = (float) sum;
            done.put(cur, new double[]{fa, fs});
            Tile t = tile(cur);
            int k = idx(cur);
            t.surf[k] = fs;
            FLOATS.setRelease(t.acc, k, fa); // last: a reader that sees acc also sees surf
            stack.pop();
            onStack.remove(cur);
        }
        return known(n, done);
    }

    /** All nodes whose water flows directly into {@code n}. */
    private void upstream(long n, List<Long> out) {
        for (int d = 0; d < 8; d++) {
            long m = step(n, d);
            if (!ocean(m) && next(m) == n) out.add(m);
        }
    }

    // --------------------------------------------------------------- brooks

    /**
     * What runs at a node: WATER, a DRY bed or NOTHING. Once a channel has begun it goes on
     * downstream until it meets a bigger river, a lake or the sea, so the net has no loose ends;
     * where it leaves wet country for a desert its water may sink into the bed. Cached.
     */
    byte stream(long n) {
        Tile t = tile(n);
        int k = idx(n);
        byte s = t.stream[k];
        if (s == UNKNOWN) {
            s = makeStream(n);
            t.stream[k] = s; // the same value whoever computes it
        }
        return s;
    }

    boolean runs(long n) {
        return stream(n) != NOTHING;
    }

    private byte makeStream(long n) {
        if (ocean(n)) return NOTHING;
        double a = acc(n);
        if (a >= RIVER_MIN_ACC) return WATER;
        boolean channel = head(n, a);
        // (Less than RIVER_MIN_ACC gathers here, so there are few nodes above and this soon ends.)
        for (int d = 0; d < 8 && !channel; d++) {
            long m = step(n, d);
            channel = !ocean(m) && next(m) == n && runs(m);
        }
        if (!channel) return NOTHING;
        if (wetLakeAt(n) != null) return WATER;
        double arid = 1 - MathUtil.smoothstep(0.24, 0.42, moist(n));
        double lasts = RIVER_MIN_ACC * arid * (0.85 + 0.5 * courseNoise.sample(nodeX(n) / 900 + 71.3, nodeZ(n) / 900 - 15.8));
        return a < lasts ? DRY : WATER;
    }

    /**
     * Whether a channel begins at a node that gathers discharge a (less than a river's). Real
     * channel heads need less land above them the wetter the climate and the steeper the slope.
     * Ground water comes out at the foot of slopes, bogs and small lakes feed brooks too; water
     * sinks into the rock of plateaus. In dry country rare cloudbursts cut gullies: there the area
     * counts, not the rain of a year.
     */
    private boolean head(long n, double a) {
        long d = next(n);
        if (d == NONE) return false;
        if (wetLakeAt(n) != null) return a >= 3;
        double g = ground(n), x = nodeX(n), z = nodeZ(n), rain = rain(n), wet = wetness(n);
        double slope = Math.max(0, g - (ocean(d) ? EngineSettings.SEA_LEVEL : ground(d))) / Math.max(1, half(x, z, nodeX(d), nodeZ(d)));
        // Steeper than this there are only chutes of loose rock; water gathers at their foot.
        if (slope > 0.32) return false;
        double easy = MathUtil.clamp(StrictMath.pow(Math.max(slope, 0.004) / 0.04, -0.33), 0.62, 1.5)
                * (0.75 + 0.6 * Hash.unit(Hash.mix(n ^ seed ^ 0x5B200CL)));
        double need = 6.5 * easy * MathUtil.lerp(wet, 1.5, 0.8) * (1 + 0.6 * tile(n).plateau[idx(n)]);
        if (wet > 0.2) {
            double above = 0;
            for (int q = 0; q < 8; q++) {
                long m = step(n, q);
                if (!ocean(m) && next(m) == n) above = Math.max(above, (ground(m) - g) / Math.max(1, half(x, z, nodeX(m), nodeZ(m))));
            }
            if (above > 0.07 && above > 2.2 * slope) need *= 0.6; // a spring line
            else if (slope < 0.012 && wet > 0.7) need *= 0.7; // a bog
        }
        if (a >= Math.max(2.6, need)) return true;
        double arid = 1 - MathUtil.smoothstep(0.24, 0.40, moist(n));
        return arid > 0 && slope > 0.008 && a / rain >= MathUtil.lerp(arid, 60, 15) * easy;
    }

    // --------------------------------------------------------------- rivers

    /** Width of a river right at its source. */
    static final double SOURCE_WIDTH = 2.6;

    /** River width in blocks for a discharge. */
    static double width(double acc) {
        // (A brook is at least so wide that its water never breaks up on a slanting course.)
        return MathUtil.clamp(3 * StrictMath.pow(acc / RIVER_MIN_ACC, 0.48), 1.7, 150);
    }

    /**
     * Width of the channel at a node. A dry stream has a narrow gully where grass holds its banks; in the
     * desert nothing does, and the rare floods leave a broad flat bed.
     */
    private double bedWidth(long n, double acc) {
        double w = width(acc);
        // (Three to five blocks for the small ones: narrower, a brook looks like a ditch, and its water breaks up into single blocks.)
        if (acc >= RIVER_MIN_ACC || stream(n) != DRY) return Math.max(w, 2.6 + 0.48 * w);
        double bare = MathUtil.smoothstep(0.24, 0.06, moist(n));
        return Math.max(MathUtil.lerp(bare, 2.7, 3.8), MathUtil.lerp(bare, 1.15, 2) * w);
    }

    /** Water depth in the middle of the channel. */
    static double depth(double width) {
        if (width < 5) return MathUtil.lerp(MathUtil.clamp((width - 3.5) / 1.5, 0, 1), 0.35, 1.95); // brooks: a block or two
        return Math.min(9, 1.5 + 0.09 * width);
    }

    /** One smoothed piece of river around a node, as a short polyline. */
    static final class Piece {
        /** Segments of a piece that does not meander (half on each side of its node). */
        static final int K = 8;
        /** Banks keep the level of the water this many blocks upstream, so a drop never leaks. */
        static final double LAG = 3;
        /** Height of the bank over the water in rapids (over the water {@link #LAG} blocks upstream, so it holds). */
        static final double RAPIDS_BANK = 0.2;
        /** Number of segments; the node's half point is always at segs / 2. */
        final int segs;
        final double[] x, z, w;

        Piece() {
            this(K);
        }

        Piece(int segs) {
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
            power = new double[segs + 1];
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
        /** How strong the current is at each point (see {@link Hydrology#strength}). */
        final double[] power;
        /**
         * The valley around the river's bends, or null: at AXIS + 1 points of its middle line {@link #AT} numbers each:
         * x, z, the direction there (x, z), width of the floor to the left and right, of the terraces to the left and
         * right, depth below the land, how steep the sides are.
         */
        double[] axis;
        static final int AXIS = 12, AT = 10;
        /** How far the foot of its sides sways in and out at most, and how much of that each size of {@link Water#grain} makes. */
        double sway;
        final double[] mix = new double[GRAINS];

        /** Noise with grains about size blocks wide, by so much: a blend of the two sizes next to it (see {@link Hydrology#grains}). */
        void mix(double size, double by) {
            double l = Math.log(size) / Math.log(2) - FINEST;
            int i = Math.max(0, Math.min(GRAINS - 2, (int) l));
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
            double hill = MathUtil.clamp((land + 4 - highMost) / (VALLEY_CLIMB + 3 * w[segs / 2]), Math.min(steep, GENTLE), GENTLE);
            return 4 + (high <= highLeast ? Math.max(0, high) / GENTLE : highMost / GENTLE + (high - highLeast) / Math.max(1e-6, hill));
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
        private double[] stand;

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
            for (double level : stand) if (s >= level - 0.02) return level;
            return s;
        }

        private double waterAt(double tg) {
            return surface(tg, 0, true) - (tribToSea > 0 ? tribToSea * MathUtil.clamp((tg - 0.5) / (coastTg - 0.5), 0, 1) : 0);
        }

        /** Where on the piece (0..1) the river is after so many blocks. */
        private double tg(double l) {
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
                int least = i + 1 < stepAt.length && stepAt[i + 1] - stepAt[i] < 1 ? BENT : 0;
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
                if (past > 1 && past < 7 && stepAt[i] - stepAt[i - 1] < 1) more = Math.max(more, MathUtil.smoothstep(1, 2.5, past) * MathUtil.smoothstep(7, 4, past));
            }
            return 0.9 * more;
        }

        /** How many blocks along the river that place is. */
        double along(double tg) {
            int k = Math.min(segs - 1, Math.max(0, (int) (tg * segs)));
            return MathUtil.lerp(tg * segs - k, way[k], way[k + 1]);
        }

        /** How uneven its edges are: where it comes down in small falls the steps are unrest enough. */
        double frayed() {
            return stand == null ? 1 : 0.3;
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
                if (pool) wm *= 1 + POOL_SHORE;
                bx0[b] = x0;
                bz0[b] = z0;
                bx1[b] = x1;
                bz1[b] = z1;
                bw[b] = wm;
                double low = bank((double) k1 / segs);
                if (2 * k0 < segs && 2 * k1 >= segs) low = Math.min(low, beforeNode);
                bBank[b] = low;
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
        Profile pa, pb;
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
        /** How much each point belongs to the wet hollow around that source, 0..1, or null. */
        double[] seep;
        /** 1 where the spring has washed a niche with a steep back wall into its hill (see {@link Grotto}), else 0. */
        double niche;
        /** The spring that fills the pool: where it is (x, z) and which way its water falls (x, z), how far over the pool it comes out and over how many blocks to each side, or null. See {@link Hydrology#fount}. */
        int[] fount;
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
            return atMost(s, MathUtil.lerp(at - k, lakeCap[k], lakeCap[k + 1]), MathUtil.lerp(at - k, lakeFree[k], lakeFree[k + 1]));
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

        private double[] turned(Profile q, boolean above) {
            if (q.at.length == 0) return null;
            double[] by = new double[q.at.length];
            for (int i = 0; i < by.length; i++) {
                double tg = above ? q.at[i] - 0.5 : trib ? 0.5 + 0.5 * q.at[i] : 0.5 + q.at[i];
                if (tg < 0 || tg > 1) continue; // it lies in the next piece
                int k = Math.min(segs - 1, (int) (tg * segs));
                double vx = x[k + 1] - x[k], vz = z[k + 1] - z[k], wide = MathUtil.lerp(tg * segs - k, w[k], w[k + 1]);
                if (vx == 0 && vz == 0) continue;
                // (Of a great river only the middle part of the way: askew over all its width one end would lie far below the other.)
                by[i] = (Math.abs(vx) >= Math.abs(vz) ? vz / vx : -vx / vz) * Math.min(1, 12 / Math.max(1, wide));
            }
            return by;
        }

        /**
         * How many blocks a waterfall's lip lies back at this offset from the middle line (its sign is the
         * side): an uneven edge. By the offset alone, so that the water never climbs on its way down.
         */
        double lip(double u, double w) {
            if (slim) return 0;
            long s = pb.at.length > 0 ? pb.salt : pa.salt;
            // (A river falls as one sheet: its lip is a long easy line, not a comb. In a narrow one a single block set back tore it.)
            // (Each river has its own: one lip almost straight, the next one far back in places.)
            double each = Math.max(3.5, 0.45 * w); // (steeper than so, single blocks of water stood out of it)
            return MathUtil.smoothstep(4, 9, w) * Math.min(Math.min(1.7 + (0.04 + 0.26 * Hash.unit(Hash.mix(s + 501))) * w, 4.4), 0.75 * each) * wave(s + 500, u / each);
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
            return MathUtil.lerp(evenOut, Math.max(bank(tg), level), even(tg));
        }

        /** Blocks past the nearest lip along the river, negative above it. */
        double past(double tg) {
            double best = 1e9;
            for (int side = 0; side < 2; side++) {
                Profile p = side == 0 ? pa : pb;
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
        private double down(double tg) {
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
            // (Beside a small fall the bank comes down over the first half of the pool below it: dropping with the water it was a wall,
            // and half of it at once let the water out.)
            for (int i = 1; i < stand.length; i++) {
                double high = stand[i - 1], low = stand[i];
                if (s >= low - 0.02) return MathUtil.lerp(MathUtil.smoothstep(0, 0.5, (high - s) / Math.max(1e-6, high - low)), high, low);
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

    /**
     * How the water surface falls from one node to the next. Most of the way it slopes evenly
     * (in Minecraft: one-block steps, which flow as small rapids). Some links put most of their
     * drop into waterfalls instead: one fall, or several tiers with pools between them. On a wide
     * river the middle of the lip recedes upstream, so the fall is a horseshoe.
     */
    static final class Profile {
        private static final double[] NO_FALLS = new double[0];
        /** Upstream node of the link (two threads may build equal profiles: compare this). */
        final long node;
        /** Surface at the upstream node, drop spread evenly, link length in blocks, whole drop. */
        final double top, lin, len, drop;
        /** Falls: position along the link (0..1), height, pool depth and pool length. */
        final double[] at, height, poolDepth, poolLen;
        /** How far the middle of the lip recedes, within this half width of the channel. */
        final double horseshoe, horseHalf;
        /** Without falls: the surface at evenly spaced points of the link, or null for an even slope. */
        final double[] levels;
        /** How the water falls: in one sheet or over a ledge or two; over how many blocks above each lip. */
        static final int PLUNGE = 0, STAIR = 1;
        final int kind;
        final double[] run;
        private final double[][] ledges;
        final long salt;

        /** A link whose water follows its ground: level reaches and rapids. */
        Profile(long node, double len, double[] levels) {
            this.node = node;
            this.top = levels[0];
            this.len = Math.max(1, len);
            this.at = this.height = this.poolDepth = this.poolLen = NO_FALLS;
            this.lin = this.drop = levels[0] - levels[levels.length - 1];
            this.horseshoe = this.horseHalf = 0;
            this.levels = levels;
            this.kind = PLUNGE;
            this.run = NO_FALLS;
            this.ledges = null;
            this.salt = 0;
        }

        Profile(long node, double top, double drop, double len) {
            this(node, top, drop, len, NO_FALLS, NO_FALLS, 0, 0, PLUNGE, NO_FALLS, 0);
        }

        Profile(long node, double top, double drop, double len, double[] at, double[] height, double width, double horseshoe, int kind, double[] run, long salt) {
            this.node = node;
            this.kind = kind;
            this.run = run;
            this.ledges = new double[at.length][];
            // (A sheet of water is preceded by a sill or two, where the river gathers speed.)
            for (int i = 0; i < at.length; i++) {
                ledges[i] = kind == STAIR ? ledges(height[i], salt + 100 * i) : height[i] < 9 ? new double[]{0, 1 / height[i]}
                        : new double[]{0, 1 / height[i], 0.3 + 0.4 * Hash.unit(Hash.mix(salt + 100 * i)), 2 / height[i]};
            }
            this.salt = salt;
            this.top = top;
            this.len = Math.max(1, len);
            this.at = at;
            this.height = height;
            double falls = 0;
            this.poolDepth = new double[at.length];
            this.poolLen = new double[at.length];
            for (int i = 0; i < at.length; i++) {
                falls += height[i];
                poolDepth[i] = Math.min(Math.min(9, 1.5 + 0.3 * height[i]), 1.5 + 0.8 * width);
                poolLen[i] = Math.max(4, 0.5 * width + 3 + 0.12 * height[i]);
            }
            this.lin = drop - falls;
            this.drop = drop;
            this.horseshoe = horseshoe;
            this.horseHalf = width * 0.5;
            this.levels = null;
        }

        /** Share of fall i that lies behind the water this many blocks past its lip. */
        private double fallen(int i, double past) {
            if (past >= 0) return 1;
            double r = run[i];
            if (past <= -r) return 0;
            double f = 1 + past / r, done = 0;
            double[] l = ledges[i];
            for (int j = 0; j < l.length && f >= l[j]; j += 2) done = l[j + 1];
            return done;
        }

        /**
         * Ledges of unequal height and depth: where each begins (0..1 along the run) and what share has fallen by then.
         * (Few: a ledge for every four blocks was a flight of stairs. The rest falls sheer past the lip.)
         */
        private static double[] ledges(double height, long s) {
            int n = height < 9 ? 1 : height < 22 ? 2 : 3;
            double[] l = new double[2 * n];
            double all = 0, wide = 0;
            for (int j = 0; j < n; j++) {
                l[2 * j] = wide;
                wide += 0.4 + 1.2 * Hash.unit(Hash.mix(s + 60 + j));
                l[2 * j + 1] = all += 0.35 + 1.3 * Hash.unit(Hash.mix(s + 40 + j));
            }
            all /= 0.3 + 0.15 * Hash.unit(Hash.mix(s + 90)); // what the ledges take of the whole height
            for (int j = 0; j < n; j++) {
                l[2 * j] /= wide;
                l[2 * j + 1] /= all;
            }
            return l;
        }

        /**
         * The level of the land beside the falls, side blocks from the water: each comes down over a stretch as
         * long as it is high. Beside a high fall the sides are wider too, a ravine instead of a slit, with buttresses that
         * stand out and clefts between them (0..1). (Its ledges are the layers of the rock: see {@link Hydrology#byFall}.)
         */
        double eased(double tau, double beyond, double side, double crag, double cleft, double[] turn, double u) {
            // (Next to a fall the river may follow its ground: there is nothing to ease.)
            if (levels != null) return surface(tau, 0, false, Math.max(0, -beyond));
            double s = top - lin * MathUtil.clamp(tau, 0, 1);
            for (int i = 0; i < at.length; i++) {
                double past = (tau - at[i]) * len + beyond + turn[i] * u;
                double soft = MathUtil.smoothstep(0.6, (4.5 + 3 * crag + 0.5 * Math.max(0, height[i] - 7)) * (0.55 + 0.9 * cleft), side);
                double over = Math.max(2.5 + (2 + 0.2 * height[i]) * (0.4 + crag), soft * Math.min((1.15 * height[i] + 5) * (0.7 + 0.6 * cleft), (1 - at[i]) * len + 38));
                s -= height[i] * MathUtil.clamp(past / over, 0, 1);
            }
            return s;
        }

        /** Half width of the water at tau: an uneven basin under each fall. */
        double basin(double tau, double half, double rough) {
            double more = 0;
            for (int i = 0; i < at.length; i++) {
                double past = (MathUtil.clamp(tau, 0, 1) - at[i]) * len - 2.5, l = 6 + 0.25 * Math.min(24, height[i]) + 1.2 * half;
                // (Closed again before the next lip: over the edge of a whole pool the water came down as a box.)
                if (i + 1 < at.length) l = Math.min(l, (at[i + 1] - at[i]) * len - 5);
                if (past <= 0 || past >= l) continue;
                double r = 2 * past / l - 1;
                // (Narrow right under the fall, where the rock beside it comes down to the water, and widest further on.)
                // (Its edge runs along whole blocks of rock: along a smooth line the high rock over it was one flat wall.)
                // (A bowl the falling water has worn, broader than itself: as wide as the river it looked like a slot.)
                more = Math.max(more, Math.min(5.5, 0.9 + 0.13 * height[i] + 0.22 * half) * (0.55 + 0.9 * rough) * Math.sqrt(1 - r * r) * MathUtil.smoothstep(-0.12, 0.3, past / l));
            }
            return half + more;
        }

        /** Surface at tau (0..1), d blocks from the middle; lag looks that many blocks upstream. */
        double surface(double tau, double d, boolean channel, double lag) {
            return surface(tau, d, channel, lag, 0, null, 0);
        }

        double surface(double tau, double d, boolean channel, double lag, double back, double[] turn, double u) {
            tau = MathUtil.clamp(tau - lag / len, 0, 1);
            if (levels != null) {
                double f = tau * (levels.length - 1);
                int i = Math.min(levels.length - 2, (int) f);
                return MathUtil.lerp(f - i, levels[i], levels[i + 1]);
            }
            double s = top - lin * tau;
            double shift = channel ? recede(d) + back : 0;
            for (int i = 0; i < at.length; i++) {
                double past = (tau - at[i]) * len + shift + (turn == null ? 0 : turn[i] * u); // blocks past the lip
                s -= height[i] * fallen(i, past);
            }
            return s;
        }

        double even(double tau) {
            return top - drop * MathUtil.clamp(tau, 0, 1);
        }

        double pool(double tau, double d, double[] turn, double u) {
            double extra = 0, shift = recede(d);
            for (int i = 0; i < at.length; i++) {
                double past = (MathUtil.clamp(tau, 0, 1) - at[i]) * len + shift + turn[i] * u;
                if (past <= 0 || past >= poolLen[i]) continue;
                double r = past / poolLen[i];
                extra += poolDepth[i] * (1 - r * r) * (1 - r * r);
            }
            return extra;
        }

        int falls() {
            return at.length;
        }

        /**
         * The same way down, but ending at another level: a tributary meets its river at the
         * height the river has there, not at the height of the river's next node, and is down
         * at it room blocks before its own end (it must not run along the river's bank high above).
         */
        Profile endingAt(double level, double room) {
            double end = Math.min(level, top), was = top - surface(1, 0, false, 0), now = top - end;
            if (now < 0.05 && was < 0.05) return this;
            double part = 1 - Math.min(0.4, room / len); // of the link, before it is down
            if (was > 0.5) {
                double s = now / was;
                if (levels == null) {
                    double[] hs = new double[height.length];
                    for (int i = 0; i < hs.length; i++) hs[i] = height[i] * s;
                    return new Profile(node, top, drop * s, len, at, hs, 2 * horseHalf, horseshoe, kind, run, salt);
                }
                double[] l = new double[33];
                for (int i = 0; i <= 32; i++) l[i] = top - (top - surface(i / 32.0 / part, 0, false, 0)) * s;
                return new Profile(node, len, l);
            }
            // It was level: it comes down in rapids over its last part.
            double[] l = new double[33];
            double from = Math.max(0, part - Math.max(24, 6 * now) / len);
            for (int i = 0; i <= 32; i++) l[i] = top - now * MathUtil.smoothstep(from, part, i / 32.0);
            return new Profile(node, len, l);
        }

        /**
         * The same way down, but its first part runs over the ground there: want[i] is the level the
         * land asks for at point i of 32, or NaN. The water never climbs, and joins the old way by the last of them.
         */
        Profile along(double[] want) {
            int last = 0;
            while (last < 32 && !Double.isNaN(want[last])) last++;
            double[] l = new double[33];
            double least = surface(last / 32.0, 0, false, 0), before = Double.MAX_VALUE;
            for (int i = 0; i <= 32; i++) {
                l[i] = surface(i / 32.0, 0, false, 0);
                if (i >= last) continue;
                l[i] = MathUtil.lerp(MathUtil.smoothstep(0.35 * last, last, i), want[i], l[i]);
                before = l[i] = Math.max(least, Math.min(before, l[i]));
            }
            return new Profile(node, len, l);
        }

        private double recede(double d) {
            if (horseshoe == 0 || d >= horseHalf) return 0;
            double r = d / horseHalf;
            return horseshoe * (1 - r * r);
        }
    }

    /** Profile of the link from n to its downstream node. Cached. */
    Profile profile(long n) {
        Tile t = tile(n);
        int k = idx(n);
        Profile p = t.profile[k];
        if (p == null) {
            p = makeProfile(n);
            t.profile[k] = p; // final fields: safe to publish without a barrier
        }
        return p;
    }

    private static final Profile NO_FALL = new Profile(NONE, 0, 0, 1);

    private Profile makeProfile(long n) {
        Profile fall = fall(n);
        if (fall != null) return fall;
        long down = next(n);
        double sN = surf(n);
        boolean intoSea = ocean(down);
        double sD = intoSea ? EngineSettings.SEA_LEVEL - 1 : surf(down);
        double dx = nodeX(down) - nodeX(n), dz = nodeZ(down) - nodeZ(n), len = Math.sqrt(dx * dx + dz * dz);
        double drop = Math.max(0, sN - sD);
        return drop < 0.01 || intoSea ? new Profile(n, sN, drop, len) : rapids(n, down, sN, sD, len);
    }

    /** The link from n as a waterfall, or null when it has none. Cached. */
    private Profile fall(long n) {
        Tile t = tile(n);
        int k = idx(n);
        Profile p = t.fall[k];
        if (p == null) {
            p = makeFall(n);
            t.fall[k] = p; // final fields: safe to publish without a barrier
        }
        return p == NO_FALL ? null : p;
    }

    private Profile makeFall(long n) {
        long down = next(n);
        if (down == NONE) return NO_FALL;
        double sN = surf(n);
        boolean intoSea = ocean(down);
        double sD = intoSea ? EngineSettings.SEA_LEVEL - 1 : surf(down);
        double nx = nodeX(n), nz = nodeZ(n), dx = nodeX(down) - nx, dz = nodeZ(down) - nz;
        double len = Math.sqrt(dx * dx + dz * dz);
        double drop = Math.max(0, sN - sD);
        // (The gullies of dry country come down in steps, without cliffs.)
        if (drop < 5 || intoSea || stream(n) == DRY || wetLakeAt(n) != null || wetLakeAt(down) != null) return NO_FALL;

        long hash = Hash.mix(n ^ seed ^ 0x5EEDFA11L);
        double r1 = Hash.unit(hash), r2 = Hash.unit(Hash.mix(hash + 1)), r3 = Hash.unit(Hash.mix(hash + 2));
        double r4 = Hash.unit(Hash.mix(hash + 3)), r5 = Hash.unit(Hash.mix(hash + 4));
        double a = acc(n), w = width(a);
        double plat = tile(n).plateau[idx(n)];
        // Most steep links stay rapids; the bigger the drop, the likelier a fall. Plateau edges
        // (resistant caprock) and big rivers fall more often.
        // Where ice lay the side valleys hang above the main one.
        boolean trib = !isMainUpstream(n, down, a);
        double chance = 0.14 + 0.6 * MathUtil.clamp((drop - 6) / 40, 0, 1) + 0.3 * plat + 0.1 * MathUtil.clamp((w - 8) / 40, 0, 1)
                + (trib ? 0.3 : 0.12) * wise(n).ice[idx(n)];
        if (w < 3) chance *= 0.6; // brooks mostly tumble down over stones
        if (r1 >= 1.5 * chance || Boolean.getBoolean("tellus.noFalls")) return NO_FALL;

        // The ground along the link, lowest of the middle line and both banks. Water above a fall
        // keeps its level longer, so a fall only goes where the ground holds that water.
        double lEff = len, nearM = 0, steepM = 1;
        if (trib) {
            // A tributary of a deeper valley (a hanging valley) also has to stay above the main
            // valley's wall, so it falls where it reaches that wall.
            long after = next(down);
            double mx = 0, mz = 0;
            if (after != NONE) {
                mx = nodeX(after) - nodeX(down);
                mz = nodeZ(after) - nodeZ(down);
            }
            double ml = Math.sqrt(mx * mx + mz * mz);
            double sin = ml == 0 ? 1 : Math.abs(dx * mz - dz * mx) / (len * ml);
            lEff = len * Math.max(0.35, sin);
            double wM = width(acc(down));
            steepM = steep(down);
            nearM = wM * 0.5 + MathUtil.clamp(wM * 0.6, 2, 70) / (1 + 2 * steepM) + 4;
        }
        final int samples = 24;
        double[] allowed = new double[samples + 1], land = new double[samples + 1];
        double ux = dx / len, uz = dz / len, side = w * 0.5 + 4;
        TerrainEngine.Column c = new TerrainEngine.Column();
        for (int j = 0; j <= samples; j++) {
            double tau = j / (double) samples;
            double px = nx + dx * tau, pz = nz + dz * tau;
            // The banks must hold the water (the channel itself is cut or filled to its bed).
            double ground = Math.min(groundAt(px - uz * side, pz + ux * side, c), groundAt(px + uz * side, pz - ux * side, c));
            if (trib) ground = Math.min(ground, sD + 1 + Math.max(0, (1 - tau) * lEff - nearM) * steepM);
            land[j] = ground;
            // At most a low natural levee above the banks, or no higher than the even slope.
            allowed[j] = Math.max(ground + 1, sN - drop * tau);
        }

        // The place decides with chance: a sudden step of the land makes a fall likely, an even slope rapids.
        // Mountains have more of them than lowlands, wet country more than dry.
        double step = 0;
        for (int j = 3; j <= samples; j++) step = Math.max(step, land[j - 3] - land[j]);
        engine.climate().sample(nx, nz, c);
        double place = 0.45 + 0.85 * MathUtil.clamp(step / Math.max(5, 0.6 * drop), 0, 1) + 0.25 * MathUtil.smoothstep(0.3, 1, steep(n))
                - 0.2 * MathUtil.smoothstep(40, 5, sN - EngineSettings.SEA_LEVEL) + 0.4 * (MathUtil.clamp(c.humidity, 0.1, 0.8) - 0.45);
        if (r1 >= chance * Math.min(1.5, place)) return NO_FALL;

        int tiers = w < 14 && drop * 0.75 >= 24 && r3 < 0.45 ? 2 + (int) (r4 * 3) : 1;
        double[] at = placeFalls(tiers, drop, sN, len, trib, steepM, r2, r5, allowed, samples);
        if (at == null && tiers > 1) at = placeFalls(1, drop, sN, len, trib, steepM, r2, r5, allowed, samples);
        if (at == null) return NO_FALL;
        double[] height = new double[at.length];
        java.util.Arrays.fill(height, lastFallHeight(at.length, drop, sN, len, trib, steepM, r5, allowed, samples));
        return shaped(n, sN, drop, len, w, MathUtil.clamp(Math.max(plat, step / height[0] - 0.2), 0, 1), at, height, allowed, hash);
    }

    /**
     * What kind of waterfall it is, by chance: one sheet of water, ledges or a slope of rock. Over a cliff
     * (cliff: 0..1) and in a wide river it is one fall; down a mere slope the river comes in a chain of small
     * unequal ones, so that no wall has to be cut for it. The water is never higher than the ground holds.
     */
    private Profile shaped(long n, double top, double drop, double len, double w, double cliff, double[] at, double[] height, double[] allowed, long hash) {
        double r6 = Hash.unit(Hash.mix(hash + 5)), r7 = Hash.unit(Hash.mix(hash + 6)), r8 = Hash.unit(Hash.mix(hash + 7));
        int had = at.length, m = had;
        double all = 0;
        for (double v : height) all += v;
        boolean wide = w >= 14, sheer = cliff > 0.7;
        if (had == 1 && !wide) {
            if (!sheer) m = (int) MathUtil.clamp(Math.ceil(all / (10 + 5 * r7)), 1, 4); // (up to nine of them were a ladder)
            else if (all >= 14 && r6 < 0.5) m = 2 + (int) (r7 * Math.min(3, all / 9));
        }
        if (had > 1) {
            double[] hs = unequal(m, all, hash);
            java.util.Arrays.sort(hs);
            for (int i = 0; i < m; i++) height[i] = hs[m - 1 - i];
        }
        // A chain of falls lies above the lip that was found, or as little below it as the land allows; where
        // there is no room for it, a shorter one.
        for (; had == 1 && m > 1 && at.length == 1; m--) {
            double[] hs = unequal(m, all, hash), as = new double[m];
            double needs = 0;
            for (int i = 1; i < m; i++) needs += 4 + 0.5 * w + (sheer ? 0.35 : 0.9) * hs[i] + 7 * Hash.unit(Hash.mix(hash + 30 + i));
            for (int go = 0; go < 10 && at.length == 1; go++) {
                double fit = go < 5 ? 1 : 0.7;
                as[m - 1] = at[0] + go % 5 * 0.25 * fit * needs / len;
                for (int i = m - 1; i > 0; i--) as[i - 1] = as[i] - fit * (4 + 0.5 * w + (sheer ? 0.35 : 0.9) * hs[i] + 7 * Hash.unit(Hash.mix(hash + 30 + i))) / len;
                if (as[0] * len < 6 || (1 - as[m - 1]) * len < 14 || !holds(top, drop - all, as, hs, allowed, allowed.length - 1)) continue;
                at = as;
                height = hs;
            }
        }
        double tall = 0;
        for (double v : height) tall = Math.max(tall, v);
        // A sheet of water suits wide rivers and cliffs.
        double sheet = MathUtil.clamp(0.35 + 0.35 * cliff + 0.35 * MathUtil.smoothstep(6, 14, w), 0, 1);
        int kind = wide || tall >= 34 || tall < 6 || at.length > 1 || r8 < sheet ? Profile.PLUNGE : Profile.STAIR;
        double[] run = new double[at.length];
        for (int i = 0; i < run.length; i++) {
            double room = (i == 0 ? at[0] : at[i] - at[i - 1]) * len - 5;
            run[i] = Math.min(room, kind == Profile.PLUNGE ? height[i] < 5 || w < 3 || w >= 7 || at.length > 1 ? 0 : 5 + 0.25 * w + 5 * r7
                    // (Each ledge deep enough for a pool of some blocks. Steeper than one in four as a whole, or it would be no fall but rapids.)
                    : (height[i] < 9 ? 1 : height[i] < 22 ? 2 : 3) * (3.5 + 2 * r7 + 0.2 * w));
            if (run[i] < 3) run[i] = 0.01;
        }
        // The lip of a wide river lies back a little in its middle.
        double horseshoe = at.length == 1 ? (0.06 + 0.14 * r6) * w * MathUtil.smoothstep(7, 12, w) : 0;
        return new Profile(n, top, drop, len, at, height, w, horseshoe, kind, run, hash);
    }

    /**
     * How the water comes down a link without a waterfall: it keeps its level while the banks hold
     * it, falls with the ground, and has reached the level below by the end.
     */
    private Profile rapids(long n, long down, double sN, double sD, double len) {
        final int parts = 16;
        double[] cq = new double[2];
        coursePoint(n, cq);
        double ax = cq[0], az = cq[1];
        coursePoint(down, cq);
        double dx = cq[0] - ax, dz = cq[1] - az, l = Math.max(1, Math.sqrt(dx * dx + dz * dz));
        double side = width(acc(n)) * 0.5 + 4, ux = dx / l * side, uz = dz / l * side;
        // In calm country the river comes down in one go, once it has begun; in the mountains, and
        // where it falls far, it follows its slope.
        double w = width(acc(n)), drop = sN - sD;
        boolean calm = steep(n) < 0.55 && drop < 0.12 * len;
        // (In calm country a block in nine or so: each of its steps has room for a slide, see Piece.slide.)
        double rate = Math.max(calm ? MathUtil.clamp(0.13 - 0.001 * w, 0.09, 0.125) : MathUtil.clamp(0.32 - 0.005 * w, 0.16, 0.3), (calm ? 1.5 : 1.25) * drop / len);
        double end = 0.6 + 0.4 * Hash.unit(Hash.mix(n ^ seed ^ 0x4A91D5L));
        // Out of a lake the river keeps the lake's level up to the shore, halfway down the link: a
        // lower channel out in the lake would need banks of its own there, a spit in the water.
        boolean outlet = wetLakeAt(n) != null && wetLakeAt(down) == null;
        if (outlet) {
            rate = Math.max(rate, 2.6 * drop / len);
            end = 1;
        }
        // A tributary comes down the side of its river's valley and then crosses the floodplain; at
        // the level of the land around it would hang over the valley.
        boolean joins = mainUpstream(down) != n;
        double wD = width(acc(down)), foot = wD * 0.5 + floodplain(wD, Math.min(0.75, steep(down)), wetness(down));
        long after = next(down);
        if (joins && after != NONE) {
            coursePoint(after, cq);
            foot = Math.max(foot, Math.min(0.8 * len, valleyFoot(down, (cq[0] - ax - dx) * -dz + (cq[1] - az - dz) * dx > 0)));
        }
        double fillN = sediment(n), fillD = sediment(down);
        boolean filled = fillN > Double.NEGATIVE_INFINITY && fillD > Double.NEGATIVE_INFINITY;
        TerrainEngine.Column c = new TerrainEngine.Column();
        List<double[]> valleys = valleysBeside(n, down);
        double[] lv = new double[parts + 1];
        lv[0] = sN;
        for (int j = 1; j <= parts; j++) {
            double tau = j / (double) parts, px = ax + dx * tau, pz = az + dz * tau;
            double ground = Math.min(groundAt(px - uz, pz + ux, c), groundAt(px + uz, pz - ux, c));
            if (filled) ground = Math.max(ground, MathUtil.lerp(tau, fillN, fillD));
            if (joins) {
                double up = Math.max(0, (1 - tau) * len - foot);
                ground = Math.min(ground, sD + 1 + up * Math.max(0.1, (ground - sD - 1) / (VALLEY_CLIMB + 3 * wD)));
            }
            // Where the valley of a bigger river has cut the land away, the stream comes down its side.
            for (double[] v : valleys) {
                double vx = v[2] - v[0], vz = v[3] - v[1];
                double t = MathUtil.clamp(((px - v[0]) * vx + (pz - v[1]) * vz) / Math.max(1, vx * vx + vz * vz), 0, 1);
                double ox = px - v[0] - t * vx, oz = pz - v[1] - t * vz;
                double level = MathUtil.lerp(t, v[4], v[5]), out = Math.max(0, Math.hypot(ox, oz) - (vx * oz - vz * ox > 0 ? v[6] : v[9]));
                if (level < ground - 1) ground = Math.min(ground, level + 1 + out * Math.max(v[7], (ground - level - 1) / v[8]));
            }
            double s = Math.min(Math.max(sD, ground - 1), sD + rate * Math.max(0, end - tau) * len);
            if (calm && lv[j - 1] < sN - 0.01) s = sD;
            if (outlet) s = tau < 0.55 ? sN : Math.max(s, sD + (sN - sD) * Math.max(0, 0.9 - tau) / 0.35);
            // Not all at once either: rapids, not a fall. (But where the land falls away faster, the
            // water goes down with it, or it would run on along a dam.)
            double step = Math.max(rate, Math.min(0.9, (lv[j - 1] - ground) * parts / len)) * len / parts;
            lv[j] = Math.max(Math.min(lv[j - 1], s), lv[j - 1] - step);
        }
        lv[parts] = sD;
        if (!calm && !outlet && drop > 0.2 * len) evenOut(lv, Math.min(9, 0.25 * drop));
        return new Profile(n, len, lv);
    }

    /**
     * Makes a steep way down as even as it can be when the water may lie up to {@code most} blocks deeper in the land:
     * a mountain brook wears back the edge it falls over. (Level to the brink of a slope and then all at once, it was a ladder.)
     */
    private static void evenOut(double[] lv, double most) {
        double[] land = lv.clone();
        for (int turn = 0; turn < 60; turn++) {
            for (int j = 1; j < lv.length - 1; j++) lv[j] = Math.min(land[j], Math.max(land[j] - most, 0.5 * (lv[j - 1] + lv[j + 1])));
        }
    }

    /**
     * Bigger rivers beside the link from n: for each its course (x, z, x, z), its level at both ends,
     * how far its valley floor reaches to the left, how the valley's side rises (at least this
     * steep; up to the land within so many blocks), and how far the floor reaches to the right.
     */
    private List<double[]> valleysBeside(long n, long down) {
        List<double[]> out = new ArrayList<>(4);
        double a = acc(n);
        double[] p = new double[2], q = new double[2];
        int i0 = Math.min(ni(n), ni(down)) - 1, i1 = Math.max(ni(n), ni(down)) + 1, j0 = Math.min(nj(n), nj(down)) - 1, j1 = Math.max(nj(n), nj(down)) + 1;
        for (int i = i0; i <= i1; i++) {
            for (int j = j0; j <= j1; j++) {
                long m = id(i, j);
                if (m == n || ocean(m) || wetLakeAt(m) != null) continue;
                double am = acc(m);
                if (am <= 1.3 * a || !runs(m)) continue;
                long d = next(m);
                if (d == NONE) continue;
                coursePoint(m, p);
                coursePoint(d, q);
                double w = width(am);
                out.add(new double[]{p[0], p[1], q[0], q[1], surf(m), ocean(d) ? EngineSettings.SEA_LEVEL - 1 : surf(d),
                        valleyFoot(m, true), steep(m), VALLEY_CLIMB + 3 * w, valleyFoot(m, false)});
            }
        }
        return out;
    }

    /** All river pieces that may affect the block box [x0..x1] x [z0..z1]. */
    List<Piece> collect(int x0, int z0, int x1, int z1) {
        List<Piece> out = new ArrayList<>();
        forEachRiver(x0 - REACH, z0 - REACH, x1 + REACH, z1 + REACH, p -> {
            if (p.maxX >= x0 - p.reach && p.minX <= x1 + p.reach && p.maxZ >= z0 - p.reach && p.minZ <= z1 + p.reach) {
                out.add(p);
            }
        });
        return out;
    }

    /**
     * The river around node n: from halfway to its main upstream node, through n, to halfway to
     * its downstream node (a quadratic curve, so pieces join smoothly). A tributary runs all the
     * way into its junction. Under a lake there is no piece.
     */
    private Piece piece(long n, double a) {
        long down = next(n);
        if (down == NONE) return null;

        // Geometry runs through the moved nodes (see coursePoint), the water through the lattice.
        double[] cq = new double[2];
        coursePoint(n, cq);
        double cx = cq[0], cz = cq[1];
        coursePoint(down, cq);
        double dx = cq[0], dz = cq[1];
        long main = mainUpstream(n);
        double mx = cx, mz = cz;
        if (main != NONE) {
            coursePoint(main, cq);
            mx = cq[0];
            mz = cq[1];
        }
        double mainAcc = main == NONE ? -1 : acc(main);
        // Above its source a river has a dry head: a hollow that climbs towards the node the most
        // water comes from, fading out on the slope. The water only appears at the source.
        long up = NONE;
        Profile head = null;
        double upX = cx, upZ = cz;
        if (main == NONE && wetLakeAt(n) == null) {
            double upAcc = -1;
            for (int d = 0; d < 8; d++) {
                long m = step(n, d);
                if (ocean(m) || next(m) != n) continue;
                double ua = acc(m);
                if (ua > upAcc || (ua == upAcc && m < up)) {
                    upAcc = ua;
                    up = m;
                }
            }
            if (up != NONE) {
                Profile own = profile(n);
                coursePoint(up, cq);
                upX = cq[0];
                upZ = cq[1];
                double linkLen = half(cx, cz, upX, upZ);
                // The hollow's floor halfway up the link: just under the ground there.
                double floorMid = (h(up) + h(n)) * 0.5 - 1.5;
                if (floorMid > own.top + 1.5) {
                    double drop = 2 * (floorMid - own.top);
                    head = new Profile(up, own.top + drop, drop, linkLen);
                } else {
                    up = NONE;
                }
            }
        }
        double ax = main != NONE ? (cx + mx) * 0.5 : up != NONE ? (cx + upX) * 0.5 : cx;
        double az = main != NONE ? (cz + mz) * 0.5 : up != NONE ? (cz + upZ) * 0.5 : cz;
        boolean intoSea = ocean(down);
        boolean isMain = !intoSea && isMainUpstream(n, down, a);
        double bx = isMain ? (cx + dx) * 0.5 : dx;
        double bz = isMain ? (cz + dz) * 0.5 : dz;

        boolean dry = stream(n) == DRY;
        double wN = bedWidth(n, a);
        double downW = intoSea ? wN : bedWidth(down, acc(down));
        // At its source a river starts as a trickle and widens, instead of ending in a round tip.
        double wA = main == NONE ? dry ? 2.2 : SOURCE_WIDTH : (bedWidth(main, mainAcc) + wN) * 0.5;
        double wB = isMain ? (wN + downW) * 0.5 : wN;
        if (main == NONE) wN = Math.max(dry ? 2.6 : SOURCE_WIDTH, wN * 0.6); // smaller at the source
        // An estuary opens towards the sea like a funnel.
        Mouth mouth = intoSea ? mouth(n) : null;
        if (mouth != null && !mouth.delta) {
            // Already wide where it meets the coast, wider still out in the sea.
            double atCoast = wN * mouth.funnel + 10;
            double len = Math.sqrt((dx - cx) * (dx - cx) + (dz - cz) * (dz - cz));
            wB = Math.min(atCoast * 3, wN + (atCoast - wN) * len / Math.max(20, mouth.coast));
        }
        if (intoSea && mouth == null) {
            // A stream spreads out where it crosses the beach.
            wB = wN * 2 + 4;
        }
        if (mouth != null && mouth.delta) {
            // The river ends where it splits into the channels of its delta.
            bx = mouth.apexX;
            bz = mouth.apexZ;
        }

        long hash = Hash.mix(n ^ seed ^ 0x3EA7DE55L);
        // The smooth course: a cubic from half point to half point, pulled towards the node (the
        // same curve as the quadratic through them, so neighbouring pieces meet smoothly). A
        // tributary runs into the bigger river's real channel instead of to its node, arriving at
        // a slant downstream, as rivers join in nature.
        double[] cp = {ax, az, ax + (cx - ax) * 2 / 3, az + (cz - az) * 2 / 3, bx + (cx - bx) * 2 / 3, bz + (cz - bz) * 2 / 3, bx, bz};
        // A wide river cannot turn on the spot: where the curve would bend tighter than about one
        // and a half widths at the node, its handles shorten, which spreads the turn along the
        // piece (same ends, same directions there, so neighbours still meet smoothly).
        {
            double vx = bx - ax, vz = bz - az, ux = 2 * (ax - 2 * cx + bx), uz = 2 * (az - 2 * cz + bz);
            double sp = Math.hypot(vx, vz);
            double radius = sp < 1e-9 ? 0 : sp * sp * sp / Math.max(1e-9, Math.abs(vx * uz - vz * ux));
            double need = 1.6 * Math.max(wN, wB);
            if (radius < need) {
                double lam = MathUtil.lerp(MathUtil.clamp(radius / need, 0, 1), 0.6, 1);
                cp[2] = ax + (cx - ax) * 2 / 3 * lam;
                cp[3] = az + (cz - az) * 2 / 3 * lam;
                cp[4] = bx + (cx - bx) * 2 / 3 * lam;
                cp[5] = bz + (cz - bz) * 2 / 3 * lam;
            }
        }
        boolean joins = false;
        double joinLevel = 0, joinRoom = 0;
        Piece river = null;
        if (!isMain && !intoSea) {
            Piece into = cachedPiece(down);
            double[] j = into == null ? null : junction(into, cx, cz, wN, surf(n), wetness(n), Hash.mix(hash + 7));
            if (j != null) {
                // Its river may already pass between the node and that place: then it joins there,
                // instead of crossing the river to come in from the other bank.
                long above = mainUpstream(down);
                Piece higher = above == NONE ? null : cachedPiece(above);
                if (higher != null && crosses(higher, new Course(new double[]{ax, az, cp[2], cp[3], j[0], j[1], j[2], j[3]}))) {
                    double[] sooner = junction(higher, cx, cz, wN, surf(n), wetness(n), Hash.mix(hash + 7));
                    if (sooner != null && higher.surface(sooner[4], 0, false) <= surf(n) + 2) {
                        j = sooner;
                        into = higher;
                    }
                }
            }
            if (j != null) {
                cp[4] = j[0];
                cp[5] = j[1];
                cp[6] = bx = j[2];
                cp[7] = bz = j[3];
                joins = true;
                river = into;
                joinLevel = into.surface(j[4], 0, false);
                joinRoom = 0.5 * into.w[(int) (j[4] * into.segs)] + 5;
            }
        }
        Course course = new Course(cp);

        Profile pa = main != NONE ? profile(main) : head, pb = profile(n);
        if (joins) pb = pb.endingAt(joinLevel, joinRoom);
        double st = steep(n);
        double lenA = half(ax, az, cx, cz), lenB = half(cx, cz, bx, bz);
        // How much each half meanders: the half before the node lies on the link from the main
        // upstream node, the half after it on the link downstream.
        double omegaA = main == NONE ? 0 : meander(pa, st, (wA + wN) * 0.5, lenA, Hash.mix(hash + 1));
        // Into the sea too: no straight ditch across the coast (a bit calmer there).
        double omegaB = meander(pb, st, (wN + wB) * 0.5, lenB, Hash.mix(hash + 2)) * (intoSea ? 0.7 : 1);
        // Gullies are nearly straight.
        if (dry) {
            omegaA *= 0.55;
            omegaB *= 0.55;
        }
        // Where the river has room for its long bends, small loops on top of them are flatter.
        double free = 1 - 0.35 * MathUtil.smoothstep(4, 8, wN) * (room(n, true) + room(n, false));
        // (And no two reaches wind alike.)
        double least = MathUtil.lerp(MathUtil.smoothstep(4, 6, wN), 0.75, 0.5);
        omegaA *= free * MathUtil.lerp(mood((ax + cx) * 0.5, (az + cz) * 0.5), least, 1.4) * (0.85 + 0.4 * Hash.unit(Hash.mix(hash + 31)));
        omegaB *= free * MathUtil.lerp(mood((cx + bx) * 0.5, (cz + bz) * 0.5), least, 1.4) * (0.85 + 0.4 * Hash.unit(Hash.mix(hash + 32)));
        if (omegaA < 0.15) omegaA = 0;
        if (omegaB < 0.15) omegaB = 0;
        int mA = waves(omegaA, (wA + wN) * 0.5, lenA, Hash.mix(hash + 1));
        int mB = waves(omegaB, (wN + wB) * 0.5, lenB, Hash.mix(hash + 2));
        // Both halves get the same number of segments, so the node is always point segs / 2 and the
        // water (which follows the point index) changes link exactly at the node.
        int halfA = Math.max(omegaA > 0 ? perWave(omegaA, wN) * mA : straightSegs(course, 0, 0.5), omegaB > 0 ? perWave(omegaB, wN) * mB : straightSegs(course, 0.5, 1));
        boolean brook = a < RIVER_MIN_ACC;
        boolean kinky = brook || wN < 5.6;
        if (kinky) halfA = Math.max(halfA, 10); // room for its small kinks
        // And for a river's long bends. (Not along falls: there it runs straight, and each point is dear.)
        if (!brook && pb.at.length == 0 && (pa == null || pa.at.length == 0) && room(n, true) + room(n, false) > 0) halfA = Math.max(halfA, (int) Math.ceil(17 * Math.max(lenA, lenB) / bendLength(wN)));
        // A big one bends as a curve, not as a chain of straight reaches: its bars would show the corners.
        if (!dry && Math.max(wA, Math.max(wN, isMain ? wB : 0)) > BAR_WIDTH) halfA = Math.max(halfA, (int) Math.ceil(Math.max(lenA, lenB) / 8));
        int halfB = halfA;

        Piece p = new Piece(halfA + halfB);
        p.pa = pa;
        p.pb = pb;
        p.trib = !isMain;
        p.dry = dry;
        p.spring = main == NONE;
        if (brook) {
            p.reach = BROOK_REACH;
            p.rim = 65;
        }
        p.sea = intoSea && (mouth == null || !mouth.delta);
        p.coastal = intoSea;
        p.steep = st;
        p.spurs = 1 / (1 + 2 * st);
        Lake into = wetLakeAt(pb.node);
        if (into == null && !intoSea && next(pb.node) != NONE) into = wetLakeAt(next(pb.node));
        if (into != null) p.lakeAt = Math.floor(into.water);
        double[] t = new double[p.segs + 1];
        // Each half meanders on its own and comes back to the course at both of its ends, in the
        // same direction, so pieces and tributaries still meet where they did.
        long hA = Hash.mix(hash + 1), hB = Hash.mix(hash + 2);
        meanderHalf(course, 0, 0.5, omegaA, mA, hA, p, 0, halfA, t);
        meanderHalf(course, 0.5, 1, omegaB, mB, hB, p, halfA, halfB, t);
        // Loops of one river may come close but never touch: two water levels would meet in one
        // channel. Where they would, the river swings less.
        for (int tries = 0; tries < 8 && (omegaA > 0 || omegaB > 0) && pinched(p, t, wA, wN, wB); tries++) {
            omegaA *= 0.82;
            omegaB *= 0.82;
            meanderHalf(course, 0, 0.5, omegaA, mA, hA, p, 0, halfA, t);
            meanderHalf(course, 0.5, 1, omegaB, mB, hB, p, halfA, halfB, t);
        }
        if (kinky) kinks(p, omegaA, omegaB, wN);
        if (intoSea && omegaA > 0) {
            // The first half of a river's last piece must stay on land: the water only comes down
            // to the sea's level after the node. A loop out into a bay there would stand above it.
            TerrainEngine.Column cc = new TerrainEngine.Column();
            for (int k = 1; k < halfA; k++) {
                if (groundAt(p.x[k], p.z[k], cc) < EngineSettings.SEA_LEVEL - 0.5) {
                    omegaA = 0;
                    meanderHalf(course, 0, 0.5, 0, mA, hA, p, 0, halfA, t);
                    break;
                }
            }
        }
        sway(p, course, t, n, main, isMain ? down : NONE);
        if (river != null) {
            long above = mainUpstream(down);
            Piece higher = above == NONE ? null : cachedPiece(above);
            double met = endWhereMet(p, river, halfA, surf(n));
            // (The river above that place comes first on the way, so what it says counts.)
            double sooner = higher == null || higher == river ? Double.NaN : endWhereMet(p, higher, halfA, surf(n));
            if (!Double.isNaN(sooner)) met = sooner;
            if (!Double.isNaN(met) && Math.abs(met - joinLevel) > 0.05) p.pb = profile(n).endingAt(met, joinRoom);
        }
        if (brook) keepClear(p, t, n, isMain && acc(down) < RIVER_MIN_ACC);
        p.minX = p.minZ = Double.MAX_VALUE;
        p.maxX = p.maxZ = -Double.MAX_VALUE;
        for (int k = 0; k <= p.segs; k++) {
            p.w[k] = t[k] < 0.5 ? MathUtil.lerp(t[k] * 2, wA, wN) : MathUtil.lerp((t[k] - 0.5) * 2, wN, wB);
            p.minX = Math.min(p.minX, p.x[k]);
            p.maxX = Math.max(p.maxX, p.x[k]);
            p.minZ = Math.min(p.minZ, p.z[k]);
            p.maxZ = Math.max(p.maxZ, p.z[k]);
        }
        p.bends();
        if (p.bar != null) widen(p, t, isMain, intoSea);
        if (main == NONE && !intoSea && p.pb.at.length == 0) rise(p, head);
        if (main == NONE) source(p, n, a, halfA, head, hash);
        if (!dry) {
            boolean from = main != NONE && stream(main) == DRY && wetLakeAt(main) == null, to = isMain && stream(down) == DRY;
            if (from || to) {
                p.margin = new double[p.segs + 1];
                for (int k = 0; k <= p.segs; k++) {
                    double open = Math.min(from ? MathUtil.smoothstep(0, 0.45, t[k]) : 1, to ? MathUtil.smoothstep(1, 0.55, t[k]) : 1);
                    double w = Math.min(p.w[k], MathUtil.lerp(open, 2.4, p.w[k]));
                    p.margin[k] = 0.5 * (p.w[k] - w);
                    p.w[k] = w;
                }
            }
        }
        // A stream may also cross the beach before it joins a river in the sea.
        boolean low = !intoSea && p.surface(1, 0, true) < EngineSettings.SEA_LEVEL + 3;
        if (intoSea || low) {
            // Find where the channel crosses the shoreline, walking down the piece.
            TerrainEngine.Column c = new TerrainEngine.Column();
            double len = 0;
            boolean found = false;
            for (int k = 0; k < p.segs; k++) {
                double sx = p.x[k + 1] - p.x[k], sz = p.z[k + 1] - p.z[k];
                double sl = Math.sqrt(sx * sx + sz * sz);
                if (!found && (low || k >= p.segs / 2)) {
                    for (double q = 0; q < sl; q += 3) {
                        if (groundAt(p.x[k] + sx * q / sl, p.z[k] + sz * q / sl, c) < EngineSettings.SEA_LEVEL - 0.5) {
                            p.coastTg = (k + q / sl) / p.segs;
                            found = true;
                            break;
                        }
                    }
                }
                len += sl;
            }
            p.length = len;
            if (low) {
                // Only when the stream really ends in the sea: one that crosses a low hollow and
                // climbs back onto land to its river keeps its own water.
                found &= groundAt(p.x[p.segs], p.z[p.segs], c) < EngineSettings.SEA_LEVEL - 0.5;
                p.coastal = found;
                if (found && p.coastTg > 0.5) p.tribToSea = Math.max(0, p.surface(1, 0, true) - (EngineSettings.SEA_LEVEL - 0.95));
            }
        }
        if (!dry && !p.falls() && into == null && (main == NONE || wetLakeAt(main) == null)) comeDown(p, head, n, main, down);
        double wetN = wetness(n);
        double greenN = green(n);
        p.country(main == NONE ? wetN : 0.5 * (wetness(main) + wetN), wetN, intoSea ? wetN : 0.5 * (wetN + wetness(down)),
                main == NONE ? greenN : 0.5 * (green(main) + greenN), greenN, intoSea ? greenN : 0.5 * (greenN + green(down)));
        if (!dry) {
            double sN = strength(n), sA = main == NONE ? sN : 0.5 * (sN + strength(main)), sB = intoSea ? 0.6 * sN : 0.5 * (sN + strength(down));
            // (Quickest where it comes down in steps, and at a fall.)
            for (int k = 0; k <= p.segs; k++) p.power[k] = MathUtil.lerp(p.falls() ? 0.6 : 0.3 * (1 - p.calm[k]), along(t[k], sA, sN, sB), 1);
        }
        if (!dry && into != null && !p.falls() && p.surface(p.spring ? 0.5 : 0, 0, true) > p.lakeAt + 1) downToLake(p, new TerrainEngine.Column());
        if (!dry) p.gather();
        p.turn();
        valley(p, course, t, n, main, isMain ? down : NONE);
        boolean fillA = main != NONE && sediment(main) > Double.NEGATIVE_INFINITY, fillN = sediment(n) > Double.NEGATIVE_INFINITY, fillB = !intoSea && sediment(down) > Double.NEGATIVE_INFINITY;
        if (!dry && (fillA || fillN || fillB)) p.fill = new double[]{fillA || fillN ? 1 : 0, 1, fillN || fillB ? 1 : 0};
        p.blocks();
        p.steps();
        if (!dry && into == null && !p.falls()) p.arch = arch(p, hash);
        if (isMain && !dry && main != NONE && into == null && wN > 5 && st < 0.4 && !p.falls()) leaveArm(p, n, wN, hash);
        return p;
    }

    /** The valley of a piece: its strength along the river, and its floor along the course without the bends. */
    private void valley(Piece p, Course course, double[] t, long n, long main, long down) {
        double vN = vale(n, width(acc(n))), vA = main == NONE ? vN : 0.5 * (vN + vale(main, width(acc(main)))), vB = down == NONE ? vN : 0.5 * (vN + vale(down, width(acc(down))));
        for (int k = 0; k <= p.segs; k++) p.vale[k] = p.dry ? 0.5 : along(t[k], vA, vN, vB);
        double lN = floor(n, true), rN = floor(n, false);
        if (!p.dry && !p.falls()) {
            double cN = slot(n, vN), cA = main == NONE ? cN : 0.5 * (cN + slot(main, vale(main, width(acc(main))))), cB = down == NONE ? cN : 0.5 * (cN + slot(down, vale(down, width(acc(down)))));
            for (int k = 0; k <= p.segs; k++) p.slot[k] = along(t[k], cA, cN, cB);
        }
        if (p.dry || p.falls() || lN + rN < 6) return;
        double lA = main == NONE ? 0 : 0.5 * (lN + floor(main, true)), rA = main == NONE ? 0 : 0.5 * (rN + floor(main, false));
        double lB = down == NONE ? 0.5 * lN : 0.5 * (lN + floor(down, true)), rB = down == NONE ? 0.5 * rN : 0.5 * (rN + floor(down, false));
        double dN = ground(n) - surf(n), dA = main == NONE ? dN : 0.5 * (dN + ground(main) - surf(main)), dB = down == NONE ? dN : 0.5 * (dN + ground(down) - surf(down));
        double sN = sides(n), sA = main == NONE ? sN : 0.5 * (sN + sides(main)), sB = down == NONE ? sN : 0.5 * (sN + sides(down));
        double[] q = new double[2], axis = p.axis = new double[(Piece.AXIS + 1) * Piece.AT], cp = course.cp;
        double widest = 0;
        for (int i = 0; i <= Piece.AXIS; i++) {
            double u = i / (double) Piece.AXIS, vale = along(u, vA, vN, vB);
            course.at(u, q);
            int o = i * Piece.AT;
            axis[o] = q[0];
            axis[o + 1] = q[1];
            double vx = cubD(cp[0], cp[2], cp[4], cp[6], u), vz = cubD(cp[1], cp[3], cp[5], cp[7], u), l = Math.max(1e-9, Math.hypot(vx, vz));
            axis[o + 2] = vx / l;
            axis[o + 3] = vz / l;
            axis[o + 4] = along(u, lA, lN, lB);
            axis[o + 5] = along(u, rA, rN, rB);
            axis[o + 6] = terraces(vale, axis[o + 4]);
            axis[o + 7] = terraces(vale, axis[o + 5]);
            axis[o + 8] = Math.max(0, along(u, dA, dN, dB));
            axis[o + 9] = along(u, sA, sN, sB);
            p.axisX0 = i == 0 ? q[0] : Math.min(p.axisX0, q[0]);
            p.axisX1 = i == 0 ? q[0] : Math.max(p.axisX1, q[0]);
            p.axisZ0 = i == 0 ? q[1] : Math.min(p.axisZ0, q[1]);
            p.axisZ1 = i == 0 ? q[1] : Math.max(p.axisZ1, q[1]);
            widest = Math.max(widest, Math.max(axis[o + 4], axis[o + 5]));
            p.axisWide = Math.max(p.axisWide, Math.max(axis[o + 4] + axis[o + 6], axis[o + 5] + axis[o + 7]));
        }
        // The foot of the sides is scalloped by the bends that once ran there, the longer the wider the floor is.
        // (Short and deep scallops made cliffs of its sides.)
        double sway = 9 + 0.2 * widest;
        p.mix(Math.max(83, 5 * sway), sway);
        p.mix(8 + 1.8 * sway, 0.3 * sway);
        for (double part : p.mix) p.sway += part;
        p.sway += 6.4; // (and the small folds: see Water#fray)
        int last = Piece.AXIS * Piece.AT;
        double lead = Math.max(1e-9, Math.hypot(axis[last] - axis[0], axis[last + 1] - axis[1]));
        p.leadX = (axis[last] - axis[0]) / lead;
        p.leadZ = (axis[last + 1] - axis[1]) / lead;
        p.plain = new double[(2 * Piece.AXIS + 1) * Piece.STEP];
        for (int i = 0, k = 0; i <= 2 * Piece.AXIS; i++) {
            // (Beyond the ends of the piece straight on.)
            int j = i - Piece.AXIS / 2, in = Math.max(0, Math.min(Piece.AXIS, j)), o = in * Piece.AT, to = i * Piece.STEP;
            double u = j / (double) Piece.AXIS, tg = u, on = (j - in) * lead / Piece.AXIS;
            if (u > 0 && u < 1) {
                while (k < p.segs - 1 && t[k + 1] < u) k++;
                tg = (k + MathUtil.clamp((u - t[k]) / Math.max(1e-9, t[k + 1] - t[k]), 0, 1)) / p.segs;
            }
            double f = MathUtil.clamp(tg, 0, 1) * p.segs;
            int g = Math.min(p.segs - 1, (int) f);
            p.plain[to] = axis[o] + on * axis[o + 2];
            p.plain[to + 1] = axis[o + 1] + on * axis[o + 3];
            p.plain[to + 2] = p.bank(tg);
            p.lowest = i == 0 ? p.plain[to + 2] : Math.min(p.lowest, p.plain[to + 2]);
            p.highLeast = i == 0 ? 0.76 * axis[o + 8] : Math.min(p.highLeast, 0.76 * axis[o + 8]);
            p.highMost = Math.max(p.highMost, 0.76 * axis[o + 8]);
            p.plain[to + 3] = MathUtil.lerp(f - g, p.green[g], p.green[g + 1]);
            p.plain[to + 4] = MathUtil.lerp(f - g, p.vale[g], p.vale[g + 1]);
        }
    }

    /**
     * How strong the current is at node n, from 0, hardly moving, over 1/2, a lively river, to 1, a torrent: the power
     * that the water has to spend on each block of its bed, which is discharge times slope over width. By it the bed is
     * mud, sand, gravel or stones, the channel shallow or scoured and its outer bank undercut, and by it the water
     * carries along what floats in it.
     */
    private double strength(long n) {
        Tile tile = tile(n);
        float known = tile.power[idx(n)];
        if (!Float.isNaN(known)) return known;
        // (Over some way up and down the river: it keeps one level for long and then comes down in a few steps, but its water runs all along.)
        long from = n, to = n;
        double way = 0;
        for (int i = 0; i < 3 && (i == 0 || wetLakeAt(from) == null); i++) {
            long up = mainUpstream(from);
            if (up == NONE) break;
            way += Math.hypot(nodeX(up) - nodeX(from), nodeZ(up) - nodeZ(from));
            from = up;
        }
        for (int i = 0; i < 3 && !ocean(to) && (i == 0 || wetLakeAt(to) == null); i++) {
            long down = next(to);
            if (down == NONE) break;
            way += Math.hypot(nodeX(down) - nodeX(to), nodeZ(down) - nodeZ(to));
            to = down;
        }
        double slope = Math.max(0, surf(from) - (ocean(to) ? EngineSettings.SEA_LEVEL - 1 : surf(to))) / Math.max(G, way), w = width(acc(n));
        // On a long level stretch what counts is how far the river comes down further on; and even on a plain by the sea a big one moves.
        double far = 0;
        long at = to;
        for (int i = 3; i < 16 && !ocean(at) && wetLakeAt(at) == null; i++) {
            long down = next(at);
            if (down == NONE) break;
            far += Math.hypot(nodeX(down) - nodeX(at), nodeZ(down) - nodeZ(at));
            at = down;
        }
        slope = Math.max(slope, 0.8 * Math.max(0, surf(from) - (ocean(at) ? EngineSettings.SEA_LEVEL - 1 : surf(at))) / Math.max(10 * G, way + far)) + 0.0015;
        double v = Math.log(StrictMath.pow(w, 1.08) * slope / WEAK) / Math.log(STRONG / WEAK);
        return tile.power[idx(n)] = (float) MathUtil.clamp(v, 0, 1); // the same value whoever computes it
    }

    /** That power (width times slope, in blocks) of water that hardly moves, and of a torrent. */
    private static final double WEAK = 0.015, STRONG = 0.9;

    /** How much the valley at node n, so strong, is only the river's own cut (see {@link Piece#slot}). */
    private double slot(long n, double vale) {
        return stream(n) != WATER || wetLakeAt(n) != null ? 0 : MathUtil.smoothstep(0.3, 0.7, vale) * MathUtil.smoothstep(4, 6.5, bedWidth(n, acc(n))) * (1 - MathUtil.smoothstep(4, 40, floor(n, true) + floor(n, false)));
    }

    /** Between the values at a piece's start, node and end, without a corner in any of them. */
    private static double along(double t, double a, double n, double b) {
        return t < 0.5 ? MathUtil.lerp(MathUtil.smoothstep(0, 1, 2 * t), a, n) : MathUtil.lerp(MathUtil.smoothstep(0, 1, 2 * t - 1), n, b);
    }

    /** How steep the sides of valleys are around node n, 0..1: hard rock, young land and dry country keep them so. */
    private double sides(long n) {
        return 0.42 + 0.5 * (wise(n).hard[idx(n)] - 0.5) + 0.25 * (0.5 - wetness(n));
    }

    /**
     * How high the land stands at a column in the broad valley of a river (after {@link Piece#nearest}): a level floor
     * in which the river winds, then its sides, here gentle, there steep; in a deep valley former floors are left on
     * them as terraces. {@code level} is that of the floor, {@code land} the land's; what is higher than {@code known}
     * need not be exact. Into out.beyond goes how far outside of it all the column lies.
     * It is the lowest of what the points of the middle line give, each by itself: so nothing leaps where the nearest
     * of them changes. (From the nearest alone there were stripes and cliffs on the hills around a bend.)
     */
    private double valleyAround(Piece p, double x, double z, double level, double land, double known, Water out) {
        double lowest = Double.POSITIVE_INFINITY, beyond = 1e9, sway = Double.NaN, climb = VALLEY_CLIMB + 3 * p.w[p.segs / 2], limit = Math.min(known, land + 4), cut = 0;
        double[] a = p.axis, apart = out.apart;
        int nearest = out.nearest;
        // (The nearest first: then it is plain how far away a point has no say.)
        for (int i = -1; i <= Piece.AXIS; i++) {
            if (i == nearest || i >= 0 && apart[i] >= cut) continue;
            int k = i < 0 ? nearest : i, o = k * Piece.AT;
            double dist = Math.sqrt(apart[k]);
            // (By degrees around the end of the line, where one side passes into the other.)
            double left = 0.5 + 0.5 * (a[o + 2] * (z - a[o + 1]) - a[o + 3] * (x - a[o])) / Math.max(1e-6, dist);
            double half = a[o + 5] + left * (a[o + 4] - a[o + 5]), treads = a[o + 7] + left * (a[o + 6] - a[o + 7]), past = dist - half, near = Math.min(1, half / 14);
            beyond = Math.min(beyond, past - treads);
            if (lowest != level && Double.isNaN(sway)) {
                if (past + near * p.sway <= 0) lowest = level;
                else if (past - treads - p.sway < p.runUp(limit - level, land - level)) sway = sway(p, x, z, out);
            }
            if (lowest != level && !Double.isNaN(sway)) {
                double foot = past + near * sway, hill = Math.max(p.steep, (land + 4 - level - 0.76 * a[o + 8]) / climb);
                lowest = foot <= 0 ? level : Math.min(lowest, level + valleySlope(foot, treads, a[o + 8], a[o + 9] + out.sideLie, out.sideKept, hill));
            }
            if (i >= 0) continue;
            if (lowest == level && beyond <= -8) break;
            double away = lowest == level ? 0 : p.runUp(Math.min(lowest, limit) - level, land - level) + (Double.isNaN(sway) ? p.sway : Math.max(0, -sway));
            cut = Math.max(0, p.axisWide + Math.max(beyond, away));
            cut *= cut;
        }
        out.beyond = beyond;
        return lowest;
    }

    /** How far the foot of a valley's side stands back at a column (or forward, below 0). The rivers near it share the noise. */
    private double sway(Piece p, double x, double z, Water out) {
        double sum = 0;
        for (int i = 0; i < GRAINS; i++) {
            if (p.mix[i] == 0) continue;
            if (Double.isNaN(out.grain[i])) {
                double f = 1 / (double) (1 << FINEST + i);
                out.grain[i] = bedNoise.sample((x + 9100) * f + 17.3 * i, (z - 4770) * f - 9.7 * i);
            }
            sum += p.mix[i] * out.grain[i];
        }
        sum += out.fray;
        if (Double.isNaN(out.sideLie)) {
            out.sideLie = 0.9 * bedNoise.sample(x / 170 - 21.4, z / 170 + 66.3);
            out.sideKept = bedNoise.sample(x / 310 + 40.2, z / 310 - 8.5);
        }
        return sum;
    }

    /** Sizes of that noise: so many, the finest of them 2 to the power of FINEST blocks wide. */
    private static final int GRAINS = 5, FINEST = 4;

    /** The gentlest and the steepest sides of such a valley. */
    private static final double GENTLE = 0.26, STEEPEST = 0.9;

    /** How high above its floor the side of such a valley stands so many blocks past its foot; above the terraces it goes on as the slope of the hills. */
    private static double valleySlope(double foot, double treads, double deep, double lie, double kept, double hill) {
        double low = 0.42 * deep, high = 0.76 * deep, slope = MathUtil.lerp(MathUtil.clamp(lie, 0, 1), GENTLE, STEEPEST);
        // (It rises out of the floor by degrees.)
        double past = Math.sqrt(foot * foot + 16) - 4 - low / slope;
        if (past <= 0) return low + slope * past;
        double first = 0.6 * treads * MathUtil.smoothstep(-0.15, 0.25, kept), second = 0.4 * treads * MathUtil.smoothstep(0.15, -0.25, kept - 0.1);
        double up = low + 0.02 * Math.min(past, first);
        past -= first;
        if (past <= 0) return up;
        double over = past - (high - low) / slope;
        if (over <= 0) return up + slope * past;
        return up + high - low + 0.02 * Math.min(over, second) + Math.max(0, over - second) * hill;
    }

    /**
     * Lets a stream begin at the height of the land where it really is. Its level comes from the
     * lattice, but its course does not run exactly through the nodes: on a slope the first water lay
     * in a pit blocks deep, or on a mound of its own.
     */
    private void rise(Piece p, Profile head) {
        TerrainEngine.Column c = new TerrainEngine.Column();
        double[] want = new double[33];
        Arrays.fill(want, Double.NaN);
        for (int i = 0; i <= 15; i++) {
            double at = (p.trib ? 0.5 + i / 64.0 : 0.5 + i / 32.0) * p.segs;
            int k = Math.min(p.segs - 1, (int) at);
            want[i] = groundAt(MathUtil.lerp(at - k, p.x[k], p.x[k + 1]), MathUtil.lerp(at - k, p.z[k], p.z[k + 1]), c) - 0.7;
        }
        p.pb = p.pb.along(want);
        // The dry hollow above comes down to the new beginning.
        if (p.pa != null && p.pa == head) p.pa = new Profile(head.node, Math.max(p.pb.top + 0.5, head.top), Math.max(0.5, head.top - p.pb.top), head.len);
    }

    /**
     * On a slope the land falls away under a winding river faster than its level does from node to node, and it
     * would run along on a dam. So between the ends of the piece, where it meets its neighbours, the water comes
     * down with the lower of its banks.
     */
    private void comeDown(Piece p, Profile head, long n, long main, long down) {
        boolean whole = p.trib || p.coastal, filled = sediment(n) > Double.NEGATIVE_INFINITY || main != NONE && sediment(main) > Double.NEGATIVE_INFINITY
                || !ocean(down) && sediment(down) > Double.NEGATIVE_INFINITY;
        double level = p.surface(p.spring ? 0.5 : 0, 0, false), end = p.surface(1, 0, false);
        if (filled || level - end < 2) return;
        double[] a = new double[33], b = new double[33];
        for (int i = 0; i <= 32; i++) {
            a[i] = p.pa == null ? 0 : p.pa.surface(i / 32.0, 0, false, 0);
            b[i] = p.pb.surface(i / 32.0, 0, false, 0);
        }
        TerrainEngine.Column c = new TerrainEngine.Column();
        double lastX = 0, lastZ = 0, most = 0;
        // (Point 32 is the node itself: the end of the link above it and the beginning of the one below.)
        int first = p.spring ? 32 : 16, last = whole ? 64 : 48;
        for (int i = first; i <= last; i++) {
            double tau = (i <= 32 ? i : i - 32) / 32.0, tg = i <= 32 ? tau - 0.5 : p.coastal && p.coastTg > 0.5 ? 0.5 + tau * (p.coastTg - 0.5) : p.trib ? 0.5 + 0.5 * tau : 0.5 + tau;
            int k = Math.min(p.segs - 1, (int) (tg * p.segs));
            double t = tg * p.segs - k, vx = p.x[k + 1] - p.x[k], vz = p.z[k + 1] - p.z[k], l = Math.max(1e-9, Math.hypot(vx, vz));
            double x = p.x[k] + t * vx, z = p.z[k] + t * vz, side = (0.5 * MathUtil.lerp(t, p.w[k], p.w[k + 1]) + 3) / l, way = i == first ? 0 : Math.hypot(x - lastX, z - lastZ);
            lastX = x;
            lastZ = z;
            if (i == last || i == first && !p.spring) continue;
            double bank = Math.min(groundAt(x - vz * side, z + vx * side, c), groundAt(x + vz * side, z - vx * side, c)), was = i <= 32 && !p.spring ? a[i] : b[Math.max(0, i - 32)];
            double want = Math.max(end, Math.min(was, bank - 0.7));
            // (In rapids, not in a fall.)
            if (i > first) want = Math.max(want, level - way * MathUtil.clamp((level - bank) / Math.max(1, way), 0.3, 0.9));
            level = Math.min(level, want);
            most = Math.max(most, was - level);
            if (i <= 32) a[i] = level;
            if (i >= 32) b[i - 32] = level;
        }
        if (most < 0.5) return;
        p.pb = new Profile(p.pb.node, p.pb.len, b);
        if (!p.spring) p.pa = new Profile(p.pa.node, p.pa.len, a);
        // (The hollow may have been fitted to a higher beginning before: see rise. It ended in a wall there.)
        else if (p.pa != null) p.pa = new Profile(head.node, Math.max(p.pb.top + 0.5, head.top), Math.max(0.5, head.top - p.pb.top), head.len);
    }

    /**
     * How a river begins, by its ground. Where glaciers were, it often flows out of a tarn, a
     * small lake in a cirque. Elsewhere it seeps out of the ground as a trickle, or it comes out of the rock at the foot of
     * a slope and fills a pond there (see {@link #fount}): mostly in hills and mountains. In level country a pond is rare, and its
     * water wells up from a hole in its bed. (Without a spring it looked like a lake that nothing flows into.)
     */
    private void source(Piece p, long n, double a, int at, Profile head, long hash) {
        double r = Hash.unit(Hash.mix(hash + 4)), size = Hash.unit(Hash.mix(hash + 5));
        boolean flat = head != null ? head.drop < 8 : steep(n) < 0.35;
        double pond;
        boolean tarn = false;
        // Most brooks just seep out of the ground; only some have a pool.
        double few = MathUtil.lerp(MathUtil.smoothstep(6, RIVER_MIN_ACC, a), 0.4, 1), ice = wise(n).ice[idx(n)];
        if (p.dry) pond = 0;
        else if (ice > 0.3 && steep(n) < 0.7 && r < (0.35 + 0.3 * ice) * few) {
            tarn = true;
            // A tarn. (Not on a steep slope: behind it the hill was cut off by a wall.)
            pond = (10 + 12 * size) * (0.4 + 0.6 * few) * (1 + 0.25 * ice) * MathUtil.lerp(MathUtil.smoothstep(0.35, 0.7, steep(n)), 1, 0.5);
        } else if (steep(n) < 1.3 && r < 0.8 && !byLake(p.x[at], p.z[at])) pond = 6.5 + 5.5 * size;
        else pond = 0;
        // (Only as wide as the ground around it is level: it would be dug into the slope behind. The rocks of a spring hide some of that.)
        // (And no longer than its water stands level: a step ran across the middle of it.)
        while (pond > 0 && (rim(p.x[at], p.z[at], 0.5 * pond + 2) > p.pb.top + (tarn ? 3 : 10) || fallsWithin(p, at, pond + 1))) pond = pond < 6 ? 0 : 0.8 * pond;
        int[] fount = pond == 0 || tarn ? null : spring(p, at, pond, hash);
        if (pond > 0 && !tarn && fount == null && r > 0.2 * few) pond = 0;
        // The hollow above carries no water.
        for (int k = 0; k < at; k++) p.w[k] = 0;
        if (!p.dry) {
            // The first water stands level with the grass in a small wet hollow, not in a slot.
            p.seep = new double[p.segs + 1];
            for (int k = 0; k <= p.segs; k++) {
                double away = half(p.x[k], p.z[k], p.x[at], p.z[at]);
                p.seep[k] = k < at ? MathUtil.smoothstep(9, 1, away) : MathUtil.smoothstep(26, 6, away);
            }
            if (pond == 0 && Hash.unit(Hash.mix(hash + 6)) < Grotto.SHARE && Grotto.hill(engine, p.x[at], p.z[at], p.pb.top)) p.niche = 1;
        }
        if (pond == 0) return;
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

    /** Where the water of a pond comes out of the slope behind it, or null where there is none: on its upper side, never where the brook leaves it. */
    private int[] spring(Piece p, int at, double pond, long hash) {
        TerrainEngine.Column c = new TerrainEngine.Column();
        int[] found = null;
        int far = (int) Math.ceil(0.63 * pond + 0.5), cx = (int) Math.floor(p.x[at]), cz = (int) Math.floor(p.z[at]), out = Math.min(p.segs, at + 3);
        double best = p.pb.top + 4.5, vx = p.x[out] - p.x[at], vz = p.z[out] - p.z[at], v = Math.max(1e-9, Math.hypot(vx, vz));
        for (int q = 0; q < 4; q++) {
            int dx = q == 0 ? 1 : q == 1 ? -1 : 0, dz = q == 2 ? 1 : q == 3 ? -1 : 0;
            double high = groundAt(cx + dx * (far + 7), cz + dz * (far + 7), c) - 12 * Math.max(0, (dx * vx + dz * vz) / v + 0.2);
            if (high <= best || groundAt(cx + dx * (far + 2), cz + dz * (far + 2), c) < p.pb.top + 0.8) continue;
            best = high;
            long s = Hash.mix(hash + 21);
            int up = 1 + (int) (Hash.unit(s) * Math.min(3, high - p.pb.top - 3.5));
            found = new int[]{cx + dx * far, cz + dz * far, -dx, -dz, up, Hash.unit(Hash.mix(s + 1)) < 0.55 ? 0 : 1};
        }
        return found;
    }

    /**
     * The spring that fills a pond: at the foot of the slope behind it stands a face of rock, and the water comes out of a crack
     * in it, one to three blocks over the pond. For a column that is otherwise done; what is rock or water here does not
     * depend on anything around.
     */
    void fount(int x, int z, List<Piece> rivers, TerrainEngine.Column out) {
        for (Piece p : rivers) {
            if (p.fount == null || Math.abs(x - p.fount[0]) > 8 || Math.abs(z - p.fount[1]) > 8) continue;
            // Blocks towards the pond, and to the side.
            int a = (x - p.fount[0]) * p.fount[2] + (z - p.fount[1]) * p.fount[3], b = Math.abs((x - p.fount[0]) * p.fount[3] - (z - p.fount[1]) * p.fount[2]);
            int level = (int) Math.floor(p.surface(0.5, 0, true) + 1e-4);
            int from = level + p.fount[4], wide = p.fount[5];
            if (a >= 1 && a <= 6 && b <= wide + a / 2) {
                // The pond reaches up to the foot of the rock.
                if (a == 1 && b <= wide) out.spout = -from;
                if (out.waterTop > out.height) continue;
                out.waterTop = level;
                out.height = Math.min(out.height, level - 1.5);
                out.riverWidth = 3;
                out.bank = 0;
                out.flood = out.damp = false;
                out.slide = 8;
            } else if (a <= 2) {
                // The rock: broken at its edges, and going over into the slope behind and beside it.
                double beside = Math.max(0, b - wide - 1), top = from + 2.3 + 1.1 * bedNoise.sample(x * 0.23 + 5.3, z * 0.23 - 8.1) - 0.85 * beside - 2.4 * Math.max(0, a) - 0.4 * Math.max(0, -a - 2);
                boolean crack = a == 0 && b <= wide;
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
     * (see {@link #under}): the stretch with the land high over the water, low before and behind it. In three of four such places,
     * the others are open gaps.
     */
    private double[] arch(Piece p, long hash) {
        if (Hash.unit(Hash.mix(hash + 31)) > 0.75 || p.stepAt == null) return null;
        TerrainEngine.Column c = new TerrainEngine.Column();
        double from = -1, high = 0, all = p.way[p.segs];
        for (double l = 6; l < all - 6; l += 4) {
            double tg = p.tg(l);
            int k = Math.min(p.segs - 1, (int) (tg * p.segs));
            double t = tg * p.segs - k, w = MathUtil.lerp(t, p.w[k], p.w[k + 1]);
            double over = w < 2.2 || w > 9 ? 0 : groundAt(MathUtil.lerp(t, p.x[k], p.x[k + 1]), MathUtil.lerp(t, p.z[k], p.z[k + 1]), c) - p.surface(tg, 0, true);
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

    /** Whether the water comes down block by block at most between these places on the river, without a fall. */
    private static boolean glides(Piece p, double from, double to) {
        for (int i = 1; i < p.stepAt.length; i++) if (p.stepAt[i] > from && p.stepAt[i - 1] < to && p.stepAt[i] - p.stepAt[i - 1] < 2.5) return false;
        return true;
    }

    /** How high the land has to stand over a river to bridge it. */
    private static final double ROOF = 11.5;

    /**
     * The hill over a river that goes through it underground. The land stands there as if there were no river, and below it goes a
     * passage: an arch at both ends, at the foot of a rock wall where the valley narrows, a hall in the middle, and where it is long
     * a hole in the roof that has fallen in. The bed and the water come down through it as they would outside. {@code land}: the ground without the river.
     */
    void under(double x, double z, double land, List<Piece> rivers, Water w, TerrainEngine.Column out) {
        for (Piece p : rivers) {
            if (p.arch == null || w.lake) continue;
            // The nearest place of the stretch under the hill, and how far off the rest of the river is.
            double best = p.reach * p.reach, rest = 4 * best, l = 0, half = 0, tg = 0;
            for (int k = 0; k < p.segs; k++) {
                double vx = p.x[k + 1] - p.x[k], vz = p.z[k + 1] - p.z[k], len2 = vx * vx + vz * vz;
                double t = len2 == 0 ? 0 : MathUtil.clamp(((x - p.x[k]) * vx + (z - p.z[k]) * vz) / len2, 0, 1);
                double dx = p.x[k] + t * vx - x, dz = p.z[k] + t * vz - z, d2 = dx * dx + dz * dz;
                if (k < p.arch[0] || k >= p.arch[1]) {
                    rest = Math.min(rest, d2);
                    continue;
                }
                if (d2 >= best) continue;
                best = d2;
                l = MathUtil.lerp(t, p.way[k], p.way[k + 1]);
                half = 0.5 * MathUtil.lerp(t, p.w[k], p.w[k + 1]);
                tg = (k + t) / p.segs;
            }
            if (best >= p.reach * p.reach) continue;
            double from = p.way[(int) p.arch[0]], to = p.way[(int) p.arch[1]], length = to - from, d = Math.sqrt(best);
            rest = Math.min(Math.sqrt(rest), others(p, x, z, rivers, true));
            // The hill stands where the river under it is nearer than the rest of the river. (All of this goes over smoothly, or a wall
            // ran through the country. The valley ends in a pocket at the foot of the rock, not square across.)
            double side = Math.max(0, Math.min(d, rest) - half - 2);
            double in = rest - d + Math.hypot(side, Math.min(14, 0.9 * side)) - side + 1.6 * bedNoise.sample(x / 7.5 + 4.4, z / 7.5 - 19.7);
            double part = MathUtil.smoothstep(0, 3.5 + 0.25 * side, in) * MathUtil.smoothstep(24, 64, others(p, x, z, rivers, false));
            if (part <= 0) continue;
            double ground = Math.max(w.ground, MathUtil.lerp(part, w.ground, land));
            double middle = Math.min(1, Math.abs(l - 0.5 * (from + to)) / (0.5 * length)), hall = length < 26 ? 0 : MathUtil.smoothstep(0.55, 0.1, middle);
            double wide = 1.15 * half + 1.7 + 2.4 * hall + 0.9 * bedNoise.sample(x / 8.0 - 31.2, z / 8.0 + 6.6);
            // A hole in the roof of a long one, where it has fallen in: a broken edge, and the ground around it sinks towards it. (An ellipse looked drilled.)
            double hole = length <= 44 ? 9 : Math.hypot((l - from - length * (0.38 + 0.24 * (p.arch[2] * 7.3 % 1))) / 6, d / (0.95 * wide))
                    - 0.42 * bedNoise.sample(x / 5.5 + 61.3, z / 5.5 - 12.9) - 0.2 * bedNoise.sample(x / 2.4 - 7.7, z / 2.4 + 33.1);
            double sunk = 3.5 * MathUtil.smoothstep(2.1, 0.9, hole);
            if (d < wide) {
                boolean wet = !Double.isNaN(w.surface);
                int water = (int) Math.floor((wet ? w.surface : p.surface(tg, 0, true)) + 1e-4), floor = wet ? (int) Math.floor(w.ground)
                        : Math.max(water + (d > half + 1.6 ? 1 : 0), (int) Math.floor(p.bank(tg, 5) + 1e-4)); // (the ledge beside it holds the water a few blocks up the river)
                double r = d / wide, high = Math.min(4 + 0.9 * wide, p.arch[2] - 5) * (1 + 0.3 * MathUtil.smoothstep(7, 0, in));
                int top = water + (int) Math.round(high * Math.sqrt(1 - r * r) + 0.8 * bedNoise.sample(x / 4.0 + 9.9, z / 4.0 + 2.2));
                // Where the roof is too thin it has fallen in.
                if (ground - top < 5 || hole < 0.9) {
                    // (Under the hole lie the stones of the roof, green with the light that comes in.)
                    if (!wet) {
                        w.bank = Surface.ROCKS;
                        if (hole < 0.9 && bedNoise.sample(x / 3.1 + 8.8, z / 3.1 - 50.2) > 0.3) w.ground++;
                    }
                    continue;
                }
                sunk = Math.min(sunk, ground - top - 4);
                if (top >= floor + 2) {
                    out.caveFloor = floor;
                    out.caveWater = wet ? water : floor;
                    out.caveTop = top;
                    out.caveIn = (byte) MathUtil.clamp(Math.min(in, 6 * (hole - 0.9)), 0, 100);
                    out.caveSlide = (byte) (wet ? w.slide : 8);
                    double kind = bedNoise.sample(x / 6.0 - 3.3, z / 6.0 + 41.8);
                    out.caveSoil = (byte) (wet ? kind > 0.35 ? Surface.STONE : kind < -0.4 ? Surface.SAND : Surface.GRAVEL : in < 6 && kind > 0.1 ? Surface.MOSSY : kind > 0.25 ? Surface.COBBLE : kind < -0.2 ? Surface.GRAVEL : Surface.STONE);
                }
            }
            w.ground = ground - sunk;
            w.surface = Double.NaN;
            w.riverWidth = 0;
            w.slide = 8;
            w.bank = in < 7 && side < 7 ? Surface.CRAG : Surface.SOFT;
            w.flood = w.damp = w.rush = w.dryBed = false;
        }
    }

    /** How far off the other pieces of this river are, those that end where this one begins or begin where it ends, or all other rivers (a hill would bury them). */
    private static double others(Piece p, double x, double z, List<Piece> rivers, boolean own) {
        double best = 1e6;
        for (Piece q : rivers) {
            if (q == p || q.dry) continue;
            double ends = Math.min(half(q.x[q.segs], q.z[q.segs], p.x[0], p.z[0]), half(p.x[p.segs], p.z[p.segs], q.x[0], q.z[0]));
            if (ends < 2 != own) continue;
            for (int k = 0; k < q.segs; k++) {
                double vx = q.x[k + 1] - q.x[k], vz = q.z[k + 1] - q.z[k], len2 = vx * vx + vz * vz;
                double t = len2 == 0 ? 0 : MathUtil.clamp(((x - q.x[k]) * vx + (z - q.z[k]) * vz) / len2, 0, 1);
                best = Math.min(best, half(q.x[k] + t * vx, q.z[k] + t * vz, x, z));
            }
        }
        return best;
    }

    /** Whether there is a lake at one of the nodes around: a spring among rocks would stand in the middle of its water. */
    private boolean byLake(double x, double z) {
        int i = (int) Math.floor(x / G), j = (int) Math.floor(z / G);
        for (int q = 0; q < 16; q++) {
            long m = id(i - 1 + q / 4, j - 1 + q % 4);
            if (!ocean(m) && wetLakeAt(m) != null) return true;
        }
        return false;
    }

    /** Whether the river comes down by a block within so many blocks below this point of its piece. */
    private static boolean fallsWithin(Piece p, int at, double way) {
        for (int k = at; k < p.segs; k++) {
            double l = Math.hypot(p.x[k + 1] - p.x[k], p.z[k + 1] - p.z[k]), part = Math.min(1, way / Math.max(l, 1e-9));
            if (p.surface((k + part) / p.segs, 0, true) < p.pb.top - 0.9) return true;
            if ((way -= l) <= 0) return false;
        }
        return false;
    }

    /** The highest ground so many blocks around a point. */
    private double rim(double x, double z, double r) {
        TerrainEngine.Column c = new TerrainEngine.Column();
        double top = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < 8; i++) top = Math.max(top, groundAt(x + r * StrictMath.cos(i * Math.PI / 4), z + r * StrictMath.sin(i * Math.PI / 4), c));
        return top;
    }

    /** How much wider or narrower than its circle the pool at a source is at this place. */
    private double poolShore(double x, double z) {
        return 1 + POOL_SHORE * MathUtil.clamp(1.3 * courseNoise.sample(x / 17 - 14.2, z / 17 + 6.1), -1, 1);
    }

    private static final double POOL_SHORE = 0.32;
    /** How far the wet hollow around a spring reaches on each side of the first water, in blocks. */
    private static final double SEEP = 3.2;

    /**
     * How the edge of the water leaves its smooth line here, -1..1: one value for every river near a
     * column. Mostly not at all; now and then a bay (positive) or a point of land. (Small bites
     * everywhere looked like noise, and every bank the same.)
     */
    private double raggedAt(double x, double z) {
        double v = bedNoise.sample(x / 47 - 71.3, z / 47 + 8.9) + 0.12 * bedNoise.sample(x / 15 + 14.6, z / 15 - 52.2);
        return v == 0 ? 1e-9 : v;
    }

    /** The same for a river of this half width: a small stream grows wider and narrower by degrees. */
    private static double rag(double v, double half) {
        double big = MathUtil.smoothstep(2.4, 5, half);
        return MathUtil.lerp(big, MathUtil.clamp(1.1 * v, -0.5, 0.8), big == 0 ? 0 : Math.signum(v) * MathUtil.smoothstep(0.26, 0.62, Math.abs(v)));
    }

    /** The most that the edge of a river of this half width leaves its smooth line, in blocks. */
    private static double ragSize(double half) {
        return MathUtil.lerp(MathUtil.smoothstep(2.2, 3.2, half), 0.46 + 0.26 * half, Math.min(0.35 + 0.1 * half, 3));
    }

    /** How far a point of land reaches into the water here, beyond its smooth edge. */
    private static double point(double rag, double d, double half) {
        return rag >= 0 || half < 0.72 ? 0 : -rag(rag, half) * ragSize(half) * MathUtil.smoothstep(half + 9, half + 3, d);
    }

    /**
     * Half width of the water for a column d blocks from its middle. Its edge has small bites and
     * points, on either side its own. (A brook is never pinched: its water would break up.)
     */
    private static double ragged(double rag, double d, double half) {
        if (rag == 0 || half < 0.72 || d > half + 9) return half;
        return Math.max(Math.min(half, 1.4), half + rag(rag, half) * ragSize(half) * MathUtil.smoothstep(half + 9, half + 3, d));
    }

    /** That width factor d blocks from the middle of water with this half width: only by its shore. */
    private static double poolAt(double pool, double d, double half) {
        return pool == 1 || half <= 2 ? 1 : MathUtil.lerp(MathUtil.smoothstep(1.35 * half, 1.35 * half + 5, d), pool, 1);
    }

    /**
     * A brook goes around every stone and tree, a stream around every rise: small irregular kinks
     * on top of its course, longer the wider it is, less where it winds in loops anyway. (None along falls, whose lips are fitted to the course.)
     */
    private void kinks(Piece p, double omegaA, double omegaB, double w) {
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

    private static double half(double x0, double z0, double x1, double z1) {
        return Math.sqrt((x1 - x0) * (x1 - x0) + (z1 - z0) * (z1 - z0));
    }

    /**
     * Largest swing of a meandering half from its smooth course, in radians, or 0 for none.
     * Only gentle links without falls meander: lowland streams in loops, wider rivers in
     * softer bends (a bend may not be much tighter than twice the river's width).
     */
    static double meander(Profile link, double steep, double w, double len, long hash) {
        if (link.at.length > 0 || len < 24 || NO_MEANDERS) return 0;
        double slope = link.drop / Math.max(1, link.len);
        // (Between mountains too a river bends on the floor of its valley, only less: a level reach
        // is never a straight canal.)
        double calm = MathUtil.lerp(MathUtil.smoothstep(0.26, 0.55, steep), 1, 0.7) * (1 - MathUtil.smoothstep(0.035, 0.085, slope));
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
    private static int waves(double omega, double w, double len, long hash) {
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
    private static int straightSegs(Course c, double t0, double t1) {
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
        int n = (int) MathUtil.clamp(Math.ceil(turn / 0.21), Piece.K / 2, 24);
        return n + (n & 1);
    }

    private static int perWave(double omega, double w) {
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
        long m = mainUpstream(n), d = next(n);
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
        double w = width(acc(n)), big = MathUtil.smoothstep(BAR_WIDTH, 24, w), need = MathUtil.lerp(big, 1.6, 2.6) * w;
        if (radius < need) {
            // (A big river cuts such a corner off: the chord of the nodes themselves, twice as far.)
            double s = Math.min(0.7, 1 - radius / need) * (1 + big);
            out[0] += s * ((ax + bx) * 0.5 - x);
            out[1] += s * ((az + bz) * 0.5 - z);
        }
        // The corners of the lattice are far too small for a big river: it follows the mean of five nodes.
        if (big > 0 && next(d) != NONE) {
            long mm = mainUpstream(m);
            shifted(d, q);
            double sx = 6 * x + 4 * q[0], sz = 6 * z + 4 * q[1];
            shifted(next(d), q);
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
                long o = step(n, s);
                if (o == m || o == d || ocean(o) || next(o) == n || !runs(o)) continue;
                double ox = nodeX(o) - out[0], oz = nodeZ(o) - out[1], far = Math.hypot(ox, oz), to = (tx * ox + tz * oz) / Math.max(1, far);
                if (to > 0) part = Math.min(part, Math.max(0, 0.45 * far - 0.5 * w - 12) / to);
            }
            out[0] += part * tx;
            out[1] += part * tz;
        }
    }

    /** Node n moved by the field alone; false where it must stay in place. Cached. */
    private boolean shifted(long n, double[] out) {
        Tile t = tile(n);
        int k = idx(n);
        float mx = t.moveX[k], mz = t.moveZ[k];
        if (Float.isNaN(mx) || Float.isNaN(mz)) {
            // (Two values, the same whoever computes them: each is right as soon as it is there.)
            boolean moves = shift(n, out);
            mx = moves ? (float) (out[0] - nodeX(n)) : Float.POSITIVE_INFINITY;
            mz = moves ? (float) (out[1] - nodeZ(n)) : Float.POSITIVE_INFINITY;
            t.moveX[k] = mx;
            t.moveZ[k] = mz;
        }
        boolean moves = mx != Float.POSITIVE_INFINITY;
        out[0] = nodeX(n) + (moves ? mx : 0);
        out[1] = nodeZ(n) + (moves ? mz : 0);
        return moves;
    }

    private boolean shift(long n, double[] out) {
        double x = nodeX(n), z = nodeZ(n);
        out[0] = x;
        out[1] = z;
        if (NO_MEANDERS || ocean(n)) return false;
        long d = next(n);
        if (d == NONE || ocean(d) || wetLakeAt(n) != null) return false;
        // Nor one link further up: the half point before a mouth's node stays where the mouth
        // expects the river to come from, on land.
        long e = next(d);
        if (e == NONE || ocean(e)) return false;
        double amp = WANDER * (1 - 0.6 * MathUtil.smoothstep(0.4, 1.2, steep(n)));
        // Never by more than a third of the links on either side, so neighbours cannot crowd.
        amp = Math.min(amp, 0.4 * half(x, z, nodeX(d), nodeZ(d)));
        // Waterfalls are fitted to the straight link, and the curve of a piece depends on the
        // nodes on both sides of it: keep the course still within two links of a fall.
        if (fall(n) != null || fall(d) != null) return false;
        long m = mainUpstream(n);
        if (m != NONE && fall(m) != null) return false;
        long mm = m == NONE ? NONE : mainUpstream(m);
        if (mm != NONE && fall(mm) != null) return false;
        if (m != NONE) amp = Math.min(amp, 0.4 * half(nodeX(m), nodeZ(m), x, z));
        double fx = 1.6 * courseNoise.fbm(x, z, 1.0 / WANDER_SCALE, 2);
        double fz = 1.6 * courseNoise.fbm(x + 5100, z - 7300, 1.0 / WANDER_SCALE, 2);
        double l = Math.hypot(fx, fz);
        if (l > 1) {
            fx /= l;
            fz /= l;
        }
        // The water's level is that of the land at the node. The course may not leave for a place
        // that lies much higher or lower: there the stream would run in a cut or on a dam.
        double land = ground(n), floor = sediment(n);
        TerrainEngine.Column c = new TerrainEngine.Column();
        // (Nor may it come down into the valley of a bigger river next to it.)
        double level = surf(n), a = acc(n);
        for (int q = 0; q < 4 && (Math.abs(Math.max(low(x + amp * fx, z + amp * fz, c), floor) - land) > 3.5
                || valleyLevel(n, x + amp * fx, z + amp * fz, a) < level - 1); q++) amp *= q < 3 ? 0.5 : 0;
        out[0] = x + amp * fx;
        out[1] = z + amp * fz;
        return true;
    }

    /** The upstream neighbour that brings the most water into n (a river, not a dry hollow), or NONE. */
    private long mainUpstream(long n) {
        long main = NONE;
        double mainAcc = -1;
        for (int d = 0; d < 8; d++) {
            long m = step(n, d);
            if (ocean(m) || next(m) != n) continue;
            double ua = acc(m);
            if (runs(m) && (ua > mainAcc || (ua == mainAcc && m < main))) {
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

    private static double cubD(double a, double b, double c, double d, double t) {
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
    private static void meanderHalf(Course c, double t0, double t1, double omega, int m, long hash, Piece p,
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
    private static double bendLength(double w) {
        return BEND * Math.pow(2, MathUtil.clamp(Math.log(w / 5.5) / Math.log(2), 0, 3));
    }

    /**
     * How much rivers wind in this part of the country, 0..1: loop upon loop here, long easy reaches there.
     * (With the same bends everywhere a river looked like a worm.)
     */
    private double mood(double x, double z) {
        return MathUtil.smoothstep(-0.7, 0.1, courseNoise.fbm(x - 8800, z + 3700, 1.0 / 1250, 2));
    }

    /** That length for the smallest rivers. (Shorter bends of the same size turned corners.) */
    private static final double BEND = 80;

    /** Farthest that bends of this length lead the river to either side of its course. */
    private static double bendSize(double length, double w) {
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
    private void sway(Piece p, Course course, double[] t, long n, long main, long down) {
        // (The widths by discharge alone, the same for the pieces on both sides of a common point.)
        double wN = bedWidth(n, acc(n)), wA = main == NONE ? wN : 0.5 * (bedWidth(main, acc(main)) + wN), wB = down == NONE ? wN : 0.5 * (wN + bedWidth(down, acc(down)));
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
    private void bow(Piece p, Profile q, boolean above, double w, long hash) {
        int from = above ? 0 : p.segs / 2, to = from + p.segs / 2;
        double x = p.x[from], z = p.z[from], vx = p.x[to] - x, vz = p.z[to] - z, len = Math.hypot(vx, vz);
        if (len < 32) return;
        vx /= len;
        vz /= len;
        for (int k = from + 1; k < to; k++) if (Math.abs((p.x[k] - x) * vz - (p.z[k] - z) * vx) > 3) return;
        for (int i = 0; i < q.at.length; i++) if (above ? q.at[i] + (q.poolLen[i] + 6) / q.len > 0.5 : p.trib || q.at[i] < 0.5) return;
        TerrainEngine.Column c = new TerrainEngine.Column();
        double mx = p.x[(from + to) / 2], mz = p.z[(from + to) / 2], land = groundAt(mx, mz, c);
        double out = (Hash.unit(hash) < 0.5 ? -1 : 1) * Math.min(0.13 * len, 4.5 + 0.55 * w) * (0.65 + 0.4 * Hash.unit(Hash.mix(hash + 1)));
        // (It may cut into land a little higher, but never runs above lower land.)
        for (int tries = 0; tries < 4; tries++, out = tries == 2 ? -0.6 * out : -out) {
            double there = groundAt(mx - vz * out, mz + vx * out, c) - land;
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
    private static final double BAR_WIDTH = 12;

    /**
     * A big river is wider in its bends than between them, and on the inside of each lies a bar of
     * pebbles that takes up the room. By how sharply the river bends; where two pieces meet, by the
     * bends of the land (see {@link #sway}), which are the same for both.
     */
    private static void widen(Piece p, double[] t, boolean isMain, boolean intoSea) {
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
    private static boolean ahead(Piece p, int a, int b, int c, double w) {
        double ux = p.x[b] - p.x[a], uz = p.z[b] - p.z[a], vx = p.x[c] - p.x[b], vz = p.z[c] - p.z[b], u = Math.hypot(ux, uz), v = Math.hypot(vx, vz);
        if (u < 1e-6 || Math.abs(Math.atan2(ux * vz - uz * vx, ux * vx + uz * vz)) * (2 * w + 2) <= 0.5 * (u + v)) return false;
        p.x[c] += 0.4 * (p.x[b] + ux / u * v - p.x[c]);
        p.z[c] += 0.4 * (p.z[b] + uz / u * v - p.z[c]);
        return true;
    }

    /** No bend much tighter than two widths, or the river would turn a corner. */
    private static void loosen(Piece p, double[] t, double wA, double wN, double wB) {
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
    private double room(long n, boolean left) {
        Tile t = tile(n);
        int k = idx(n);
        float v = left ? t.roomL[k] : t.roomR[k];
        if (!Float.isNaN(v)) return v;
        double[] q = new double[2];
        double l = 0, r = 0;
        long d = next(n), m = mainUpstream(n);
        if (m != NONE && shifted(n, q)) {
            double w = width(acc(n)), size = bendSize(bendLength(w), w);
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
            if (stream(n) == DRY) size *= 0.6;
            if (mainUpstream(d) != n) size *= 0.5; // (a tributary about to join would run into its river)
            if (w < 5) size *= MathUtil.lerp(MathUtil.smoothstep(0.35, 1, steep(n)), 1, 0.35);
            TerrainEngine.Column c = new TerrainEngine.Column();
            // (The land beside the river may stand as high above the water as it does at the river. A brook winds
            // along its slope neither down it, on a dam, nor up it, in a cut.)
            double water = surf(n), high = MathUtil.clamp(ground(n) - water + 4, w < 5 ? 5 : 7, 20);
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
                long o = step(n, s);
                if (o == m || o == d || ocean(o) || !runs(o)) continue;
                double ox = nodeX(o) - x, oz = nodeZ(o) - z, most = Math.max(0, (next(o) == n ? 0.6 : 0.47) * Math.hypot(ox, oz) - 0.5 * w);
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
            double g = Math.max(groundAt(px, pz, c), sediment(id(Math.floorDiv((int) Math.floor(px), G), Math.floorDiv((int) Math.floor(pz), G)))) - level;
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
    private static double endWhereMet(Piece p, Piece m, int node, double level) {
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
    private static void shorten(Piece p, int node, double end) {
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
    private static void nearest(Piece m, double x, double z, double[] out) {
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
    private void keepClear(Piece p, double[] t, long n, boolean on) {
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
                if (ocean(id) || acc(id) < RIVER_MIN_ACC || !runs(id) || wetLakeAt(id) != null) continue;
                Piece m = cachedPiece(id);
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
    private static boolean crosses(Piece m, Course course) {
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
    private static double[] junction(Piece m, double cx, double cz, double w, double level, double wet, long hash) {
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
    Piece cachedPiece(long n) {
        if (ocean(n)) return null;
        if (!runs(n)) return null;
        double a = acc(n);
        Tile t = tile(n);
        int k = idx(n);
        Piece p = (Piece) PIECES.getAcquire(t.piece, k);
        if (p == null) {
            p = piece(n, a);
            if (p == null) p = NO_PIECE;
            PIECES.setRelease(t.piece, k, p);
        }
        return p == NO_PIECE ? null : p;
    }

    /** True when two parts of the piece far apart along it come within a channel's reach of each other. */
    private static boolean pinched(Piece p, double[] t, double wA, double wN, double wB) {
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
    private boolean isMainUpstream(long n, long down, double a) {
        for (int d = 0; d < 8; d++) {
            long u = step(down, d);
            if (u == n || ocean(u) || next(u) != down) continue;
            double ua = acc(u);
            if ((ua > a || (ua == a && u < n)) && runs(u)) return false;
        }
        return true;
    }

    // ---------------------------------------------------------- per column

    /** Result of shaping one column by rivers and lakes. */
    static final class Water {
        double ground;
        /** Water surface Y, or NaN when the column is dry (the sea is handled by the caller). */
        double surface;
        double riverWidth;
        boolean lake;
        /** Raised by a river delta. */
        boolean delta;
        /** Width of the delta channel the column lies in, or 0. */
        double deltaChannel;
        /** A river channel out in the sea, past the coast: sea floor and sea biome. */
        boolean offshore;
        /** Low ground beside a river that its water stands on. */
        boolean flood;
        /** The bed of a stream that has no water most of the year. */
        boolean dryBed;
        /** The stony strip along a mountain lake. */
        boolean shore;
        /** The bare flat along a lake without a way out, or the floor of one that dried up. */
        boolean salt;
        /** Soil by the water that never dries: the strip along a river or a lake, hardly above it. */
        boolean damp;
        /** Fast water above and below a waterfall, and the ground right by it (see {@link #byFall}). */
        boolean rush;
        /** On the cliff by a waterfall: how far its layers of rock stand out, in blocks (see {@link #byFall}). */
        double ledge;
        /** What the ground by a river or in a dry bed is, as a kind of {@link Surface}, or 0 (see {@link #bankOf}). */
        byte bank;
        /** Used by {@link #apply}: see {@link #lakeShore} and {@link #shoreLine}. */
        double smooth;
        /** In a river and right beside it: how strong its current is, 0..1, and which way it runs (a direction of length 1). */
        double power, flowX, flowZ;
        /** How far the water of the nearest river is, in blocks (less than 0 in it, 99 where there is none close by). */
        double beside;
        /** About how many blocks the shore of a lake is away, on land. */
        double lakeside;
        /** Beside a waterfall: from a buttress of rock, 0, to a cleft, 1. */
        double cleft;
        /** How much higher or lower the bank of a brook is here than along its way. */
        double tuft;
        final double[] line = new double[2];
        /** What the steps of {@link #apply} hand on to each other. */
        double riverDist, rag, lakeOff, wetDist, shoreRim, hEff;
        boolean stony, crust, soaked;
        double channel, bed, dryTop, shape1, shape2, wallMin, wallLevel, otherMin, otherLevel;
        int shape1Of;
        /** What the rivers around add to the humidity here, and how much this is the floor of a broad valley, 0..1: see {@link #moisten}. */
        double moist, floor;
        /** How well the roots of trees reach the water of a river here, 0..1: in dry country a strip of woods stands there. */
        double roots;
        /** In a river that runs into the sea: how many blocks past the shoreline the column lies, and how far from the middle, 0..1. */
        double seaward, across;
        /** How much of the ground is sand and gravel here, 0..1; only by the rivers of swamps. */
        double loose;
        double evenOut, lie, spur, fray, broad, open, bedWater, sideWater, rise, calm, beyond;
        /** See {@link #ledge}. */
        double poolFrom, poolTo;
        /** How full the top block of the river's water is here, 1..8: see {@link Piece#slide}. */
        int slide, bedSlide;
        /** River pieces near the column: how many, and for each its distance from the channel's edge, half width, reach, how far outside of its broad valley the column lies (1e9: it has none) and its level. */
        int near;
        double[] nearRiver = new double[80];
        /** For each piece: where along it (0..1) its nearest point lies. */
        double[] nearAt = new double[32];
        /** For {@link Piece#lay}, and for {@link #valleyAround}: how far the points of a middle line are, squared. */
        final double[] plain = new double[3], apart = new double[Piece.AXIS + 1];
        int nearest;
        /** Noise at the column that all rivers near it share, or NaN: how steep the sides of valleys are, which terraces are left, how the steps of the plain stray. */
        double sideLie, sideKept, stray;
        /** The same for how the foot of their sides sways, by the size of the noise. */
        final double[] grain = new double[GRAINS];
    }

    /**
     * Height of a river's bank at a column beside it: a mean of the points of the river about as
     * near as the nearest one. (Of the nearest alone, the bank would jump inside a bend where a
     * steep stream passes twice at different heights.)
     */
    private static double bankNear(Piece p, double x, double z, double nearD) {
        double sum = 0, all = 0, soft = 0.3 + 0.16 * nearD;
        for (int k = 0; k < p.segs; k++) {
            double ax = p.x[k], az = p.z[k], vx = p.x[k + 1] - ax, vz = p.z[k + 1] - az;
            double len2 = vx * vx + vz * vz;
            double tRaw = len2 == 0 ? 0 : ((x - ax) * vx + (z - az) * vz) / len2;
            double t = MathUtil.clamp(tRaw, 0, 1);
            double qx = ax + t * vx - x, qz = az + t * vz - z;
            double past = (Math.sqrt(qx * qx + qz * qz) - nearD) / soft;
            if (past >= 4) continue;
            double w = Math.max(0, 1 - past / 4);
            w *= w * w * w;
            boolean capped = (k == 0 && tRaw < 0) || (k == p.segs - 1 && tRaw > 1);
            sum += w * p.bank((k + (capped ? tRaw : t)) / p.segs);
            all += w;
        }
        return sum / all;
    }

    /**
     * How many blocks further up or down the river its plain takes its level from: where the river comes down by a
     * block, the plain does so along a winding line and not straight across the valley.
     */
    private double astray(double x, double z, double away, Water out) {
        if (away <= 5) return 0;
        if (Double.isNaN(out.stray)) out.stray = 18 * bedNoise.sample(x / 90 + 7.7, z / 90 - 21.9) + 3 * bedNoise.sample(x / 24 - 4.1, z / 24 + 9.6);
        return Math.min(1, (away - 5) / 25) * out.stray;
    }

    /** v, or cap when it is higher; free (0..1) lets that share of what is over the cap through. */
    private static double atMost(double v, double cap, double free) {
        return v <= cap ? v : cap + (v - cap) * free;
    }

    /** Works out how a steep brook comes down to its lake, point by point along it: see {@link Piece#lakeCap}. */
    private void downToLake(Piece p, TerrainEngine.Column c) {
        double[] cap = new double[p.segs + 1], free = new double[p.segs + 1];
        Water w = new Water();
        double len = 0;
        for (int k = 0; k <= p.segs; k++) {
            double x = p.x[k], z = p.z[k];
            if (k > 0) len += Math.hypot(x - p.x[k - 1], z - p.z[k - 1]);
            cap[k] = 1e9;
            Lake wet = lakeAround(x, z, groundAt(x, z, c), 0, Math.floorDiv((int) Math.floor(x), G) - 1, Math.floorDiv((int) Math.floor(z), G) - 1, List.of(), NO_NEAR, w);
            if (wet == null || p.lakeAt != Math.floor(wet.water)) continue;
            double off = Math.max(0, w.wetDist - LAKE_REACH);
            cap[k] = p.lakeAt + overLake(off);
            free[k] = freeOfLake(off, w.lakeOff);
        }
        // (No limit yet where the lake is far: from there on it begins at the level the river has.)
        for (int k = p.segs - 1; k >= 0; k--) if (cap[k] == 1e9) {
            cap[k] = cap[k + 1];
            free[k] = 1;
        }
        if (cap[p.segs] == 1e9) return;
        // (A brook a few blocks over the lake that comes by its shore stays down from there on: it climbed again behind it.)
        if (p.surface(p.spring ? 0.5 : 0, 0, true) <= p.lakeAt + 6) for (int k = 1; k <= p.segs; k++) {
            cap[k] = Math.min(cap[k], cap[k - 1]);
            free[k] = Math.min(free[k], free[k - 1]);
        }
        // (And never lower than further down.)
        for (int k = p.segs - 1; k >= 0; k--) {
            cap[k] = Math.max(cap[k], cap[k + 1]);
            free[k] = Math.max(free[k], free[k + 1]);
        }
        p.length = len;
        p.lakeCap = cap;
        p.lakeFree = free;
    }

    private static final double[] NO_NEAR = {};

    /** The level a river {@code off} blocks from the shore of the lake it runs into has at most, over the lake. */
    private static double overLake(double off) {
        return 0.12 * off + 0.02 * off * off - 0.01;
    }

    /** How much of what is over that level stays. (Less of a limit towards the end of the lake's surroundings: a brook may come from high above.) */
    private static double freeOfLake(double off, double lakeOff) {
        return Math.max(lakeOff, MathUtil.smoothstep(0.25, 1, off / LAKE_BANK));
    }

    /**
     * On its steep way down to a lake the water stands in pools with small falls between them, higher ones where it is
     * steeper: the level over the lake of the pool for a slope that is {@code over} the lake here, or {@code over} itself
     * close above the lake, where the river glides down to it. Into {@code out} goes how high over the lake that pool's edge
     * lies on the slope, and the next one's.
     */
    private static double ledge(double over, Water out) {
        if (!(over >= 2)) return over;
        double edge = 2;
        for (int j = 1; ; j++) {
            double next = edge + Math.min(4, 1.6 + 0.4 * j);
            if (over < next) {
                out.poolFrom = edge;
                out.poolTo = next;
                return Math.floor(edge) + 0.02;
            }
            edge = next;
        }
    }

    /** Whether a lake or sediment may reach a column of the block box. */
    boolean filled(int x0, int z0, int x1, int z1) {
        for (int i = Math.floorDiv(x0, G) - 1; i <= Math.floorDiv(x1, G) + 2; i++) {
            for (int j = Math.floorDiv(z0, G) - 1; j <= Math.floorDiv(z1, G) + 2; j++) {
                long n = id(i, j);
                if (!ocean(n) && (wetLakeAt(n) != null || sediment(n) != Double.NEGATIVE_INFINITY)) return true;
            }
        }
        return false;
    }

    /** Hills keep this far from lakes at most. */
    private static final double LAKE_ROOM = 300;

    /** Lake nodes that may keep hills away from columns of the block box: x, z of each. */
    double[] lakesNear(int x0, int z0, int x1, int z1) {
        double r = LAKE_ROOM;
        int i0 = (int) Math.floor((x0 - r) / G) - 1, i1 = (int) Math.floor((x1 + r) / G) + 1;
        int j0 = (int) Math.floor((z0 - r) / G) - 1, j1 = (int) Math.floor((z1 + r) / G) + 1;
        double[] out = NO_NODES;
        int n = 0;
        for (int i = i0; i <= i1; i++) {
            for (int j = j0; j <= j1; j++) {
                long m = id(i, j);
                if (wetLakeAt(m) == null) continue;
                double x = nodeX(m), z = nodeZ(m);
                if (x < x0 - r || x > x1 + r || z < z0 - r || z > z1 + r) continue;
                if (n + 2 > out.length) out = Arrays.copyOf(out, Math.max(16, out.length * 2));
                out[n++] = x;
                out[n++] = z;
            }
        }
        return n == out.length ? out : Arrays.copyOf(out, n);
    }

    private static final double[] NO_NODES = new double[0];

    /** How much wetter the country is by lakes: 0 a few hundred blocks away, about 0.1 by a small one, 0.2 on the shore of a big one. */
    static double lakeAir(double x, double z, double[] lakes) {
        double sum = 0;
        for (int k = 0; k < lakes.length; k += 2) {
            double dx = lakes[k] - x, dz = lakes[k + 1] - z;
            double near = 1 - (dx * dx + dz * dz) / (LAKE_ROOM * LAKE_ROOM);
            if (near > 0) sum += near * near;
        }
        return 0.3 * sum / (sum + 1.6);
    }

    /** How far the air of a lake is felt down the wind and up the wind, in blocks, and the size of a tile of {@link #lakeWind}. */
    private static final double PLUME = 900, UPWIND = 300;
    private static final int AIR = 128, AIRS = 8, AIR_SLOTS = 32;

    private record Airs(int ti, int tj, float[] wet) {}

    private final AtomicReferenceArray<Airs> airs = new AtomicReferenceArray<>(AIR_SLOTS * AIR_SLOTS);

    /** How much wetter the wind that has blown over lakes makes the country behind them, 0..0.2: a long tongue down the wind. */
    double lakeWind(double x, double z) {
        double gx = x / AIR, gz = z / AIR;
        int i = (int) Math.floor(gx), j = (int) Math.floor(gz), ti = Math.floorDiv(i, AIRS), tj = Math.floorDiv(j, AIRS);
        int slot = (ti & AIR_SLOTS - 1) * AIR_SLOTS + (tj & AIR_SLOTS - 1);
        Airs t = airs.get(slot);
        if (t == null || t.ti != ti || t.tj != tj) airs.set(slot, t = blow(ti, tj));
        int k = (i - ti * AIRS) * (AIRS + 1) + j - tj * AIRS;
        return MathUtil.lerp(gx - i, MathUtil.lerp(gz - j, t.wet[k], t.wet[k + 1]), MathUtil.lerp(gz - j, t.wet[k + AIRS + 1], t.wet[k + AIRS + 2]));
    }

    private Airs blow(int ti, int tj) {
        float[] wet = new float[(AIRS + 1) * (AIRS + 1)];
        double size = AIRS * AIR, x0 = ti * size, z0 = tj * size;
        // (Every second node is enough to tell a big lake from a small one.)
        double[] lakes = NO_NODES;
        int n = 0;
        for (int i = 2 * (int) Math.floor((x0 - PLUME) / (2 * G)); i * (double) G < x0 + size + PLUME; i += 2) {
            for (int j = 2 * (int) Math.floor((z0 - PLUME) / (2 * G)); j * (double) G < z0 + size + PLUME; j += 2) {
                long m = id(i, j);
                if (ocean(m) || wetLakeAt(m) == null) continue;
                if (n + 2 > lakes.length) lakes = Arrays.copyOf(lakes, Math.max(16, lakes.length * 2));
                lakes[n++] = nodeX(m);
                lakes[n++] = nodeZ(m);
            }
        }
        for (int q = 0; n > 0 && q < wet.length; q++) {
            double x = x0 + q / (AIRS + 1) * AIR, z = z0 + q % (AIRS + 1) * AIR, wind = engine.climate().wind(x, z), wx = StrictMath.cos(wind), wz = StrictMath.sin(wind), plume = PLUME * MathUtil.clamp(engine.climate().windForce(x, z), 0.5, 1), sum = 0;
            for (int k = 0; k < n; k += 2) {
                double dx = x - lakes[k], dz = z - lakes[k + 1], along = dx * wx + dz * wz, across = dx * wz - dz * wx;
                double far = along / (along > 0 ? plume : UPWIND), side = across / (280 + 0.25 * Math.max(0, along));
                sum += Math.max(0, 1 - far * far - side * side);
            }
            wet[q] = (float) (0.22 * sum / (sum + 1.2));
        }
        return new Airs(ti, tj, wet);
    }

    /**
     * How moist rivers keep the ground at a column of that height. Water stands in the ground of a valley at the
     * level of its river: the lower the land over it, and the nearer, the more of it reaches the roots. A big
     * river waters a broad strip even in the desert, a brook a narrow one. Sand and gravel let it through, loam does
     * not: so the woods along a river stand in groves, here broad, there none at all. (By the distance alone they
     * were a ribbon of one width.)
     */
    static void moisten(double x, double z, Water w, double ground) {
        double moist = 0, floor = 0, roots = 0, loam = Double.NaN;
        for (int k = 0; k < w.near; k++) {
            double over = ground - w.nearRiver[5 * k + 4], low = 1 - MathUtil.smoothstep(1.5, 8, over), deep = 1 - MathUtil.smoothstep(2, 17, over);
            if (deep <= 0) continue;
            // (With small tongues: the border of sand and grass was a smooth line.)
            if (Double.isNaN(loam)) loam = MathUtil.clamp(2.9 * Surface.islands(0x960FEL, x, z, 85) - 0.7 + 0.5 * (Surface.blob(0x9610EL, (0.8 * x + 0.6 * z) / 12, (0.8 * z - 0.6 * x) / 12) - 0.5)
                    + 0.3 * (Surface.blob(0x9611EL, (0.36 * x - 0.93 * z) / 5, (0.93 * x + 0.36 * z) / 5) - 0.5), 0.05, 1.5);
            // (The edge of a valley's floor is not drawn with a ruler, either.)
            double half = w.nearRiver[5 * k + 1], inside = 1 - MathUtil.smoothstep(-8, 8, w.nearRiver[5 * k + 3] + 24 * (0.75 - loam)), wide = (8 + 5.6 * Math.min(half, 30)) * loam;
            double close = Math.max(inside, 1 - MathUtil.smoothstep(0.4 * wide, wide, w.nearRiver[5 * k]));
            moist = Math.max(moist, low * close * MathUtil.lerp(MathUtil.smoothstep(1.5, 12, half), 0.11, 0.3) * MathUtil.smoothstep(0.1, 0.75, loam));
            floor = Math.max(floor, low * inside);
            // (Further out they thin away slowly: a belt of semi-desert lies between them and the sand.)
            double fade = Math.max(inside, 1 - MathUtil.smoothstep(0.2 * wide, Math.max(0.2 * wide + 4, Math.min(2.1 * wide, w.nearRiver[5 * k + 2] - half - 5)), w.nearRiver[5 * k]));
            roots = Math.max(roots, deep * fade * MathUtil.lerp(MathUtil.smoothstep(1, 2.5, half), 0.6, 1) * MathUtil.smoothstep(0.1, 0.6, loam));
        }
        w.moist = moist;
        w.roots = roots;
        w.floor = floor;
    }

    /**
     * How much of its hills a column keeps, 0..1: none by rivers and lakes, so they lie in open
     * valleys, and all of them a little further out. The higher the hills, the wider the valley,
     * which keeps its sides walkable. Between two rivers what is left is a rounded ridge: by the nearer
     * one alone it had an edge as straight as a knife's.
     */
    double hillRoom(double x, double z, double size, Water w, double[] lakes) {
        double wide = MathUtil.clamp(50 + 2.3 * size, 60, 320);
        double taken = 0;
        for (int k = 0; k < w.near; k++) {
            double d = w.nearRiver[5 * k], half = w.nearRiver[5 * k + 1], beyond = w.nearRiver[5 * k + 3];
            // The floodplain grows with the river; a brook runs in a narrow valley between the
            // hills. (Everything ends before the piece's reach.)
            double brook = 1 - MathUtil.smoothstep(0.85, 1.9, half);
            double from = MathUtil.lerp(brook, 13, 4) + 1.5 * Math.min(half, 40);
            double reach = w.nearRiver[5 * k + 2] - half - 5, to = Math.min(from + wide * (1 - 0.45 * brook), reach);
            double room = MathUtil.smoothstep(from, to, d);
            // (Nor do they stand on the floor of its broad valley or on the terraces.)
            if (beyond < 0.8 * wide) room = Math.min(room, MathUtil.lerp(MathUtil.smoothstep(reach - 110, reach, d), MathUtil.smoothstep(0, 0.8 * wide, beyond), 1));
            if (room <= 0) return 0;
            taken += taken(room);
        }
        double from = LAKE_REACH + 12, room = 1;
        double to = Math.min(LAKE_ROOM, from + wide);
        for (int k = 0; k < lakes.length; k += 2) {
            double dx = lakes[k] - x, dz = lakes[k + 1] - z;
            double d2 = dx * dx + dz * dz;
            if (d2 < to * to) room = Math.min(room, MathUtil.smoothstep(from, to, Math.sqrt(d2)));
        }
        if (room <= 0) return 0;
        taken += taken(room);
        return taken == 0 ? 1 : 1 / Math.sqrt(Math.sqrt(1 + taken));
    }

    private static double taken(double room) {
        double q = 1 / (room * room);
        return q * q - 1;
    }

    /**
     * The shore of a lake at (x, z): bays, a beach, rocks, and what the ground there is made of
     * (shore, salt and damp of {@code out}; smooth is the ground without the rocks). Returns the ground.
     * (Not part of {@link #apply}: no method may pass 8000 bytes of bytecode, for Java never
     * compiles a longer method, and everything would be many times slower. MethodSizeTest checks it.)
     */
    private double lakeShore(double x, double z, int ci, int cj, Lake wet, double wetDist, double level, double rim,
                             double byShore, double rough, double base, Water out) {
        double up = base - (level - 1);
        double bays = 5 * courseNoise.sample(x / 83 + 3.9, z / 83 + 71.2) + 1.7 * courseNoise.sample(x / 31 - 52.6, z / 31 - 4.4);
        // On nearly level ground every bump of a block would be an island and every dip a
        // puddle, hundreds of blocks wide. There the lie of the land as the nodes know it
        // draws one clean line, and the bays move that line instead of the ground.
        shoreLine(x, z, ci, cj, level - 1, out.line);
        // (Only by the water's edge: a slope high above the lake is left as it is.)
        double level0 = (1 - MathUtil.smoothstep(0.05, 0.13, out.line[1])) * (1 - MathUtil.smoothstep(4, 9, Math.abs(out.line[0])));
        double even = byShore * level0 * (1 - MathUtil.smoothstep(5, 11, Math.abs(up - out.line[0])));
        double toLand = out.line[0] / Math.max(out.line[1], 0.012) + 2.6 * bays; // blocks, negative on the water
        if (even > 0) {
            double line = drowned(wet) ? hummocks(wet, x, z, out.line[0], toLand)
                    : toLand < 0 ? Math.min(out.line[0], Math.max(-3.5, 0.11 * toLand)) : Math.max(out.line[0], Math.min(1.7, 0.1 + 0.05 * toLand));
            up = MathUtil.lerp(even, up, line);
        }
        up += byShore * (1 - even) * bays * (0.2 + 0.8 * rough) * (1 - MathUtil.smoothstep(3, 13, Math.abs(up)));
        out.lakeside = 0.6 * Math.max(0, up) / Math.max(out.line[1], 0.05);
        double beach = up >= 0 ? -0.55 * Math.min(up, 3) * (1 - MathUtil.smoothstep(6, 28, up))
                : 0.5 * Math.min(-up, 4) * (1 - MathUtil.smoothstep(4, 14, -up));
        // (Rocks lie in groups, here and there.)
        double group = rough <= 0 ? 0 : rough * MathUtil.smoothstep(0.12, 0.4, courseNoise.sample(x / 74 - 88.3, z / 74 + 27.5));
        double rocks = group <= 0 ? 0 : Math.min(2.4, Math.max(0, bedNoise.sample(x / 9 + 12.7, z / 9 - 66.1) - 0.4) * 8) * group
                * (1 - MathUtil.smoothstep(1, 7, Math.abs(up)))
                * (1 - level0 * MathUtil.smoothstep(5, 15, Math.abs(toLand))); // (a strip, however flat the ground)
        up += byShore * beach;
        out.smooth = Math.max(rim, level - 1 + up);
        up += byShore * rocks;
        base = Math.max(rim, level - 1 + up);
        out.shore = rough > 0.35 && wetDist < LAKE_REACH + 12 && up >= 0 && base < level + 1.9
                && toLand < MathUtil.lerp(level0, 40, 12) + 9 * courseNoise.sample(x / 41 + 11.2, z / 41 - 27.6);
        // Where the lake stood in wetter years it left a narrow band of salt and clay.
        out.salt = wet.outlet == NONE && wet.area < FLOOD_CAP / 2 && up >= 0 && base < level + 1.7
                && toLand < 14 + 16 * courseNoise.sample(x / 58 + 23.1, z / 58 + 90.7);
        out.damp = !out.shore && !out.salt && up >= 0 && base < level + 1.9 && toLand < 7 + 8 * courseNoise.sample(x / 23 - 40.3, z / 23 + 66.8);
        return base;
    }

    /** Some lakes in cool country are meltwater that drowned a land of low hills: islands, creeks and ponds. */
    private boolean drowned(Lake l) {
        return wise(l.pit).heat[idx(l.pit)] < 9 && Hash.unit(Hash.mix(l.pit ^ seed ^ 0xD40B1L)) < 0.4;
    }

    /**
     * The flat edge of such a lake: height over the water of a ground that lies at {@code line}
     * and {@code toLand} blocks from the shore. The hills are all drawn out one way, as ice leaves
     * them, large and small together; on a large lake they are larger. (Nothing smaller than about
     * 15 blocks, or the islands would be crumbs again.)
     */
    private double hummocks(Lake l, double x, double z, double line, double toLand) {
        double way = Math.PI * Hash.unit(Hash.mix(l.pit ^ seed ^ 0x1CEL)), cos = StrictMath.cos(way), sin = StrictMath.sin(way);
        double size = MathUtil.clamp(StrictMath.pow(l.area / 12.0, 0.22), 1, 2.6);
        double along = (x * cos + z * sin) / (1.9 * size), across = (z * cos - x * sin) / (0.85 * size);
        double hill = 5.6 * courseNoise.sample(along / 78 - 7.9, across / 78 + 55.1) + 3 * courseNoise.sample(along / 34 + 81.4, across / 34 - 33.3);
        // Far out only the tops look out of the water, and well inland only the deepest hollows hold any.
        return toLand < 0 ? Math.min(line, Math.max(-2.6, 0.02 * toLand)) + hill : Math.max(line, Math.min(3, 0.03 * toLand)) + hill;
    }

    /** Whether the soil at (x, z), at height ground, is kept damp by a stream or river beside it. */
    private boolean soaked(double x, double z, double ground, List<Piece> pieces, double[] near, int count) {
        for (int i = 0; i < count; i++) {
            Piece p = pieces.get(i);
            if (p.seep != null) {
                // The wet patch around a spring, before there is any open water.
                double away = half(x, z, p.x[p.segs / 2], p.z[p.segs / 2]);
                if (away < 11 && ground < p.pb.top + 2.5 && away < 5 + 7 * bedNoise.sample(x / 11 - 8.3, z / 11 + 71.9)) return true;
            }
            double half = near[i * 3 + 2], gap = near[i * 3] - half;
            if (gap > 8 || half < 0.72 || pieces.get(i).dry || ground >= Math.floor(near[i * 3 + 1] + 1e-4) + 2) continue;
            // (Widest where the brook begins: it comes out of wet ground, not out of a slot in dry sand.)
            if (gap < 1.6 + Math.min(3, 0.2 * half) + 3.4 * (1 - MathUtil.smoothstep(1.3, 2.1, half)) + 2.6 * bedNoise.sample(x / 13 + 51.1, z / 13 - 20.4)) return true;
        }
        return false;
    }

    /**
     * The land around (x, z) as the nodes know it, without anything smaller: into out[0] its height
     * over {@code level}, into out[1] how steeply it rises (blocks per block). (ci, cj) is the
     * corner of the 4x4 window of nodes.
     */
    private void shoreLine(double x, double z, int ci, int cj, double level, double[] out) {
        double r2 = FILL_WIDE * FILL_WIDE, sw = 0, sh = 0, wx = 0, wz = 0, hx = 0, hz = 0;
        for (int a = 0; a < 4; a++) {
            for (int b = 0; b < 4; b++) {
                long m = id(ci + a, cj + b);
                double dx = x - nodeX(m), dz = z - nodeZ(m), q = 1 - (dx * dx + dz * dz) / r2;
                if (q <= 0) continue;
                double w = q * q, up = MathUtil.clamp(Math.max(h(m), sediment(m)) - level, -30, 30);
                double gx = -4 * q * dx / r2, gz = -4 * q * dz / r2; // the weight's own slope
                sw += w;
                sh += w * up;
                wx += gx;
                wz += gz;
                hx += gx * up;
                hz += gz * up;
            }
        }
        if (sw < 1e-6) {
            out[0] = 0;
            out[1] = 1;
            return;
        }
        double s = sh / sw;
        out[0] = s;
        out[1] = Math.hypot(hx - s * wx, hz - s * wz) / sw;
    }

    /**
     * Carves river channels and valleys into {@code h} at (x, z) and fills lakes. Only lowers
     * ground, except for low banks that keep water from leaking out.
     *
     * <p>In steps, each a method of its own: whenever Java meets a place of a new kind (the first
     * lake, the first fall) it throws its fast version of the method away and makes another. For
     * one method with everything in it that took half a second each time, a dozen times over.
     */
    void apply(double x, double z, double h, double detail, List<Piece> pieces, Water out) {
        out.ground = h;
        out.surface = Double.NaN;
        out.deltaChannel = 0;
        // First the nearest point of each piece (for its levee), and how far the column is from
        // the nearest channel of any river.
        double[] near = NEAR.get();
        if (near.length < pieces.size() * 3) {
            near = new double[pieces.size() * 6];
            NEAR.set(near);
        }
        int[] nearK = NEAR_K.get();
        if (nearK.length < pieces.size()) {
            nearK = new int[pieces.size() * 2];
            NEAR_K.set(nearK);
        }
        nearest(x, z, pieces, near, nearK, out);

        // A 4x4 window anchored at the lattice cell holds every node closer than WINDOW blocks,
        // wherever the column is, so nothing jumps when the column crosses into the next cell.
        int ci = Math.floorDiv((int) Math.floor(x), G) - 1, cj = Math.floorDiv((int) Math.floor(z), G) - 1;
        Lake wet = lakeAround(x, z, h, detail, ci, cj, pieces, near, out);
        basinFloor(x, z, h, detail, ci, cj, wet, pieces, near, out);
        double ground = out.ground, surface = out.surface, hEff = out.hEff, riverW = 0, shoreRim = out.shoreRim, wetDist = out.wetDist;
        boolean lake = out.lake;

        // River deltas: low islands and channels built out into the sea in front of a big mouth.
        boolean delta = false;
        if (!lake && h - detail < EngineSettings.SEA_LEVEL + 4) {
            double land = deltaGround(x, z, ground, h - detail, out);
            riverW = out.deltaChannel;
            if (land != ground) {
                ground = land;
                delta = true;
                hEff = Math.max(hEff, land + detail);
            }
        }

        double[] levees = LEVEES.get();
        if (levees.length < pieces.size()) {
            levees = new double[pieces.size() * 2];
            LEVEES.set(levees);
        }
        double preRiver = ground;
        rivers(x, z, h, detail, pieces, near, nearK, levees, wet, preRiver, out);
        double channel = out.channel, bed = out.bed, dryTop = out.dryTop, shape1 = out.shape1, shape2 = out.shape2;
        double wallMin = out.wallMin, wallLevel = out.wallLevel, otherMin = out.otherMin, otherLevel = out.otherLevel;
        int shape1Of = out.shape1Of, count = pieces.size();
        riverW = Math.max(riverW, out.riverWidth);
        boolean flood = false;
        if (wallMin < Double.POSITIVE_INFINITY) {
            // (The rounding of the corner must not push level ground under the water.)
            double corner = Math.min(ground, wallMin);
            ground = Math.max(MathUtil.smoothMin(ground, wallMin, 3), Math.min(corner, wallLevel + 0.05));
            // Low ground beside a river, under its water: only where nothing lower is near.
            flood = !lake && !delta && out.deltaChannel == 0 && Double.isNaN(channel) && wallMin < wallLevel
                    && ground < wallLevel && ground > wallLevel - 1.5 && preRiver > wallLevel
                    && (otherMin > wallLevel || otherLevel == wallLevel);
            if (flood) surface = wallLevel + 0.5;
            else if (ground < wallLevel && preRiver > wallLevel) ground = wallLevel + 0.05;
            // The valley of a river that runs lower than a lake does not cut through its shore or bed.
            if (ground < shoreRim) {
                ground = shoreRim;
                flood = false;
            }
        }
        double bankTo = Double.NEGATIVE_INFINITY, bankOver = Double.NEGATIVE_INFINITY, bankDry = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < count; i++) {
            if (levees[i] == Double.NEGATIVE_INFINITY) continue;
            double cap = i == shape1Of ? shape2 : shape1;
            // Right by its own channel a stream keeps its bank even where a lower valley cuts the
            // land beside it: otherwise its water would spill down into that valley.
            // (Fading out over a few blocks, so the bank slopes down instead of ending in a wall.)
            double own = 1 - MathUtil.smoothstep(2, 9, near[i * 3] - near[i * 3 + 2]);
            double capped = Math.min(levees[i], cap);
            double bank = capped + (levees[i] - capped) * own;
            // Beside a lake that lies lower the bank comes down to the shore right behind the
            // stream, or it would end over the lake as a wall.
            if (wet != null) {
                double off = Math.max(0, wetDist - LAKE_REACH);
                double shore = atMost(bank, Math.floor(wet.water) + 2 + 0.25 * off, MathUtil.smoothstep(0.25, 1, off / LAKE_BANK));
                bank = MathUtil.lerp(MathUtil.smoothstep(1.5, 9, near[i * 3] - near[i * 3 + 2]), bank, shore);
            }
            bankTo = Math.max(bankTo, bank);
            if (Math.floor(near[i * 3 + 1] + 1e-4) > wallLevel) bankOver = Math.max(bankOver, bank);
            // (One block higher is the same stream a step further up; the bank right by it is raised with the surface.)
            if (Math.floor(near[i * 3 + 1] + 1e-4) > dryTop + 1) bankDry = Math.max(bankDry, bank);
        }
        // The bank of a stream that runs higher slopes down into the marsh; it does not end there.
        if (flood && ground < bankOver) {
            flood = false;
            surface = Double.NaN;
        }
        // A river entering a lake joins it: the lake keeps its level over the channel. (Letting
        // the river keep a lower water there stood walls of lake water beside it.)
        boolean basin = lake, dryBed = false;
        if (!Double.isNaN(channel)) {
            // The channel keeps its own shape: deeper ground is filled up to the bed, so a river
            // on its deposits is not a deep trench. Inside a lake basin it only digs: filling
            // there would stand a wall of the bed's height beside the lake floor.
            if (basin) {
                ground = Math.min(ground, bed);
            } else if (preRiver < EngineSettings.SEA_LEVEL - 1) {
                // Out in the sea the channel does not build up the floor, and it fades away as the
                // water deepens: no trench or raised tongue ending abruptly off the coast.
                double deep = MathUtil.smoothstep(1, 7, EngineSettings.SEA_LEVEL - 1 - preRiver);
                ground = MathUtil.lerp(deep, Math.min(preRiver, bed), preRiver);
            } else {
                ground = bed;
            }
            if (!lake) surface = channel;
        } else if (dryTop < Double.POSITIVE_INFINITY && !lake && !flood && out.deltaChannel == 0 && preRiver >= EngineSettings.SEA_LEVEL - 1) {
            // Where the bed goes on from water at its own level it stays open, level with that
            // water; only a stream that runs higher keeps its bank across it.
            dryBed = bankDry <= dryTop;
            // (It only digs: a gully never runs along a dam.)
            ground = Math.max(Math.min(dryTop, ground), dryBed ? Math.min(bankTo, dryTop) : bankTo);
        } else if (!lake && !flood && ground < bankTo && out.deltaChannel == 0) {
            // (A levee never fills a delta channel: that would cut the river off from its delta.)
            ground = bankTo;
        }
        // Fills, banks and levees fade out towards the sea, which is not shaped here.
        // (Growing faster further up: a river on the floor of a deep filled basin needs all of it.)
        double above = Math.max(0, hEff - detail - (EngineSettings.SEA_LEVEL - 1));
        double maxRaise = above * (1.5 + 0.08 * above);
        if (ground > hEff + maxRaise) ground = hEff + maxRaise;
        out.ground = ground;
        out.surface = surface;
        out.riverWidth = riverW;
        if (lake || Double.isNaN(channel) || surface != channel) out.slide = 8;
        out.lake = lake;
        out.delta = delta;
        out.flood = flood;
        out.dryBed = dryBed;
        out.shore = out.stony && !lake && Double.isNaN(surface) && !dryBed;
        out.salt = out.crust && !lake && Double.isNaN(surface) && !dryBed;
        // (Its dark bed runs out as a tongue, and along its banks the sand of the sea comes in: not one line from shore to shore.)
        out.offshore = !lake && !Double.isNaN(channel) && channel < EngineSettings.SEA_LEVEL && (preRiver < EngineSettings.SEA_LEVEL - 7
                || out.seaward > -60 && out.seaward > -26 + 46 * (1 - out.across * out.across) + 20 * grains(x, z, 26));
        out.damp = !lake && Double.isNaN(surface) && !dryBed && !out.shore && !out.salt && (out.soaked || soaked(x, z, ground, pieces, near, count));
        out.bank = lake || !Double.isNaN(surface) || delta ? 0 : bankOf(x, z, ground, dryBed, out.damp, pieces, near, nearK, count);
        if (out.bank == 0 && !lake && !delta && !dryBed && Double.isNaN(surface) && inValley(ground, out)) out.bank = Surface.EARTH;
        out.rush = !lake && !delta && byFall(x, z, h, pieces, near, nearK, count, out);
    }

    /** First step of {@link #apply}: the nearest point of every piece, into near (distance, bank there, half width) and nearK (its segment). */
    private void nearest(double x, double z, List<Piece> pieces, double[] near, int[] nearK, Water out) {
        double riverDist = Double.MAX_VALUE, rag = 0;
        int pi = 0, near2 = 0;
        if (out.nearAt.length < pieces.size()) out.nearAt = new double[pieces.size() * 2];
        for (Piece p : pieces) {
            double nearD = Double.MAX_VALUE, nearTg = 0, nearHalf = 0;
            int segs = p.segs, nk = 0;
            double ox = Math.max(0, Math.max(p.minX - x, x - p.maxX)), oz = Math.max(0, Math.max(p.minZ - z, z - p.maxZ));
            if (ox * ox + oz * oz >= p.reach * p.reach) {
                // Too far away to matter.
                nearK[pi] = 0;
                near[pi * 3] = 1e9;
                near[pi * 3 + 1] = near[pi * 3 + 2] = 0;
                pi++;
                continue;
            }
            double pool = p.pool ? poolShore(x, z) : 1;
            for (int k = 0; k < segs; k++) {
                if (k % Piece.B == 0) {
                    // Blocks of segments that are all farther than the nearest one so far.
                    int b = k / Piece.B;
                    double ex = Math.max(0, Math.max(p.bx0[b] - x, x - p.bx1[b])), ez = Math.max(0, Math.max(p.bz0[b] - z, z - p.bz1[b]));
                    if ((ex * ex + ez * ez) * (1 - 1e-9) > nearD) {
                        k += Piece.B - 1;
                        continue;
                    }
                }
                double ax = p.x[k], az = p.z[k], vx = p.x[k + 1] - ax, vz = p.z[k + 1] - az;
                double len2 = vx * vx + vz * vz;
                double tRaw = len2 == 0 ? 0 : ((x - ax) * vx + (z - az) * vz) / len2;
                double t = MathUtil.clamp(tRaw, 0, 1);
                double qx = ax + t * vx - x, qz = az + t * vz - z;
                double d = qx * qx + qz * qz;
                if (d < nearD) {
                    nearD = d;
                    nk = k;
                    // Behind either end of the piece, measure along the river beyond it.
                    boolean capped = (k == 0 && tRaw < 0) || (k == segs - 1 && tRaw > 1);
                    nearTg = (k + (capped ? tRaw : t)) / segs;
                    nearHalf = p.wide(k, t) * 0.5;
                }
            }
            nearD = Math.sqrt(nearD);
            nearHalf *= poolAt(pool, nearD, nearHalf);
            if (!p.falls() && nearD - nearHalf < 10) {
                if (rag == 0) rag = raggedAt(x, z);
                nearHalf = ragged(rag * p.frayed(), nearD, nearHalf) + p.worn(p.square(MathUtil.clamp(nearTg, 0, 1), x, z, nearD, nearHalf));
            } else if (p.falls() && nearD - nearHalf < 12) {
                nearHalf = p.basin(p.square(MathUtil.clamp(nearTg, 0, 1), x, z, nearD, nearHalf), nearHalf, crag(x, z)); // (the banks stand around its pool)
            }
            nearK[pi] = nk;
            out.nearAt[pi] = nearTg;
            if (p.spring && p.w[segs / 2] > 4) {
                // The bank goes around the source's pool, wherever on the course the nearest point is.
                for (int k = segs / 2; k <= segs / 2 + 2; k++) {
                    double away = half(x, z, p.x[k], p.z[k]), r = 0.5 * p.w[k];
                    if (r > 2) nearHalf = Math.max(nearHalf, nearD - Math.max(0, away - r * poolAt(pool, away, r)));
                }
            }
            near[pi * 3] = nearD;
            near[pi * 3 + 1] = nearD - nearHalf < 16 && nearD > nearHalf ? bankNear(p, x, z, nearD) : p.bank(nearTg);
            // (Where the lip of a small fall lies aslant to the brook the bank holds the water as far as it reaches.)
            if (p.squared() && nearD < nearHalf + 4) near[pi * 3 + 1] = Math.max(near[pi * 3 + 1], p.bank(p.square(MathUtil.clamp(nearTg, 0, 1), x, z, nearD, nearHalf)));
            if (p.spring && nearTg < 0.5) {
                // The dry hollow above a source has no water to hold: the bank falls off along it,
                // measured from the source, however steep the hollow itself is. (Its pool has a bank all around.)
                double held = p.pool ? 0.5 * p.w[segs / 2] * (1 + POOL_SHORE) + 1.5 : 0;
                double sx = p.x[segs / 2] - x, sz = p.z[segs / 2] - z;
                near[pi * 3 + 1] = Math.min(near[pi * 3 + 1], p.bank(0.5) + 1 - 1.2 * Math.max(0, Math.sqrt(sx * sx + sz * sz) - Math.max(nearD, held)));
            }
            near[pi * 3 + 2] = nearHalf;
            riverDist = Math.min(riverDist, nearD - nearHalf);
            if (nearD < p.reach) {
                if (5 * near2 + 5 > out.nearRiver.length) out.nearRiver = Arrays.copyOf(out.nearRiver, out.nearRiver.length * 2);
                // (The piece's middle width, not the one at the nearest point: that point can
                // move along the river from one column to the next.)
                double mid = 0.5 * p.w[segs / 2];
                out.nearRiver[5 * near2] = nearD - mid;
                out.nearRiver[5 * near2 + 1] = mid;
                out.nearRiver[5 * near2 + 2] = p.reach;
                out.nearRiver[5 * near2 + 3] = 1e9;
                out.nearRiver[5 * near2 + 4] = near[pi * 3 + 1];
                near2++;
            }
            pi++;
        }
        out.near = near2;
        out.riverDist = riverDist;
        out.rag = rag;
    }

    /** Second step: the lake at the column, or by it, and its shore. Null if there is none. */
    private Lake lakeAround(double x, double z, double h, double detail, int ci, int cj, List<Piece> pieces, double[] near, Water out) {
        out.lakeside = 99;
        double ground = h, surface = Double.NaN;
        boolean lake = false;
        // Lakes: the distance to the nearest wet node shapes a tent-like rim (the bed rises to the
        // level at the edge of the nodes' reach, then a bank slopes down to the land).
        Lake wet = null;
        double shoreRim = Double.NEGATIVE_INFINITY;
        boolean stony = false, salt = false, soaked = false;
        double outDist = 1e9; // to the nearest river
        // How far rivers here are left alone by the lake they run to (see lakeCap); how far this is the country of one lake only.
        double lakeOff = 0, alone = 1;
        double wetDist = LAKE_REACH + LAKE_BANK, lowDist = Double.MAX_VALUE;
        for (int a = 0; a < 4; a++) {
            for (int b = 0; b < 4; b++) {
                long m = id(ci + a, cj + b);
                Lake l = wetLakeAt(m);
                if (l == null) continue;
                double dx = nodeX(m) - x, dz = nodeZ(m) - z;
                double d = Math.sqrt(dx * dx + dz * dz);
                if (d < wetDist) {
                    wet = l;
                    wetDist = d;
                }
            }
        }
        if (wet != null) {
            // Halfway to a lake at another level neither of the two pulls a river down to it, or
            // the valley would have a straight step there. And the river comes down to the shore,
            // not to a place in the hills behind it.
            double other = 1e9;
            for (int a = 0; a < 4; a++) {
                for (int b = 0; b < 4; b++) {
                    long m = id(ci + a, cj + b);
                    Lake l = wetLakeAt(m);
                    if (l != null && Math.floor(l.water) != Math.floor(wet.water)) other = Math.min(other, half(nodeX(m), nodeZ(m), x, z));
                }
            }
            alone = 1 - (1 - MathUtil.smoothstep(4, 44, other - wetDist)) * (1 - MathUtil.smoothstep(170, 205, other));
            lakeOff = Math.max(1 - alone, MathUtil.smoothstep(6, 40, h - detail - wet.water));
            // Land lower than the lake close by (the valley its river leaves through): the shore
            // lies halfway to it, or the lake would hang over the valley like a shelf.
            for (int a = 0; a < 4; a++) {
                for (int b = 0; b < 4; b++) {
                    long m = id(ci + a, cj + b);
                    // (A river that leaves the lake counts with its water, below the land there.)
                    if (wetLakeAt(m) != null || ocean(m) && ground(m) >= wet.water - 2
                            || !ocean(m) && Math.min(ground(m), stream(m) == WATER ? surf(m) : ground(m)) >= wet.water - 2) continue;
                    double dx = nodeX(m) - x, dz = nodeZ(m) - z;
                    lowDist = Math.min(lowDist, Math.sqrt(dx * dx + dz * dz));
                }
            }
            // (Far nodes have no effect, so nothing jumps when the window moves on.)
            if (lowDist < 127) {
                // (Behind the shore the land goes down gently, like an old moraine.)
                double off = lowDist - wetDist + 15 * courseNoise.sample(x / 46 + 5.7, z / 46 - 33.2) + 6 * courseNoise.sample(x / 17 - 9.4, z / 17 + 2.9);
                double shore = LAKE_REACH - (off > 0 ? 0.8 : 0.4) * off;
                if (shore > wetDist) wetDist += (shore - wetDist) * (1 - MathUtil.smoothstep(98, 127, lowDist));
            }
            // The same beside a river that runs lower than the lake, for instance in the gap it cut
            // through the rim: a rim stays between them. (By degrees, as the river comes down.)
            // (Every segment counts, not only the nearest point of a river: that one can jump.)
            for (int i = 0; i < pieces.size(); i++) {
                Piece p = pieces.get(i);
                outDist = Math.min(outDist, near[i * 3] - near[i * 3 + 2]);
                if (p.bankLow >= wet.water - 1 || near[i * 3] - near[i * 3 + 2] > 0.5 * LAKE_BANK + LAKE_REACH) continue;
                for (int k = 0; k < p.segs; k++) {
                    double ax = p.x[k], az = p.z[k], vx = p.x[k + 1] - ax, vz = p.z[k + 1] - az;
                    double len2 = vx * vx + vz * vz;
                    double t = len2 == 0 ? 0 : MathUtil.clamp(((x - ax) * vx + (z - az) * vz) / len2, 0, 1);
                    double lower = MathUtil.clamp((wet.water - MathUtil.lerp(t, p.bankAt[k], p.bankAt[k + 1]) - 1) / 4, 0, 1);
                    if (lower <= 0) continue;
                    double d = Math.hypot(ax + t * vx - x, az + t * vz - z) - 0.5 * MathUtil.lerp(t, p.w[k], p.w[k + 1]);
                    // (Gently: the outlet of a lake is a wide low gap, not a slot between walls.)
                    wetDist = Math.max(wetDist, LAKE_REACH + LAKE_BANK - 1.1 * d - 60 * (1 - lower));
                }
            }
            if (wetDist >= LAKE_REACH + LAKE_BANK) wet = null;
        }
        if (wet != null) {
            double level = Math.floor(wet.water), rough = wet.rough;
            // The land itself holds the lake (see spill). Only in the few places where the ground
            // behind the shore is lower after all there is a low uneven bank, gentle behind.
            double beyond = Math.max(0, wetDist - LAKE_REACH), past = Math.max(0, beyond - 7);
            double ridge = beyond <= 0 ? 0 : MathUtil.clamp(1.2 + 1.1 * courseNoise.sample(x / 67 + 61.3, z / 67 - 17.7)
                    + 0.5 * courseNoise.sample(x / 29 - 40.2, z / 29 + 8.4), 0.6, 2.2) * MathUtil.smoothstep(0, 10, beyond) * MathUtil.smoothstep(2, 22, outDist);
            double rim = wetDist < LAKE_REACH ? level - 0.5 * (LAKE_REACH - wetDist)
                    : level + ridge - 0.3 * past - 0.01 * past * past - 0.6 * MathUtil.sq(Math.max(0, beyond - 28));
            double base = Math.max(ground - detail, rim);
            // The line of the shore. Headlands and bays; a narrow beach just above the water and a
            // shallow shelf just under it, then the slope goes on; rocks standing at the edge.
            // (Nor does it flatten the higher land halfway to the other one: that ended in a ledge as straight as a ruler.)
            double byShore = (1 - MathUtil.smoothstep(LAKE_REACH, LAKE_REACH + 22, wetDist)) * MathUtil.lerp(MathUtil.smoothstep(1, 4, base - level), 1, alone);
            double smooth = base; // without the rocks
            if (byShore > 0 && base - (level - 1) > -16 && base - (level - 1) < 30) {
                base = lakeShore(x, z, ci, cj, wet, wetDist, level, rim, byShore, rough, base, out);
                smooth = out.smooth;
                stony = out.shore;
                salt = out.salt;
                soaked = out.damp;
            }
            if (wetDist < LAKE_REACH && base < level - 1) {
                // Lake bed: bumps fade out towards the shore, at least one block of water.
                double fade = MathUtil.clamp((level - base) / 4, 0, 1);
                ground = Math.max(rim, Math.min(base + detail * fade, level - 1.01));
                surface = level - 0.01;
                lake = true;
                shoreRim = ground;
            } else {
                // Shore: bumps fade in away from the water line, so it is clean on both sides.
                double fade = Math.max(MathUtil.smoothstep(0, 7, smooth - level),
                        MathUtil.smoothstep(LAKE_REACH + LAKE_BANK - 16, LAKE_REACH + LAKE_BANK, wetDist));
                ground = Math.max(rim, base + detail * fade);
                // (The river may cut through the ridge, down to the lake's level.)
                shoreRim = wetDist < LAKE_REACH ? Math.max(rim, Math.min(ground, level)) : rim - ridge;
            }
        }
        out.ground = ground;
        out.surface = surface;
        out.lake = lake;
        out.wetDist = wetDist;
        out.lakeOff = lakeOff;
        out.shoreRim = shoreRim;
        out.stony = stony;
        out.crust = salt;
        out.soaked = soaked;
        return wet;
    }

    /** Third step: hollows that sediment has filled up. */
    private void basinFloor(double x, double z, double h, double detail, int ci, int cj, Lake wet, List<Piece> pieces, double[] near, Water out) {
        double ground = out.ground;
        boolean lake = out.lake, salt = out.crust;
        // The land that counts for how far from the sea a column is: a basin filled up with sediment
        // is land, however far below sea level its rock lies.
        double hEff = h;
        // Sediment-filled basins: a smooth blend of the filled nodes around, weighted by
        // distance. Towards the basin edge the floor sinks under the slopes instead of ending.
        double top = 0;
        for (int a = 0; a < 4; a++) {
            for (int b = 0; b < 4; b++) top = Math.max(top, sediment(id(ci + a, cj + b)));
        }
        // (The shelf of a lake in such a basin is that sediment too, and so is the shore of any lake:
        // cut down to the low land by the sea, it would leave the water standing as a wall.)
        // (Under the water as well: without it the shelf around an island broke off into the old sea floor.)
        if (wet != null) hEff = Math.max(h, ground);
        if (!lake) {
            double wAll = 0, wSed = 0, sum = 0, vAll = 0, vSed = 0, vSum = 0, vPan = 0, wHigh = 0;
            for (int a = 0; a < 4; a++) {
                for (int b = 0; b < 4; b++) {
                    long m = id(ci + a, cj + b);
                    double dx = nodeX(m) - x, dz = nodeZ(m) - z;
                    double d = Math.sqrt(dx * dx + dz * dz);
                    if (d >= FILL_WIDE) continue;
                    double w = d >= FILL_REACH ? 0 : MathUtil.smoothstep(FILL_REACH, G * 0.5, d);
                    double v = MathUtil.sq(1 - d / FILL_WIDE);
                    wAll += w;
                    vAll += v;
                    double sed = sediment(m);
                    if (sed == Double.NEGATIVE_INFINITY) {
                        // (Between high slopes the floor goes on to their foot: in a narrow valley it
                        // would sink on both sides of the river and leave it on a dam.)
                        if (top > 0 && !ocean(m)) wHigh += w * MathUtil.smoothstep(top, top + 12, h(m));
                        continue;
                    }
                    wSed += w;
                    sum += w * sed;
                    vSed += v;
                    vSum += v * sed;
                    if (pan(m)) vPan += v;
                }
            }
            // Between nodes that stand far apart there is less than one node's worth of weight. The
            // nodes a little further off make up for it, or the floor would have holes there.
            if (wAll < 1 && vAll > 0) {
                double v = (1 - wAll) / vAll;
                wSed += v * vSed;
                sum += v * vSum;
            }
            if (wSed > 0) {
                double f = Math.min(1, (wSed + 0.6 * wHigh) / Math.max(wAll, 1));
                // (The last term has no lower limit: beside a deep drop the floor must fade out too.)
                double floor = sum / wSed, fill = floor - 50 * (1 - f) * (1 - f) - 12 * (1 - f) - 3 * (1 / f - 1) + 0.35 * detail;
                // The river that filled the basin runs on a broad plain of its own sediment, also where few nodes
                // are filled. (Without it, it ran over the hollows between them on a narrow dam.)
                for (int i = 0; i < pieces.size() && f < 1; i++) {
                    Piece p = pieces.get(i);
                    double gap = near[i * 3] - near[i * 3 + 2];
                    if (p.fill == null || gap > 170) continue;
                    double tg = MathUtil.clamp(out.nearAt[i], 0, 1), part = tg < 0.5 ? MathUtil.lerp(2 * tg, p.fill[0], p.fill[1]) : MathUtil.lerp(2 * tg - 1, p.fill[1], p.fill[2]);
                    double most = Math.min(floor, near[i * 3 + 1] + 2.4) - 24 * (1 - part) + 0.35 * detail;
                    if (most <= fill) continue;
                    double past = Math.max(0, gap - 22 - 9 * bedNoise.sample(x / 60 + 33.8, z / 60 - 14.6));
                    fill = Math.max(fill, most - 0.0009 * past * past);
                }
                if (ground < fill) {
                    ground = fill;
                    // (Only the floor itself, with an uneven edge; the slopes around it stay sand.)
                    if (vPan > 0) salt = vPan / vAll > 0.62 + 0.2 * courseNoise.sample(x / 96 + 7.7, z / 96 - 81.3) + 0.08 * courseNoise.sample(x / 27 - 14.9, z / 27 + 36.2);
                }
                hEff = Math.max(hEff, fill + 0.65 * detail);
            }
        }
        out.ground = ground;
        out.hEff = hEff;
        out.crust = salt;
    }

    /** The step before the last: the channels, banks and valleys of the rivers. (levees gets the bank of every piece.) */
    private void rivers(double x, double z, double h, double detail, List<Piece> pieces, double[] near, int[] nearK, double[] levees, Lake wet, double preRiver, Water out) {
        // Rivers, segment by segment: each segment has its own channel and valley, and the ground
        // is their smooth minimum. (Taking only the nearest point would jump inside bends.)
        // Water in a channel: each piece's own (from its nearest segment). Where the channels of
        // two rivers overlap at a confluence, the bigger river's water: the tributary ends at its
        // bank in one clean line, no patchwork of two levels. (Equal rivers: the lower water.)
        double channel = Double.NaN, channelW = 0, riverW = 0;
        double riverDist = out.riverDist, rag = out.rag, wetDist = out.wetDist, lakeOff = out.lakeOff;
        double bed = Double.POSITIVE_INFINITY, dryTop = Double.POSITIVE_INFINITY;
        // Per piece: its lowest shape here and its highest levee. A levee may not rise above
        // another river's shape, or a higher stream would wall off a lower one.
        double shape1 = Double.POSITIVE_INFINITY, shape2 = Double.POSITIVE_INFINITY;
        int shape1Of = -1, pieceIndex = -1;
        // The lowest valley wall of all segments. Blending the ground with each segment in turn
        // would sink the floodplain below every wall where many segments are equally near (in a
        // bend, at a confluence): a trench behind a ridge along the river.
        double wallMin = Double.POSITIVE_INFINITY, valleyOff = 1e9, arm = 99;
        out.sideLie = out.stray = Double.NaN;
        Arrays.fill(out.grain, Double.NaN);
        // Next to a river the walls step with its falls; further out they follow the even slope,
        // so a fall makes a cliff around itself, not a scarp across the whole valley.
        double evenOut = MathUtil.smoothstep(6, 46, riverDist);
        // How high the land beside the water stands differs from place to place, here by a block or two.
        double lie = 0;
        // Valley sides are not a copy of the river's course at a fixed distance: spurs reach towards
        // the water, hollows cut back between them (here in blocks, positive: the side is closer).
        double spur = 0;
        // Nor has the level strip by the water one width: here the slope begins right at the edge,
        // there a small meadow lies between them.
        double broad = 1;
        // Some stretches run in a hollow: the slope begins at the water and rounds off into the meadow.
        double open = 0;
        if (riverDist < 170) {
            open = MathUtil.smoothstep(-0.12, 0.22, bedNoise.sample(x / 390 + 52.4, z / 390 - 71.6));
            spur = 9 * bedNoise.sample(x / 71 - 23.6, z / 71 + 15.8) * MathUtil.smoothstep(170, 120, riverDist) * MathUtil.smoothstep(0.5, 6, riverDist);
            broad = 1 + MathUtil.clamp(2.6 * bedNoise.sample(x / 52 - 14.2, z / 52 + 63.7) + 1.2 * bedNoise.sample(x / 21 + 39.9, z / 21 - 5.6), -0.9, 1.6)
                    * MathUtil.smoothstep(170, 120, riverDist);
            double low = 2.2 * bedNoise.sample(x / 210 + 31.3, z / 210 - 12.9);
            lie = (low + 1.2 * bedNoise.sample(x / 63 - 7.1, z / 63 + 44.4))
                    * MathUtil.smoothstep(170, 90, riverDist);
            // (Not where the land lies so low that the river floods it. By the large waves of the land alone: over a short way the side would stand up as a fold.)
            open *= MathUtil.smoothstep(-1.5, -0.2, low);
        }
        out.evenOut = evenOut;
        out.lie = lie;
        // (And on every side small folds, steep or not: without them it came down in even steps, like a staircase.)
        out.fray = riverDist >= 300 ? 0 : (4.6 * bedNoise.sample(x / 24 + 8.8, z / 24 - 37.3) + 1.8 * bedNoise.sample(x / 9.5 - 4.4, z / 9.5 + 27.9))
                * MathUtil.smoothstep(300, 240, riverDist) * MathUtil.smoothstep(1, 9, riverDist);
        out.tuft = riverDist > 14 ? 0 : 1.2 * bedNoise.sample(x / 15 - 3.9, z / 15 + 6.2);
        out.spur = spur;
        out.broad = broad;
        out.open = open;
        // (Its river's level, and the lowest wall of a river at another level.)
        double wallLevel = 0, otherMin = Double.POSITIVE_INFINITY, otherLevel = 0;
        int nearIndex = -1;
        for (Piece p : pieces) {
            pieceIndex++;
            levees[pieceIndex] = Double.NEGATIVE_INFINITY;
            double shape = Double.POSITIVE_INFINITY;
            double nearD = near[pieceIndex * 3], nearS = near[pieceIndex * 3 + 1], nearHalf = near[pieceIndex * 3 + 2];
            if (nearD >= p.reach) continue;
            nearIndex++;
            boolean falls = p.falls();
            // A river comes down to its lake before the shore, in rapids that get gentler towards
            // it, instead of ending over the lake as a step.
            double lakeCap = Double.POSITIVE_INFINITY, lakeFree = 0, bankCap = lakeCap, bankFree = 0;
            if (wet != null && !falls && p.lakeCap == null && p.lakeAt == Math.floor(wet.water)) {
                double off = Math.max(0, wetDist - LAKE_REACH);
                lakeCap = p.lakeAt + overLake(off);
                lakeFree = freeOfLake(off, lakeOff);
                nearS = atMost(nearS, lakeCap, lakeFree);
                // (The banks hold the pool a little further up: see ledge.)
                bankCap = p.lakeAt + overLake(off + Piece.LAG);
                bankFree = freeOfLake(off + Piece.LAG, lakeOff);
            }
            int segs = p.segs;
            double pool = p.pool ? poolShore(x, z) : 1;
            double pieceDist = Double.MAX_VALUE, pieceWater = Double.NaN, pieceW = 0, pieceBed = Double.POSITIVE_INFINITY, pieceDeep = Double.POSITIVE_INFINITY, pieceSea = -1e9, pieceAcross = 0;
            int pieceSlide = 8;
            double crag = falls ? crag(x, z) : 0;
            if (p.boggy) out.loose = 1 - MathUtil.smoothstep(0.2, 0.6, 2.9 * Surface.islands(0x960FEL, x, z, 85) - 0.7); // (see moisten)
            if (falls) out.cleft = MathUtil.clamp(0.5 + 1.2 * bedNoise.sample(x / 22 + 8.2, z / 22 - 44.6), 0, 1);
            double nearRise = 1, nearCalm = 0;
            // Far parts of a long piece cannot shape this column: blocks of segments whose lowest
            // possible wall is no lower than a wall already found are skipped (the result is
            // exactly the same, only cheaper). The nearest block goes first to find that wall.
            int first = nearK[pieceIndex] / Piece.B;
            double pieceWallMin = Double.POSITIVE_INFINITY;
            for (int it = -Piece.B; it < segs; it++) {
                int k;
                if (it < 0) {
                    k = first * Piece.B + it + Piece.B;
                    if (k >= segs) continue;
                } else {
                    k = it;
                    int b = k / Piece.B;
                    if (b == first) continue;
                    if (k % Piece.B == 0 && !falls && lakeCap == Double.POSITIVE_INFINITY && pieceWallMin < Double.POSITIVE_INFINITY && wallBound(p, b, x, z, h - detail, spur, out.fray, broad) >= pieceWallMin) {
                        it += Piece.B - 1;
                        continue;
                    }
                }
                double ax = p.x[k], az = p.z[k], vx = p.x[k + 1] - ax, vz = p.z[k + 1] - az;
                double len2 = vx * vx + vz * vz;
                double tRaw = len2 == 0 ? 0 : ((x - ax) * vx + (z - az) * vz) / len2;
                double t = MathUtil.clamp(tRaw, 0, 1);
                double qx = ax + t * vx - x, qz = az + t * vz - z;
                double d = Math.sqrt(qx * qx + qz * qz);
                if (d >= p.reach) continue;
                double tg = (k + t) / segs;
                // Behind the start of a segment the banks follow the river further upstream: the
                // segment below a fall must not carve its lower valley back past the lip.
                double tgBack = (k + Math.min(t, tRaw)) / segs;
                double bw = p.wide(k, t);
                if (p.pool) bw *= poolAt(pool, d, 0.5 * bw);
                if (p.squared()) {
                    tg = p.square(tg, x, z, d, 0.5 * bw);
                    tgBack = Math.min(tgBack, p.square(tgBack, x, z, d, 0.5 * bw));
                }
                double half = falls ? p.basin(tg, bw * 0.5, crag) : ragged(rag * p.frayed(), d, bw * 0.5) + p.worn(tg);
                double bank = atMost(p.bank(tgBack), bankCap, bankFree);
                // How sharply the river bends here, -1..1 (positive: turning towards the side
                // where (v x q) >= 0 is the outer bank).
                // (Streams under ~6 blocks keep a plain bed: there the difference would not show,
                // and a stretched shallow side would leave their edges dry.)
                double bend = MathUtil.clamp(MathUtil.lerp(t, p.k[k], p.k[k + 1]) * bw * 1.6, -1, 1) * MathUtil.smoothstep(4, 8, bw);
                // (Where a brook thins out to nothing above its source there is no water: it would
                // stand in single blocks.)
                boolean bed1 = d < half && half >= 0.72;
                double cross = vx * qz - vz * qx; // positive on one side of the river, negative on the other
                if (bed1 && p.dry) {
                    // A dry bed: level ground where the water would stand, with a bar here and there.
                    double bs = Math.floor(atMost(p.surface(tg, d, true), lakeCap, lakeFree) + 1e-4) + 0.05;
                    if (bedNoise.sample(x / 9 + 3.3, z / 9 - 8.1) > 0.6) bs++;
                    dryTop = Math.min(dryTop, bs);
                    shape = Math.min(shape, bs);
                } else if (!bed1 && p.margin != null && d < half + MathUtil.lerp(t, p.margin[k], p.margin[k + 1])) {
                    // Beside a trickle that comes out of a dry bed or sinks into one: that bed.
                    double bs = Math.floor(atMost(p.surface(tg, d, true), lakeCap, lakeFree) + 1e-4) + 0.05;
                    dryTop = Math.min(dryTop, bs);
                    shape = Math.min(shape, bs);
                } else if (bed1) {
                    double bk = channelBed(x, z, p, k, t, tg, d, half, bw, bend, cross, preRiver, lakeCap, lakeFree, out), bs = out.bedWater;
                    // (By a fall only the nearest part of the river makes the bed: the part below it would dig out the one above.)
                    // (Elsewhere the deepest of all its parts, each under its own water: past a step of the water the bar down there cut a creek into the one above.)
                    if (!falls) pieceDeep = Math.min(pieceDeep, bk - Math.floor(bs + 1e-4));
                    if (falls && d < pieceDist) pieceBed = bk;
                    shape = Math.min(shape, bk);
                    if (d < pieceDist) {
                        pieceDist = d;
                        pieceWater = bs;
                        pieceW = bw;
                        pieceSea = p.coastal ? (tg - p.coastTg) * p.length : -1e9;
                        pieceAcross = d / half;
                        pieceSlide = out.bedSlide;
                    }
                    riverW = Math.max(riverW, bw);
                } else {
                    double wall = valleySide(p, k, t, tgBack, d, half, bw, bend, cross, len2, bank, crag, h, detail, preRiver, out);
                    double water = out.sideWater;
                    if (k == nearK[pieceIndex]) {
                        nearRise = out.rise;
                        nearCalm = out.calm;
                    }
                    if (wall < wallMin) {
                        if (water != wallLevel) {
                            otherMin = wallMin;
                            otherLevel = wallLevel;
                        }
                        wallMin = wall;
                        wallLevel = water;
                    } else if (water != wallLevel && wall < otherMin) {
                        otherMin = wall;
                        otherLevel = water;
                    }
                    pieceWallMin = Math.min(pieceWallMin, wall);
                    shape = Math.min(shape, wall);
                }
            }
            for (int more = 0; more < 2; more++) {
                double wall, water;
                if (more == 0) {
                    if (p.axis == null) continue;
                    double off = p.outside(x, z), land = Math.max(h - detail, preRiver), known = Math.max(wallMin, wallLevel) + 2, low = Math.min(p.lowest, lakeCap);
                    // (Hills stand back up to 256 blocks from it. And it may be that another valley, nearer than this, goes lower here in any case.)
                    if (off > 256) continue;
                    off = p.nearest(x, z, out);
                    if (off >= Math.max(12, valleyOff)) {
                        double free = off - p.runUp(Math.min(known, land + 4) - low, land - low);
                        if (free > p.sway || free > 0 && free > -sway(p, x, z, out)) continue;
                    }
                    double away = nearD - nearHalf, stray = astray(x, z, away, out), far = MathUtil.smoothstep(3, 24, away), calm = MathUtil.lerp(far, nearCalm, 1);
                    double[] plain = out.plain;
                    p.lay(x + stray * p.leadX, z + stray * p.leadZ, plain);
                    double level = p.stepAt == null || p.stepAt.length == 0 || p.falls() ? nearS : atMost(p.bank(out.nearAt[pieceIndex] + stray / p.way[segs]), lakeCap, lakeFree);
                    level = MathUtil.lerp(far, level, atMost(plain[0], lakeCap, lakeFree));
                    water = Math.floor(level + 1e-4);
                    double rise = MathUtil.lerp(calm, Piece.RAPIDS_BANK, boggy(MathUtil.clamp(bankRise(Math.min(1, plain[1]), lie, 0, p.steep, plain[2]), 0.1, 3), plain[1], p.boggy ? lie + 1.6 * out.loose : lie));
                    wall = valleyAround(p, x, z, MathUtil.lerp(calm, level, water) + rise, land, known, out);
                    out.nearRiver[5 * nearIndex + 3] = out.beyond;
                    // (Meadows and green strips go by this level: that of the nearest point leaps, and gave them straight borders.)
                    out.nearRiver[5 * nearIndex + 4] = level;
                    if (nearD < p.reach - 120) valleyOff = Math.min(valleyOff, out.beyond);
                } else {
                    if (p.arm == null) continue;
                    wall = besideArm(p.arm, x, z);
                    water = p.arm[7];
                    // (See the last line of besideArm: how far this column is from the water of the old arm.)
                    arm = Math.min(arm, (wall - water - 0.15) / 0.12);
                }
                if (wall < wallMin) {
                    if (water != wallLevel) {
                        otherMin = wallMin;
                        otherLevel = wallLevel;
                    }
                    wallMin = wall;
                    wallLevel = water;
                } else if (water != wallLevel && wall < otherMin) {
                    otherMin = wall;
                    otherLevel = water;
                }
                shape = Math.min(shape, wall);
            }
            // Where the river runs above the land around it (on its own deposits), a gentle
            // natural levee keeps the water in instead of a wall. Measured from the nearest
            // point only: on a steep stream the water upstream must not raise the banks here.
            if ((nearD >= nearHalf || nearHalf < 0.72) && nearD < p.reach && !p.dry) {
                // A broad, low natural levee: the bank sinks gently away from the river (about a
                // block in ten), not a narrow ridge with the land falling off right behind it.
                // (From the smooth edge: where the land has a point into the water, the bank is wider.)
                double e = Math.max(0, nearD - nearHalf - 4 - (falls ? 0 : point(rag, nearD, nearHalf)));
                // and ends within a dozen blocks (the low bank of a brook sooner)
                double wide = p.reach < REACH ? 4 : 10, past = Math.max(0, e - wide);
                double water = Math.floor(nearS + 1e-4);
                double crest = MathUtil.lerp(nearCalm, nearS + 0.45, water + MathUtil.clamp(nearRise, 0.6, 1));
                double low = Math.max(0, e - wide - 0.5);
                levees[pieceIndex] = Math.max(crest - 0.1 * e - 0.004 * e * e - 0.15 * past * past,
                        MathUtil.lerp(nearCalm, crest - 1, water + 0.05) - 0.2 * low - 0.15 * low * low);
            }
            bed = Math.min(bed, pieceBed);
            if (!Double.isNaN(pieceWater)) {
                bed = Math.min(bed, Math.floor(pieceWater + 1e-4) + pieceDeep);
                // (Two parts of one river are never quite as wide as each other: a big one that comes down right after a node kept a round hill of the higher water there.)
                double alike = Math.max(1, 0.08 * channelW);
                if (Double.isNaN(channel) || pieceW > channelW + alike || (pieceW > channelW - alike && pieceWater < channel)) {
                    channel = pieceWater;
                    channelW = Math.max(channelW, pieceW);
                    out.slide = pieceSlide;
                    out.seaward = pieceSea;
                    out.across = pieceAcross;
                }
            }
            if (shape < shape1) {
                shape2 = shape1;
                shape1 = shape;
                shape1Of = pieceIndex;
            } else if (shape < shape2) {
                shape2 = shape;
            }
        }
        if (Double.isNaN(channel)) out.seaward = -1e9;
        current(pieces, near, nearK, x, z, out);
        out.beside = Math.min(out.beside, arm);
        out.channel = channel;
        out.riverWidth = riverW;
        out.bed = bed;
        out.dryTop = dryTop;
        out.shape1 = shape1;
        out.shape2 = shape2;
        out.shape1Of = shape1Of;
        out.wallMin = wallMin;
        out.wallLevel = wallLevel;
        out.otherMin = otherMin;
        out.otherLevel = otherLevel;
    }

    /** The current of the river whose edge is nearest to a column, or in whose water it lies deepest: into power, flowX and flowZ of {@code out}. */
    private static void current(List<Piece> pieces, double[] near, int[] nearK, double x, double z, Water out) {
        out.power = out.flowX = out.flowZ = 0;
        out.beside = 99;
        double least = 16;
        int of = -1;
        for (int i = 0; i < pieces.size(); i++) {
            double off = near[3 * i] - near[3 * i + 2];
            if (off >= least || pieces.get(i).dry) continue;
            least = off;
            of = i;
        }
        if (of < 0) return;
        Piece p = pieces.get(of);
        int k = nearK[of];
        if (p.w[k] > 0) out.beside = least;
        double vx = p.x[k + 1] - p.x[k], vz = p.z[k + 1] - p.z[k], len2 = vx * vx + vz * vz;
        if (len2 == 0) return;
        double t = MathUtil.clamp(((x - p.x[k]) * vx + (z - p.z[k]) * vz) / len2, 0, 1), len = Math.sqrt(len2);
        out.power = MathUtil.lerp(t, p.power[k], p.power[k + 1]);
        out.flowX = vx / len;
        out.flowZ = vz / len;
    }

    /**
     * How far along segment k of its piece a column lies, 0..1, counted between the lines that halve the
     * angles at its ends. On the inner side of a bend the nearest point leaps from one segment to the next,
     * and the edge of a point bar became a comb.
     */
    private static double between(Piece p, int k, double x, double z, double cross) {
        double vx = p.x[k + 1] - p.x[k], vz = p.z[k + 1] - p.z[k], len2 = vx * vx + vz * vz;
        if (len2 == 0) return 0;
        double from = 0, to = 1;
        if (k > 0) from = Math.max(0, -cross * halfTurn(p.x[k] - p.x[k - 1], p.z[k] - p.z[k - 1], vx, vz)) / len2;
        if (k + 2 <= p.segs) to = 1 - Math.max(0, -cross * halfTurn(vx, vz, p.x[k + 2] - p.x[k + 1], p.z[k + 2] - p.z[k + 1])) / len2;
        return MathUtil.clamp((((x - p.x[k]) * vx + (z - p.z[k]) * vz) / len2 - from) / Math.max(0.05, to - from), 0, 1);
    }

    /**
     * Noise with grains about size blocks wide, for a size that changes along the river: a blend of fixed
     * sizes. (Dividing the coordinates by such a size tore the noise: far from the middle of the world the
     * least change of it leaps over whole grains, and the bed and the bars became rubble.)
     */
    private double grains(double x, double z, double size) {
        double l = Math.log(Math.max(1, size)) / Math.log(2), k = Math.floor(l), t = l - k, f = 1 / (double) (1L << (int) k);
        double a = bedNoise.sample(x * f + 17.3 * k, z * f - 9.7 * k);
        if (t < 1e-6) return a;
        double b = bedNoise.sample(x * f * 0.5 + 17.3 * (k + 1), z * f * 0.5 - 9.7 * (k + 1));
        return (a + (b - a) * t) / Math.sqrt(t * t + (1 - t) * (1 - t));
    }

    /** The tangent of half the angle between two directions. */
    private static double halfTurn(double ax, double az, double bx, double bz) {
        return (ax * bz - az * bx) / Math.max(1e-9, Math.sqrt((ax * ax + az * az) * (bx * bx + bz * bz)) + ax * bx + az * bz);
    }

    /** The bed of piece p under a column in its channel, by segment k. The water over it goes into bedWater of {@code out}. */
    private double channelBed(double x, double z, Piece p, int k, double t, double tg, double d, double half, double bw, double bend, double cross,
                              double preRiver, double lakeCap, double lakeFree, Water out) {
        boolean falls = p.falls();
        if (p.bar != null) {
            t = between(p, k, x, z, cross);
            bend = MathUtil.clamp(MathUtil.lerp(t, p.k[k], p.k[k + 1]) * bw * 1.6, -1, 1) * MathUtil.smoothstep(4, 8, bw);
        }
        // Channel: parabolic bed under a flat water surface, deeper in plunge pools.
        double off = cross >= 0 ? d : -d, lip = falls ? p.lip(off, bw) : 0, bs = p.surface(tg, d, true, lip, off), slope = bs;
        boolean toLake = bs > lakeCap;
        if (toLake) {
            slope = atMost(bs, lakeCap, lakeFree);
            bs = p.lakeAt + ledge(slope - p.lakeAt, out);
        }
        // A stream that crosses the beach before it joins its river comes down to the
        // sea's level by the shoreline, evenly along its lower half (no step above the sea).
        if (p.tribToSea > 0) bs -= p.tribToSea * MathUtil.clamp((tg - 0.5) / (p.coastTg - 0.5), 0, 1);
        double r = d / half;
        // Natural bed, not a clean trough: the deepest line wanders from bank to
        // bank, deep pools alternate with shallow riffles, and the floor is bumpy.
        double u = cross >= 0 ? r : -r; // across the channel, -1..1
        // In a bend the current scours the outer bank (deep, steep cut bank) and drops
        // sand on the inner one (a shallow point bar); on straight reaches the deep
        // line wanders on its own.
        double sk = MathUtil.clamp(0.3 * grains(x, z, 5 * bw + 24) * (1 - Math.abs(bend))
                + 0.6 * bend, -0.7, 0.7);
        double rr = u < sk ? (u - sk) / (1 + sk) : (u - sk) / (1 - sk);
        // (A strong current scours the bed, and unevenly: pools and riffles. A weak one fills it evenly with mud.)
        double power = MathUtil.lerp(t, p.power[k], p.power[k + 1]);
        double riffle = (bw < 5 ? 1 : 0.9 + 0.3 * power) + (0.2 + 0.25 * power) * grains(x + 917, z - 331, 3 * bw + 14);
        double grain = 0.3 * bedNoise.sample(x * 0.09 + 17.3, z * 0.09 - 5.1) * Math.min(1, bw / 6) * (1 - r * r);
        // A channel running out into the sea gets shallower towards its end, so it
        // merges into the sea floor instead of ending in a rounded pit.
        // (Only offshore: on land the river keeps its depth to the coast.)
        double offshore = MathUtil.smoothstep(-0.5, 1.5, EngineSettings.SEA_LEVEL - 1 - preRiver);
        double toSea = p.sea || p.coastal ? 1 - offshore * (1 - MathUtil.smoothstep(1.0, 0.55, tg)) : 1;
        // Across the beach the channel already shoals towards the sea floor (but keeps
        // some depth: it never dries before the sea).
        if (p.coastal) toSea *= 1 - 0.55 * MathUtil.smoothstep(30, 0, (p.coastTg - tg) * p.length);
        double bk = bs - (depth(bw) * riffle * (1 - rr * rr) + 0.6 - grain) * toSea;
        // (Past the shoreline it soon ends on the sea floor: it went on under the sea as a ditch with steps for sides.)
        if (p.coastal && preRiver < bs) bk = MathUtil.lerp(MathUtil.smoothstep(0, 24 + 0.6 * bw, (tg - p.coastTg) * p.length), bk, Math.max(bk, preRiver));
        // (Always under the water's block: with a fractional level the 0.6 alone could
        // leave the channel's edge level with the water, a dry strip inside it.)
        bk = Math.min(bk, Math.min(bs - 0.6, Math.floor(bs) - 0.05)) - p.pool(tg, d, off);
        if (p.eye > 0) bk -= p.eye * Math.max(0, 1 - half(x, z, p.x[p.segs / 2], p.z[p.segs / 2]) / Math.max(2, 0.4 * p.w[p.segs / 2]));
        if (!falls && (bw >= 14 || (bw >= 6 && Math.abs(bend) > 0.25))) bk = bars(x, z, bk, bs, bw, bend, sk, u, p.bar == null ? 0 : MathUtil.lerp(t, p.bar[k], p.bar[k + 1]));
        out.bedWater = bs;
        out.bedSlide = 8;
        if (p.stepAt != null) {
            double sx = p.x[k + 1] - p.x[k], sz = p.z[k + 1] - p.z[k], l = Math.max(1e-9, Math.hypot(sx, sz)), pace = Math.max(Math.abs(sx), Math.abs(sz)) / l;
            int y = (int) Math.floor(bs);
            if (!toLake) {
                out.bedSlide = p.stand == null ? p.slide(p.way[k] + (tg * p.segs - k) * l, y, pace) : p.slide(p.along(tg), y, pace);
                // (The edge of a waterfall is no straight line: the water bends down where it really is.)
                for (int q = 1; falls && out.bedSlide == 8 && q < 8 - Piece.BENT; q++) {
                    if (Math.floor(p.surface(Math.min(1, tg + q * pace / (l * p.segs)), d, true, lip, off)) < y - 1) out.bedSlide = Piece.BENT + q;
                }
            } else if (y >= p.lakeAt) {
                // (By the lake it comes down with the shore. By how much on the last block:)
                double over = slope - p.lakeAt, part = over < 2 ? bs - y : (over - out.poolFrom) / (out.poolTo - out.poolFrom);
                int least = over >= 2 && out.poolFrom > 2 ? Piece.BENT : 0;
                out.bedSlide = (int) MathUtil.clamp(least + Math.ceil(part * (8 - least)), 1, 8);
            }
        }
        return bk;
    }

    /**
     * How high the side of the valley of piece p stands at a column beside its segment k. Into
     * {@code out} go the level of the water there (sideWater), how much higher the bank is (rise)
     * and whether the river keeps its level (calm).
     */
    private double valleySide(Piece p, int k, double t, double tgBack, double d, double half, double bw, double bend, double cross, double len2,
                              double bank, double crag, double h, double detail, double preRiver, Water out) {
        boolean falls = p.falls();
        // (The bank of a brook goes up and down within a few steps: here the grass runs down to the water, there it stands a block over it.)
        double small = falls || p.dry || bw >= 7 || d - half > 14 ? 0 : (1 - MathUtil.smoothstep(5, 7, bw)) * MathUtil.smoothstep(14, 7, d - half);
        double lie = out.lie + small * out.tuft, spur = out.spur, broad = out.broad, open = out.open, evenOut = out.evenOut;
        // Valley: flat floodplain, then walls rising with the local steepness. The
        // wall bends up steeply before REACH, so a valley never ends at a cell edge.
        double damp = MathUtil.lerp(t, p.damp[k], p.damp[k + 1]);
        double flood = floodplain(bw, p.steep, damp);
        // Outside a bend the river cuts into the valley side; inside it the floodplain
        // widens over the old point bars.
        if (bend != 0) {
            // (By degrees around the end of a piece, where one side passes into the other.)
            double side = cross / Math.max(1e-9, Math.sqrt(len2) * d) * bend;
            flood *= side > 0 ? 1 - 0.7 * side : 1 - 0.8 * side;
        }
        double vale = MathUtil.lerp(t, p.vale[k], p.vale[k + 1]);
        flood *= broadness(broad, bw) * MathUtil.smoothstep(-0.25, 0.4, vale);
        double seep = p.seep == null ? 0 : MathUtil.lerp(t, p.seep[k], p.seep[k + 1]);
        double wetland = MathUtil.lerp(t, p.green[k], p.green[k + 1]), green = Math.min(1, wetland);
        double hollow = falls || p.dry || open == 0 || wetland > 1 ? 0 : open * hollow(bw, green, p.steep) * (1 - seep);
        flood *= 1 - 0.85 * hollow;
        double slot = MathUtil.lerp(t, p.slot[k], p.slot[k + 1]) * (1 - seep);
        flood *= 1 - 0.6 * slot;
        flood += SEEP * (1 + p.niche) * seep;
        double edge = Math.max(0, d - (p.reach - p.rim));
        // (By a fall whole blocks of rock stand nearer to the water or further from it: along one line they made a wall like a board.)
        double broken = falls ? 3 * (crag - 0.5) * MathUtil.smoothstep(26, 9, d - half) : 0;
        if (falls) bank = p.beside(tgBack, d - half + broken, crag, out.cleft, evenOut, Math.copySign(Math.min(d, half + 2), cross));
        // Where the land stands far above the river (a plateau, a mountain flank), the
        // valley side climbs to it within a limited distance: an escarpment, not a
        // ramp cut hundreds of blocks into the high ground (which would leave the
        // streams up there perched above it).
        // (Around a spring the slope stands closer: a hollow in the hillside, not a long cut.)
        double climb = Math.max(Math.max(p.steep, (0.7 + 2.1 * p.niche) * seep), (h - detail - bank - 1) / (VALLEY_CLIMB + 3 * bw));
        // The lie of the land by the water. Dry country and the outer side of a bend
        // have a bank of some blocks; in wet lowlands the water is level with the
        // grass, and low places behind the bank stand under water. Where the river
        // comes down in rapids it always keeps a bank.
        double calm = MathUtil.lerp(t, p.calm[k], p.calm[k + 1]);
        double water = Math.floor(bank + 1e-4);
        double across = cross / Math.max(1e-9, Math.sqrt(len2) * d) * bend;
        // (Where the river undercuts the side of a deep valley, it stands up as a bluff.)
        // (And a river that has only cut itself in lies in a hollow of its own: steeper outside its bends, easier inside.)
        climb = Math.max(climb, slot * (0.42 + 0.16 * lie) * (1 + 0.35 * Math.min(0, across)));
        climb *= 1 + (1 + 1.7 * MathUtil.lerp(t, p.power[k], p.power[k + 1])) * vale * Math.max(0, across);
        double rise = bankRise(green, lie, across, p.steep, vale);
        // Gullies are shallow, with clear but sloping sides (not a crack in the ground).
        if (p.dry) rise = MathUtil.clamp(rise + 0.2, 0.75, 3);
        // (A high bank slopes up from the water, steeply only where the river undercuts it. Level land beside it stays dry: water behind the bank looked like puddles.)
        double slope = p.dry ? 0.5 : 0.4 + 0.45 * Math.max(0, across);
        rise = MathUtil.clamp(rise, 0.1, Math.min(4, 0.95 + (p.dry ? 0 : 1.3 * (1 - green) + 2.2 * Math.max(0, across - 0.28)) + slope * (d - half)));
        // (Not where the ground is sand and gravel: there the country stays dry beside its river.)
        if (!p.dry && seep == 0 && wetland > 1) rise = boggy(rise, wetland, lie + 1.6 * out.loose);
        if (p.bar != null) {
            // Behind the bar in a bend it goes on from the bar's back, neither up a step nor down into a hollow.
            double turn = MathUtil.lerp(t, p.bar[k], p.bar[k + 1]), inside = MathUtil.smoothstep(0, 0.5, -cross / Math.max(1e-9, Math.sqrt(len2) * d) * Math.signum(turn)) * MathUtil.smoothstep(0.08, 0.3, Math.abs(turn));
            if (inside > 0) {
                double back = 0.35 + barTop(Math.max(0, (1 - barEdge(Math.abs(turn))) * half), bw);
                rise = MathUtil.lerp(inside, rise, Math.max(back, Math.min(rise, back + 0.2 * (d - half))));
            }
        }
        rise = MathUtil.lerp(calm, Piece.RAPIDS_BANK, Math.min(rise, 4 - 3.7 * seep));
        double foot = Math.max(0, d - half - flood + spur * p.spurs * (1 - seep) + out.fray * (1 - 0.5 * seep) + broken);
        double wall = MathUtil.lerp(calm, bank, water) + rise + (falls ? foot : upFrom(foot)) * climb + 0.03 * edge * edge;
        // (Lower over an undercut bank, which is steep as it is.)
        if (hollow > 0) wall += hollow * (1 - 0.6 * Math.max(0, across)) * rounded(foot, h - detail - water - 1.5);
        out.sideWater = water;
        out.rise = rise;
        out.calm = calm;
        return wall;
    }

    /** How far up the slope of a valley's side a column counts, so many blocks past its foot: it rises out of the level ground by degrees, not as a wall. */
    private static double upFrom(double foot) {
        return Math.sqrt(foot * foot + FOOT * FOOT) - FOOT;
    }

    private static final double FOOT = 5;

    /** Whether a column lies on the floor or the sides of a broad valley (see {@link Surface#EARTH}). */
    private static boolean inValley(double ground, Water w) {
        for (int k = 0; k < w.near && ground >= EngineSettings.SEA_LEVEL; k++) {
            if (w.nearRiver[5 * k + 3] < 12) return true;
        }
        return false;
    }

    /**
     * What the ground by a river is made of, as a kind of {@link Surface}: the bar on the inside of
     * a bend, or the edge of the water. In a dry bed: its side, or the middle of a wide one.
     */
    private byte bankOf(double x, double z, double ground, boolean dryBed, boolean damp, List<Piece> pieces, double[] near, int[] nearK, int count) {
        boolean soil = false;
        for (int i = 0; i < count; i++) {
            Piece p = pieces.get(i);
            double d = near[i * 3], half = near[i * 3 + 2], gap = d - half;
            // The hollow above a spring is soil and grass, not strips of rock.
            if (!dryBed && gap < 40 && p.seep != null && p.seep[nearK[i]] > 0.05) return damp ? 0 : Surface.SOFT;
            if (p.dry != dryBed || gap > 14 || half < 0.72) continue;
            double rough = bedNoise.sample(x / 11 + 27.4, z / 11 - 61.9);
            if (dryBed) {
                if (gap > 1) continue;
                return d > half * (0.55 + 0.5 * rough) ? Surface.DRY_SIDE : half > 3 ? Surface.DRY_BIG : 0;
            }
            double level = Math.floor(near[i * 3 + 1] + 1e-4);
            if (p.falls()) continue;
            // (Down a steep reach the water has laid the rock bare: posts of earth stood on both sides of it.)
            if (p.stand != null && gap < 2.4 + 1.8 * rough && p.stepBy(p.way[nearK[i]] + 2, 5)) return Surface.ROCKS;
            double inside = 0;
            boolean calm = true;
            if (ground < level + 1 || half > 1.6) {
                int k = nearK[i];
                double vx = p.x[k + 1] - p.x[k], vz = p.z[k + 1] - p.z[k], len2 = vx * vx + vz * vz;
                double t = len2 == 0 ? 0 : MathUtil.clamp(((x - p.x[k]) * vx + (z - p.z[k]) * vz) / len2, 0, 1);
                double qx = p.x[k] + t * vx - x, qz = p.z[k] + t * vz - z;
                double bend = MathUtil.clamp(MathUtil.lerp(t, p.k[k], p.k[k + 1]) * half * 3.2, -1, 1) * MathUtil.smoothstep(0.8, 2, half);
                inside = -(vx * qz - vz * qx) / Math.max(1e-9, Math.sqrt(len2) * d) * bend;
                // (Where the water comes down a block the bank is level with it above the step and over it below: the sand lay there in single blocks, like stairs.)
                calm = !p.stepBy(MathUtil.lerp(t, p.way[k], p.way[k + 1]), 7);
                double wide = Math.min(7, 1.5 + 0.55 * half) * Math.min(1, 1.5 * inside) * (1 + 0.4 * rough);
                // (A small beach. In a big river the bar lies in the channel itself.)
                if (calm && half < 7 && ground < level + 1 && inside > 0.2 && gap < 0.6 * wide) return Surface.BAR;
            }
            // Where the current pushes against the bank it washes out the stones and bares the soil
            // of the slope above, a strip here and there.
            if (gap < 1.4 + rough && inside < -0.3 && bedNoise.sample(x / 37 - 44.1, z / 37 + 9.3) > 0) return Surface.CUT;
            double up = ground - level;
            if (gap < 12 && up < 7 && p.steep < 0.6) soil = true;
            if (half > 1.6 && up >= 2 && up < 7 && up > 0.34 * gap && p.steep < 0.7 && inside < -0.3
                    && bedNoise.sample(x / 26 + 14.8, z / 26 + 83.5) + 0.3 * rough > 0.2) return Surface.SCAR;
            if (up >= 2 || gap > 8) continue;
            // (A thin rim of sand runs along a river, broader inside the bends, with breaks where the grass comes down
            // to the water. A brook has it here and there.)
            double bare = MathUtil.clamp((half < 2.4 ? 0.36 : 0.72) + 1.5 * bedNoise.sample(x / 43 - 71.6, z / 43 + 22.7) + 0.9 * inside, 0, 1.35);
            if (bare < 0.5) continue;
            double wide = half < 2.4 ? (3 + 1.6 * rough) * bare : (1.7 + Math.min(1.8, 0.1 * half) + 0.8 * rough) * bare;
            if (gap >= wide) continue;
            // Belts: the wet edge, a strip of bare soil behind it, then the ground of the country.
            // (A small stream comes down a slope in steps: its edge is level with the water and above
            // it by turns, and would be striped. It has the soil only.)
            if (gap < 0.9 + 0.35 * wide + 0.6 * rough) return calm && ground < level + 1 && (half > 3 || p.calm[nearK[i]] > 0.5) ? Surface.EDGE : Surface.HIGH_EDGE;
            if (half > 1.6) return Surface.VERGE;
        }
        return soil ? Surface.EARTH : 0;
    }

    /**
     * Where a river meets the sea. What forms there depends on the place (see
     * docs/HYDROLOGY_GUIDE.md): a delta only where a big, sediment-laden river reaches a shallow,
     * gentle shelf; on open sandy coasts a plain mouth with sand bars; elsewhere an estuary.
     */
    static final class Mouth {
        static final int ESTUARY = 0, DELTA = 1, BARS = 2;
        /** Floats per delta segment: x0 z0 x1 z1 w0 w1 s0 s1 f0 f1 minor. */
        static final int SEG = 11;
        final double x, z, ux, uz, width, reach, funnel;
        /** Distance from the node to the coast along the river. */
        final double coast;
        final int kind;
        /** True: a delta of islands and channels. */
        final boolean delta;
        final double noiseX, noiseZ;
        /** Delta: where the river starts to split (the apex), near the coast. */
        final double apexX, apexZ;
        /** Delta look, from the conditions: width of the levees along channels, how marshy, steepness of the front. */
        final double band, marsh, front;
        /** Delta plain: opening angle of the fan, how much of it is filled (0 for fingers only), gap that leaves a bay. */
        final double fan, plain, bayGap;
        /** 0: a broad fan; 1: long fingers pushing out to sea. */
        final double elong;
        /**
         * Delta channels as segments (SEG floats each): s is the distance from the apex / reach,
         * f how far along its own channel, minor 1 for a small creek.
         */
        final double[] seg;
        /** Sand bars off the mouths: x z radius top (4 each). */
        final double[] bar;
        /** Box around everything the mouth shapes. */
        final double minX, minZ, maxX, maxZ;

        /**
         * @param sed  sediment the river brings (0..1)
         * @param flat how shallow and gentle the sea in front is (0..1)
         * @param wet  how wet the land is (0..1): marshes and ponds
         */
        Mouth(double x, double z, double ux, double uz, double width, int kind, double funnel, long hash, double coast,
              double sed, double flat, double wet, double lowBack, double shelfRun) {
            this.coast = coast;
            this.x = x;
            this.z = z;
            this.ux = ux;
            this.uz = uz;
            this.width = width;
            this.kind = kind;
            this.delta = kind == DELTA;
            this.funnel = funnel;
            this.noiseX = (hash & 0xffff) * 0.37;
            this.noiseZ = ((hash >>> 16) & 0xffff) * 0.37;
            double r1 = Hash.unit(Hash.mix(hash + 11)), r2 = Hash.unit(Hash.mix(hash + 12)), r3 = Hash.unit(Hash.mix(hash + 13));
            // A heavy load on a deeper shelf pushes long fingers out to sea; a gentle shelf spreads
            // the sediment into a broad fan.
            double elong = MathUtil.clamp(sed * (1 - 0.7 * flat) + 0.25 * (r1 - 0.5), 0, 1);
            double grow = Math.min(330, (90 + 5 * width) * (0.8 + 0.5 * elong) * (0.85 + 0.3 * r2));
            // Broad fans are mostly plain with bays; long fingers are mostly levees.
            this.band = MathUtil.lerp(elong, 1.0, 0.5) * (0.85 + 0.3 * r3);
            this.elong = elong;
            this.plain = MathUtil.clamp(1.1 - elong, 0, 1);
            this.fan = MathUtil.lerp(elong, 2.3, 0.8) * (0.8 + 0.4 * r2);
            this.bayGap = (12 + 0.1 * Math.min(330, (90 + 5 * width))) * (0.75 + 0.5 * r1);
            this.marsh = MathUtil.lerp(wet, 0.66, 0.44);
            this.front = MathUtil.lerp(flat, 0.16, 0.05);
            // A broad delta starts splitting a little inland: part of its plain is on the old coast.
            double apex = Math.max(20, coast - 15 - (kind == DELTA ? Math.min(lowBack, 0.2 * (1 - elong) * grow) : 0));
            // A delta only builds out as far as the sea stays shallow.
            this.reach = Math.max(70, Math.min(grow, coast - apex + shelfRun));
            apexX = x + ux * apex;
            apexZ = z + uz * apex;
            double w0 = Math.min(width, 70);
            if (kind == ESTUARY) {
                seg = bar = new double[0];
                minX = minZ = maxX = maxZ = 0;
                return;
            }
            double[][] built;
            if (kind == DELTA) {
                int mains = (int) MathUtil.clamp(Math.round(3.5 + 3 * (1 - elong) * (0.5 + 0.5 * flat) + w0 / 25 + r3), 3, 9);
                int creeks = (int) Math.round((8 + 24 * (1 - elong) * (0.4 + 0.6 * flat)) * (0.6 + 0.8 * wet) * (0.7 + 0.6 * r1));
                built = deltaFan(apexX, apexZ, ux, uz, w0, reach, fan, mains, creeks, hash);
            } else {
                built = new double[][]{new double[0], mouthBars(x + ux * coast, z + uz * coast, ux, uz, w0, flat, hash)};
            }
            seg = built[0];
            bar = built[1];
            double x0 = apexX, x1 = apexX, z0 = apexZ, z1 = apexZ;
            for (int i = 0; i < seg.length; i += SEG) {
                x0 = Math.min(x0, Math.min(seg[i], seg[i + 2]));
                x1 = Math.max(x1, Math.max(seg[i], seg[i + 2]));
                z0 = Math.min(z0, Math.min(seg[i + 1], seg[i + 3]));
                z1 = Math.max(z1, Math.max(seg[i + 1], seg[i + 3]));
            }
            for (int i = 0; i < bar.length; i += 4) {
                x0 = Math.min(x0, bar[i] - bar[i + 2]);
                x1 = Math.max(x1, bar[i] + bar[i + 2]);
                z0 = Math.min(z0, bar[i + 1] - bar[i + 2]);
                z1 = Math.max(z1, bar[i + 1] + bar[i + 2]);
            }
            // Covers the land along the channels and the front sloping down to the sea floor
            // (see deltaGround), plus the bars.
            double pad = kind == DELTA ? DELTA_PAD + 1.2 * w0 + 1.6 * band * (6 + 0.12 * reach) + 0.25 * reach + 120 : 12;
            // (Everything stays inside the reach of deltaGround's window, where it fades out.)
            minX = x0 - pad;
            maxX = x1 + pad;
            minZ = z0 - pad;
            maxZ = z1 + pad;
        }
    }

    private static final double DELTA_PAD = 30;

    /** Smooth random wandering in -1..1 along t (a value noise from a hash). */
    private static double wander(long h, double t) {
        double fl = Math.floor(t);
        long i = (long) fl;
        double f = t - fl;
        f = f * f * (3 - 2 * f);
        double a = 2 * Hash.unit(Hash.mix(h + i)) - 1, b = 2 * Hash.unit(Hash.mix(h + i + 1)) - 1;
        return a + (b - a) * f;
    }

    /**
     * The channels of a delta, spreading as a fan. The river runs on from the apex and splits
     * again and again at irregular distances; each split hands part of the fan (a range of
     * directions) and part of the water to the new channel, so channels spread out and never
     * cross. They wander irregularly (no repeated wave), unequal in width and length. Then small
     * creeks leave the channels sideways and wind into the islands between them. Off every
     * channel mouth lies a sand bar, sometimes high enough to be an island.
     */
    private static double[][] deltaFan(double ax, double az, double ux, double uz, double w0, double reach, double fan,
                                       int mains, int creeks, long hash) {
        double[] seg = new double[Mouth.SEG * 96];
        double[] bar = new double[4 * 12];
        int ns = 0, nb = 0;
        double base = StrictMath.atan2(uz, ux);
        // Channels to draw: x z heading width s lo hi end splits
        double[] todo = new double[9 * 16];
        int nt = 0;
        long r = Hash.mix(hash + 101);
        double[] first = {ax, az, base, w0, 0, base - fan / 2, base + fan / 2, reach * (1.04 + 0.12 * Hash.unit(r)), mains - 1};
        System.arraycopy(first, 0, todo, 0, 9);
        nt = 9;
        double step = Math.max(5, reach / 38);
        // An arm carries a part of the river and is narrower than it; none is wide for its length,
        // or there is no room for its bends and the delta looks like a hand.
        double fit = Math.max(7, 0.12 * reach);
        while (nt > 0) {
            nt -= 9;
            double x = todo[nt], z = todo[nt + 1], heading = todo[nt + 2], w = todo[nt + 3], s = todo[nt + 4];
            double lo = todo[nt + 5], hi = todo[nt + 6], end = todo[nt + 7];
            int splits = (int) todo[nt + 8];
            r = Hash.mix(r + 31);
            long wn = Hash.mix(r + 5);
            double wave = (1.5 * Math.min(w, fit) + 20) * (0.7 + 0.6 * Hash.unit(Hash.mix(r + 1)));
            double swing = 1 + 0.5 * Hash.unit(Hash.mix(r + 2));
            double start = s, course = heading, run = 0;
            // The first split comes soon after the apex; later ones at irregular distances.
            double nextSplit = s + (end - s) * (0.03 + 0.17 * Hash.unit(Hash.mix(r + 3)));
            while (s < end && ns + Mouth.SEG <= Mouth.SEG * 400) {
                course += 0.12 * ((lo + hi) / 2 - course); // drifts to the middle of its own part of the fan
                double h = course + swing * (0.7 * wander(wn, run / wave) + 0.3 * wander(wn + 77, run / (0.35 * wave)));
                heading = MathUtil.clamp(h, lo - 0.6, hi + 0.6);
                double nx = x + StrictMath.cos(heading) * step, nz = z + StrictMath.sin(heading) * step;
                double wNext = Math.max(3, MathUtil.lerp(MathUtil.clamp(7 * step / reach, 0, 0.5), w, Math.min(w, fit)) * (1 - 0.3 * step / reach));
                if (ns + Mouth.SEG > seg.length) seg = Arrays.copyOf(seg, seg.length * 2);
                double f0 = (s - start) / (end - start), f1 = Math.min(1, (s + step - start) / (end - start));
                // (Here it spreads over a shoal, there it runs narrow between its banks.)
                // (How far out it has come, not how long it is: a winding arm must reach the sea too.)
                double sNext = Math.min(s + step, Math.max(s + 0.3 * step, Math.sqrt((nx - ax) * (nx - ax) + (nz - az) * (nz - az))));
                f1 = Math.min(1, (sNext - start) / (end - start));
                double[] v = {x, z, nx, nz, Math.max(3, w * swell(wn, run, fit)), Math.max(3, wNext * swell(wn, run + step, fit)), s / reach, sNext / reach, f0, f1, 0};
                System.arraycopy(v, 0, seg, ns, Mouth.SEG);
                ns += Mouth.SEG;
                x = nx;
                z = nz;
                w = wNext;
                s = sNext;
                run += step;
                if (splits > 0 && s >= nextSplit && s < end - 0.12 * reach && w >= 5 && nt + 18 <= todo.length) {
                    r = Hash.mix(r + 17);
                    // The fan of directions splits somewhere near the channel's heading.
                    double cut = MathUtil.clamp(heading + (Hash.unit(r) - 0.5) * 0.5 * (hi - lo), lo + 0.22 * (hi - lo), hi - 0.22 * (hi - lo));
                    double share = 0.2 + 0.45 * Hash.unit(Hash.mix(r + 1));
                    boolean low = Hash.unit(Hash.mix(r + 2)) < 0.5;
                    int childSplits = (int) Math.floor((splits - 1) * Hash.unit(Hash.mix(r + 3)) * (0.5 + share));
                    childSplits = Math.min(childSplits, splits - 1);
                    double cLo = low ? lo : cut, cHi = low ? cut : hi;
                    // (Past the edge of the delta plain: every arm opens into the sea.)
                    double childEnd = reach * (1.03 + 0.12 * Hash.unit(Hash.mix(r + 4)));
                    // The two arms part at a clear angle, each turning towards its own side.
                    double ch = MathUtil.lerp(0.5, heading, (cLo + cHi) / 2);
                    ch = MathUtil.clamp(low ? Math.min(ch, heading - 0.35) : Math.max(ch, heading + 0.35), cLo, cHi);
                    double[] child = {x, z, ch, Math.max(3, Math.min(w, 1.3 * fit) * Math.sqrt(share)), s,
                            cLo, cHi, childEnd, childSplits};
                    System.arraycopy(child, 0, todo, nt, 9);
                    nt += 9;
                    w = Math.max(3, w * Math.sqrt(1 - share));
                    if (low) lo = cut;
                    else hi = cut;
                    course = MathUtil.clamp(low ? Math.max(course, heading + 0.2) : Math.min(course, heading - 0.2), lo, hi);
                    splits -= 1 + childSplits;
                    nextSplit = s + (end - s) * (0.06 + 0.3 * Hash.unit(Hash.mix(r + 5)));
                }
            }
            // A bar off the mouth, a little out to sea.
            if (nb + 4 > bar.length) bar = Arrays.copyOf(bar, bar.length * 2);
            double hx = StrictMath.cos(heading), hz = StrictMath.sin(heading);
            bar[nb++] = x + hx * (0.7 * w + 5);
            bar[nb++] = z + hz * (0.7 * w + 5);
            bar[nb++] = 0.6 * w + 6 + 6 * Hash.unit(Hash.mix(r + 7));
            bar[nb++] = Hash.unit(Hash.mix(r + 8)) < 0.3 ? 0.4 : -1.2; // some bars break the surface
        }
        // Creeks: small channels leaving the big ones sideways into the islands.
        int mainSegs = ns / Mouth.SEG;
        for (int c = 0; c < creeks && mainSegs > 0; c++) {
            r = Hash.mix(r + 53);
            int at = (int) (Hash.unit(r) * mainSegs) * Mouth.SEG;
            if (seg[at + 8] < 0.12 || seg[at + 8] > 0.92) continue;
            double px = seg[at + 2], pz = seg[at + 3], pw = seg[at + 5];
            double ph = StrictMath.atan2(seg[at + 3] - seg[at + 1], seg[at + 2] - seg[at]);
            double side = Hash.unit(Hash.mix(r + 1)) < 0.5 ? -1 : 1;
            double heading = ph + side * (0.6 + 0.7 * Hash.unit(Hash.mix(r + 2)));
            double w = Math.max(2, Math.min(pw * 0.45, 2 + 2.5 * Hash.unit(Hash.mix(r + 3))));
            double len = reach * (0.08 + 0.22 * Hash.unit(Hash.mix(r + 4)));
            double s = seg[at + 7] * reach, cStep = Math.max(4, step * 0.6), run = 0;
            long wn = Hash.mix(r + 6);
            double course = heading, wave = 3 * w + 14;
            // Start inside the parent channel, so the creek opens into it.
            double x = px - StrictMath.cos(heading) * 0.5 * pw, z = pz - StrictMath.sin(heading) * 0.5 * pw;
            // (Not beyond the plain: there each would stand in the sea with a rim of land around it.)
            while (run < len && MathUtil.sq(x - ax) + MathUtil.sq(z - az) < MathUtil.sq(0.8 * reach) && ns + Mouth.SEG <= Mouth.SEG * 400) {
                double h = course + 1.1 * wander(wn, run / wave);
                double nx = x + StrictMath.cos(h) * cStep, nz = z + StrictMath.sin(h) * cStep;
                if (ns + Mouth.SEG > seg.length) seg = Arrays.copyOf(seg, seg.length * 2);
                double[] v = {x, z, nx, nz, w, Math.max(2, w * 0.92), s / reach, (s + cStep) / reach, run / len, Math.min(1, (run + cStep) / len), 1};
                System.arraycopy(v, 0, seg, ns, Mouth.SEG);
                ns += Mouth.SEG;
                x = nx;
                z = nz;
                w = Math.max(2, w * 0.92);
                s += cStep;
                run += cStep;
            }
        }
        return new double[][]{Arrays.copyOf(seg, ns), Arrays.copyOf(bar, nb)};
    }

    /** How wide a delta channel is after {@code run} blocks, against its mean. */
    private static double swell(long h, double run, double fit) {
        return 1 + 0.38 * wander(h + 177, run / (2.2 * fit + 12)) * MathUtil.smoothstep(0, 2 * fit, run);
    }

    /** Sand bars off a plain mouth on a sandy coast: one or two shoals, not a fan. */
    private static double[] mouthBars(double cx, double cz, double ux, double uz, double w, double flat, long hash) {
        double r1 = Hash.unit(Hash.mix(hash + 21)), r2 = Hash.unit(Hash.mix(hash + 22)), r3 = Hash.unit(Hash.mix(hash + 23));
        double out = 1.2 * w + 10 + 20 * flat * r1;
        double vx = -uz, vz = ux, off = (r2 - 0.5) * w;
        double[] b = {cx + ux * out + vx * off, cz + uz * out + vz * off, 0.8 * w + 8 + 8 * r3, -1.3};
        if (r3 < 0.5) return b;
        // A second, smaller bar to one side: where the current drops the rest of its sand.
        double side = r2 < 0.5 ? -1 : 1;
        return new double[]{b[0], b[1], b[2], b[3],
                cx + ux * out * 0.7 + vx * side * (0.9 * w + 12), cz + uz * out * 0.7 + vz * side * (0.9 * w + 12), 0.5 * w + 7, -1.6};
    }

    private static final Mouth NO_MOUTH = new Mouth(0, 0, 1, 0, 0, Mouth.ESTUARY, 1, 0, 0, 0, 0, 0, 0, 0);

    /** The mouth at node n (a land node whose river runs into the sea), or null. Cached. */
    Mouth mouth(long n) {
        Tile t = tile(n);
        int k = idx(n);
        Mouth m = t.mouth[k];
        if (m == null) {
            m = NO_MOUTH;
            if (!ocean(n)) {
                long down = next(n);
                double a = down == NONE || !ocean(down) ? 0 : acc(n);
                double w = width(a);
                if (a >= RIVER_MIN_ACC && w >= 8) {
                    double nx = nodeX(n), nz = nodeZ(n), dx = nodeX(down) - nx, dz = nodeZ(down) - nz;
                    double len = Math.sqrt(dx * dx + dz * dz);
                    double ux = dx / len, uz = dz / len;
                    long hash = Hash.mix(n ^ seed ^ 0xDE17AL);
                    // Where the river reaches the sea.
                    double coast = len;
                    TerrainEngine.Column c = new TerrainEngine.Column();
                    for (double q = 0; q < len; q += 4) {
                        if (groundAt(nx + dx / len * q, nz + dz / len * q, c) < EngineSettings.SEA_LEVEL) {
                            coast = q;
                            break;
                        }
                    }
                    // The conditions: how much water and sediment, how gentle the land, how
                    // shallow the sea in front, how wet the climate, what kind of coast.
                    double cx = nx + ux * coast, cz = nz + uz * coast;
                    double depth = EngineSettings.SEA_LEVEL - 0.5 * (groundAt(cx + ux * 120, cz + uz * 120, c) + groundAt(cx + ux * 240, cz + uz * 240, c));
                    double flatShelf = 1 - MathUtil.smoothstep(5, 16, depth);
                    // Open water in front: a delta needs room, not a narrow strait or inlet.
                    double open = 0;
                    for (int q = -2; q <= 2; q++) {
                        double an = q * 0.5, ox = ux * StrictMath.cos(an) - uz * StrictMath.sin(an), oz = ux * StrictMath.sin(an) + uz * StrictMath.cos(an);
                        if (groundAt(cx + ox * 260, cz + oz * 260, c) < EngineSettings.SEA_LEVEL - 2) open += 0.2;
                    }
                    double drop = engine.shoreDrop(cx, cz), flats = engine.shoreFlats(cx, cz);
                    double big = MathUtil.smoothstep(10, 35, w);
                    double relief = MathUtil.smoothstep(20, 150, upstreamTop(n) - EngineSettings.SEA_LEVEL);
                    double sed = MathUtil.clamp(0.65 * relief + 0.35 * big, 0, 1);
                    double wet = MathUtil.smoothstep(0.25, 1.0, rain(n));
                    double lowland = 1 - MathUtil.smoothstep(0.35, 0.7, steep(n));
                    double score = MathUtil.smoothstep(0.5, 0.95, open) * big * lowland * (1 - drop) * (0.3 + 0.7 * flatShelf) * (0.35 + 0.65 * sed) * MathUtil.smoothstep(0.1, 0.35, wet);
                    double roll = Hash.unit(hash);
                    int kind;
                    double funnel;
                    if (roll < 3.2 * score) {
                        kind = Mouth.DELTA;
                        funnel = 1;
                    } else if (flats > 0.25 && drop < 0.5) {
                        kind = Mouth.BARS; // open sandy coast: a plain mouth with bars
                        funnel = 1.3 + 0.5 * Hash.unit(Hash.mix(hash + 1));
                    } else {
                        kind = Mouth.ESTUARY;
                        funnel = (1.6 + 1.4 * Hash.unit(Hash.mix(hash + 1))) * (1 - 0.3 * drop);
                    }
                    // How far back from the coast the land stays low (a delta plain can start there).
                    double lowBack = 0;
                    while (lowBack < 80 && coast - lowBack - 19 > 20
                            && groundAt(cx - ux * (lowBack + 19), cz - uz * (lowBack + 19), c) < EngineSettings.SEA_LEVEL + 3) lowBack += 4;
                    // How far out the sea stays shallow enough to build land on.
                    double shelfRun = 0;
                    while (shelfRun < 330 && groundAt(cx + ux * (shelfRun + 8), cz + uz * (shelfRun + 8), c) > EngineSettings.SEA_LEVEL - 20) shelfRun += 8;
                    m = new Mouth(nx, nz, ux, uz, w, kind, funnel, hash, coast, sed, flatShelf * (1 - drop), wet, lowBack, shelfRun);
                }
            }
            t.mouth[k] = m; // final fields: safe to publish without a barrier
        }
        return m == NO_MOUTH ? null : m;
    }

    /** Highest node along the river's main stem upstream of n (up to 30 nodes): the relief it drains. */
    private double upstreamTop(long n) {
        double top = h(n);
        long cur = n;
        for (int i = 0; i < 30; i++) {
            long best = NONE;
            double ba = -1;
            for (int d = 0; d < 8; d++) {
                long u = step(cur, d);
                if (ocean(u) || next(u) != cur) continue;
                double ua = acc(u);
                if (ua > ba || (ua == ba && u < best)) {
                    ba = ua;
                    best = u;
                }
            }
            if (best == NONE) break;
            cur = best;
            top = Math.max(top, h(cur));
        }
        return top;
    }

    /**
     * Ground at (x, z) after the river mouths around have shaped it: low marshy land along the
     * delta channels with creeks, ponds and bays between them, a front sloping down to the sea
     * floor, and sand bars off the mouths. Returns {@code ground} where no mouth reaches.
     */
    private double deltaGround(double x, double z, double ground, double base, Water out) {
        int sea = EngineSettings.SEA_LEVEL;
        // Deltas grow on shallow shelves; deep water stays (columns deeper than 32 are not shaped).
        double shelf = MathUtil.smoothstep(sea - 32, sea - 24, base);
        if (shelf <= 0) return ground;
        // Land only builds up where the sea is shallow; towards deep water the delta front
        // slopes down instead of ending at a cliff.
        double shallow = MathUtil.smoothstep(sea - 30, sea - 12, base);
        double raised = ground, carved = Double.POSITIVE_INFINITY;
        for (Mouth m : mouthsNear(x, z)) {
            {
                if (x < m.minX || x > m.maxX || z < m.minZ || z > m.maxZ) continue;
                double fromNode = Math.sqrt((x - m.x) * (x - m.x) + (z - m.z) * (z - m.z));
                double back = (x - m.apexX) * m.ux + (z - m.apexZ) * m.uz;
                double fade = shelf * MathUtil.smoothstep(-40, -10, back) * (1 - MathUtil.smoothstep(556, 592, fromNode));
                if (fade <= 0) continue;
                double reachF = Math.min(1, 3 * fade);
                double outline = 0.5 + 0.5 * deltaNoise.sample(m.noiseX + x / 40.0, m.noiseZ + z / 40.0);
                // Bars: low mounds of sand, most just under the water, some breaking the surface.
                double[] br = m.bar;
                for (int i = 0; i < br.length; i += 4) {
                    double d = Math.sqrt((x - br[i]) * (x - br[i]) + (z - br[i + 1]) * (z - br[i + 1]));
                    double rr = br[i + 2] * (0.8 + 0.4 * outline);
                    if (d >= rr) continue;
                    double q = d / rr, bump = (1 - q * q) * (1 - q * q); // rounds off to nothing at the edge
                    double peak = sea - 1 + br[i + 3];
                    if (peak > ground) raised = Math.max(raised, ground + (peak - ground) * bump * reachF * shallow);
                }
                if (!m.delta) continue;
                // (Pools of every size, in groups; with a single noise the islands looked like cheese.)
                double pn = 0.62 * deltaNoise.sample(m.noiseX - x / 31.0, m.noiseZ + z / 31.0) + 0.42 * deltaNoise.sample(m.noiseX - x / 12.0, m.noiseZ + z / 12.0)
                        + 0.4 * deltaNoise.sample(m.noiseX + z / 90.0, m.noiseZ - x / 90.0) - 0.06;
                double front = m.front * (0.6 + 0.8 * outline);
                double nearMain = Double.MAX_VALUE;
                double[] sg = m.seg;
                for (int i = 0; i < sg.length; i += Mouth.SEG) {
                    double vx = sg[i + 2] - sg[i], vz = sg[i + 3] - sg[i + 1];
                    double len2 = vx * vx + vz * vz;
                    double t = len2 == 0 ? 0 : MathUtil.clamp(((x - sg[i]) * vx + (z - sg[i + 1]) * vz) / len2, 0, 1);
                    double qx = sg[i] + t * vx - x, qz = sg[i + 1] + t * vz - z;
                    double dc = Math.sqrt(qx * qx + qz * qz);
                    double wc = MathUtil.lerp(t, sg[i + 4], sg[i + 5]), sc = MathUtil.lerp(t, sg[i + 6], sg[i + 7]);
                    double fc = MathUtil.lerp(t, sg[i + 8], sg[i + 9]);
                    boolean minor = sg[i + 10] > 0;
                    // Land along the channel, narrowing seawards and dying out just before the
                    // channel's own mouth, so every channel opens into the sea.
                    double band = 0.5 * wc + m.band * (6 + 0.12 * m.reach) * (1 - 0.45 * sc) * (0.7 + 0.6 * outline)
                            * (minor ? 0.5 : 1 - 0.85 * MathUtil.smoothstep(0.7, 0.95, fc));
                    // (No rim around the very end: it closed the channel off from the sea.)
                    if (!minor) band = MathUtil.lerp(MathUtil.smoothstep(0.88, 0.97, fc), band, 0.45 * wc);
                    if (!minor) nearMain = Math.min(nearMain, dc - 0.5 * wc);
                    double under = sea - 1.3 - 2.5 * sc - 16 * (1 - shallow) - front * Math.max(0, dc - 0.8 * band);
                    // (Nothing to raise or carve here: skipping changes nothing.)
                    if (under <= ground && dc >= band && dc >= 0.5 * wc) continue;
                    double landF = (1 - MathUtil.smoothstep(0.6 * band, band, dc)) * shallow;
                    // A low natural levee a few blocks back from the water, not a wall at its edge.
                    double levee = MathUtil.smoothstep(0.5 * wc, 0.5 * wc + 3, dc) * (1 - MathUtil.smoothstep(0.5 * wc + 3, 0.5 * wc + 10, dc));
                    double landTop = sea + 0.2 + 1.2 * (1 - sc) + (minor ? 0.3 : 0.8) * levee;
                    // Ponds and marsh pools in the islands, more in a wet climate.
                    double pond = MathUtil.smoothstep(m.marsh, m.marsh + 0.17, pn) * MathUtil.smoothstep(0.5 * wc + 6, 0.5 * wc + 14, dc);
                    landTop = MathUtil.lerp(pond, landTop, sea - 2.6);
                    double target = MathUtil.lerp(landF, under, landTop);
                    if (target > ground) raised = Math.max(raised, ground + (target - ground) * reachF);
                    if (dc < 0.5 * wc) {
                        double rr = dc / (0.5 * wc);
                        // Creeks are shallow; channels shoal a little towards their bar.
                        double depth = minor ? 0.8 + 0.12 * wc : (1.2 + 0.07 * wc) * (1 - 0.35 * MathUtil.smoothstep(0.85, 1.0, fc));
                        double bed = sea - 1 - depth * (1 - rr * rr) - 0.6;
                        // (At its mouth it runs out over the shoal instead of ending as a round pit.)
                        if (!minor) bed = MathUtil.lerp(MathUtil.smoothstep(0.75, 1, fc), bed, Math.max(bed, sea - 2.4));
                        carved = Math.min(carved, bed + (1 - reachF) * 20);
                        out.deltaChannel = Math.max(out.deltaChannel, wc);
                    }
                }
                // The delta plain: a fan of low marsh from the apex out to an uneven arc, with
                // shallow bays where the channels lie far apart, so the islands between them
                // differ in size and shape. Past the arc it slopes down to the sea floor.
                if (m.plain > 0) {
                    double ddx = x - m.apexX, ddz = z - m.apexZ, dist = Math.sqrt(ddx * ddx + ddz * ddz);
                    double ang = StrictMath.atan2(ddz, ddx) - StrictMath.atan2(m.uz, m.ux);
                    ang -= 2 * Math.PI * Math.floor((ang + Math.PI) / (2 * Math.PI));
                    // Each side of the fan has its own ragged edge.
                    double halfFan = 0.5 * m.fan * (0.7 + 0.6 * (0.5 + 0.5 * deltaNoise.sample(m.noiseX + dist / 70.0, m.noiseZ + (ang < 0 ? 9.1 : 23.7))));
                    ang = Math.abs(ang);
                    double arc = 0.5 + 0.5 * deltaNoise.sample(m.noiseX + ang * 2.2, m.noiseZ - 3.7);
                    double rad = m.reach * (0.62 + 0.4 * arc) * (1 - 0.25 * MathUtil.smoothstep(0.4 * halfFan, halfFan, ang));
                    double outside = Math.max(0, dist - rad) + Math.max(0, ang - halfFan) * dist;
                    double plainF = (1 - MathUtil.smoothstep(0, 18, outside)) * shallow * m.plain;
                    double bay = MathUtil.smoothstep(m.bayGap, 1.8 * m.bayGap, nearMain) * MathUtil.smoothstep(0.3 * rad, 0.75 * rad, dist);
                    double top = sea + 0.3 + 0.9 * MathUtil.clamp(1 - dist / rad, 0, 1);
                    double pond = MathUtil.smoothstep(m.marsh, m.marsh + 0.17, pn);
                    top = MathUtil.lerp(Math.max(bay, pond), top, bay > pond ? sea - 1.8 : sea - 2.6);
                    double under = sea - 1.3 - 16 * (1 - shallow) - front * outside;
                    double target = MathUtil.lerp(plainF, under, top);
                    if (target > ground) raised = Math.max(raised, ground + (target - ground) * reachF);
                }
            }
        }
        return Math.min(raised, carved);
    }

    /** Per thread: the shaping mouths for the last 64-block cell asked (mark of the owner, cell, list). */
    private static final ThreadLocal<Object[]> MOUTHS = ThreadLocal.withInitial(() -> new Object[3]);
    /** (Not the owner itself: a thread that has nothing more to do here would keep the whole world in memory.) */
    private final Object mark = new Object();

    /**
     * Every delta or barred mouth whose box reaches the 64-block cell around (x, z). The nodes
     * scanned cover 5 cells around (595 blocks less the jitter), past where a mouth fades out.
     */
    private List<Mouth> mouthsNear(double x, double z) {
        int cx = Math.floorDiv((int) Math.floor(x), 64), cz = Math.floorDiv((int) Math.floor(z), 64);
        long key = ((long) cx << 32) | (cz & 0xffffffffL);
        Object[] cache = MOUTHS.get();
        if (cache[0] == mark && cache[1] != null && (Long) cache[1] == key) {
            @SuppressWarnings("unchecked") List<Mouth> l = (List<Mouth>) cache[2];
            return l;
        }
        double x0 = cx * 64.0, z0 = cz * 64.0, x1 = x0 + 64, z1 = z0 + 64;
        List<Mouth> l = new ArrayList<>(2);
        for (int i = Math.floorDiv((int) x0, G) - 5; i <= Math.floorDiv((int) x1, G) + 5; i++) {
            for (int j = Math.floorDiv((int) z0, G) - 5; j <= Math.floorDiv((int) z1, G) + 5; j++) {
                Mouth m = mouth(id(i, j));
                if (m == null || m.kind == Mouth.ESTUARY) continue;
                if (m.maxX < x0 || m.minX > x1 || m.maxZ < z0 || m.minZ > z1) continue;
                l.add(m);
            }
        }
        cache[0] = mark;
        cache[1] = key;
        cache[2] = l;
        return l;
    }

    private static final ThreadLocal<double[]> NEAR = ThreadLocal.withInitial(() -> new double[96]);
    private static final ThreadLocal<double[]> LEVEES = ThreadLocal.withInitial(() -> new double[64]);
    private static final ThreadLocal<int[]> NEAR_K = ThreadLocal.withInitial(() -> new int[32]);

    /** That factor for a river of width w: the valley of a big one does not change so much. */
    private static double broadness(double broad, double w) {
        return 1 + (broad - 1) * MathUtil.lerp(MathUtil.smoothstep(7, 20, w), 1, 0.3);
    }

    /**
     * How high the land stands over the water beside a river. In green country mostly level with it,
     * in dry country a bank of a block or two; higher where a bend undercuts it ({@code across} near
     * 1), low inside the bend (near -1); {@code lie} makes stretches of every river differ. In a clear valley
     * the river has cut into its plain, too.
     */
    private static double bankRise(double green, double lie, double across, double steep, double vale) {
        double rise = MathUtil.lerp(green, 1.9, 0.25) + MathUtil.lerp(green, 1.2, 0.75) * lie
                + (across > 0 ? 3.4 * Math.max(0, across - 0.22) : 0.6 * across) + 0.4 * MathUtil.smoothstep(0.4, 1.1, steep) + 0.5 * green * MathUtil.smoothstep(0.2, 0.55, vale);
        // (Only where all of this is very low does the land beside the river stand under water.)
        return rise >= 0.1 ? rise : Math.min(0.1, rise + 0.7);
    }

    /**
     * The bed of a river with its bars, where it is {@code bk} without them under water at {@code bs}.
     * {@code u} runs across the channel from -1 to 1, {@code sk} is its deepest line, {@code turn}
     * how much of a point bar lies here (see {@link Piece#bar}).
     */
    private double bars(double x, double z, double bk, double bs, double bw, double bend, double sk, double u, double turn) {
        // Sand and gravel bars on the inner side, here and there above the water;
        // in a real bend always (a point bar), on small rivers just under it.
        double patch = MathUtil.smoothstep(0.25, 0.6, grains(x + 5500, z - 7700, 1.5 * bw)), inner = MathUtil.smoothstep(0.25, 0.6, Math.abs(bend));
        // (In tongues, here half across the river and there none: a strip of one width was a kerb.)
        double tongue = 0.4 * bedNoise.sample(x / 19 - 33.8, z / 19 + 4.9) + 0.1 * bedNoise.sample(x / 7 + 2.6, z / 7 - 13.2);
        double bar = Math.max(patch, inner)
                * MathUtil.smoothstep(0.3, 0.75, (sk >= 0 ? -u : u) + tongue)
                // only where the deep line is clearly on one side: no bar
                // jumping across the channel where it changes sides
                * MathUtil.smoothstep(0.06, 0.18, Math.abs(sk));
        // (All of them under the water. What comes out of it is the one crescent below: scraps of land beside that looked like dirt.)
        bk = Math.max(bk, MathUtil.lerp(bar, bk, bs - 1.1));
        double size = Math.abs(turn);
        if (size < 0.01) return bk;
        // The point bar of a big river: a crescent as wide as a good part of the channel, low and
        // bare at the water, a little higher behind, where the bank takes it up (see {@link #valleySide}).
        // (All of it by degrees from its tip on: where it began at a certain size there was a straight step across the river.)
        double full = MathUtil.smoothstep(0, 0.35, size), in = turn > 0 ? -u : u, edge = barEdge(size) + 0.13 * full * grains(x - 1710, z + 4090, 0.8 * bw + 6);
        // From its water line it goes down under the water one block in three.
        double up = (in - edge) * 0.5 * bw;
        return Math.max(bk, Math.floor(bs + 1e-4) + 0.35 + (up > 0 ? barTop(up, bw) : MathUtil.lerp(full, 2.5, 0.34) * up));
    }

    /** Where across the channel (-1 to 1) a point bar of this size begins. */
    private static double barEdge(double size) {
        return 1.02 - Math.pow(size, 0.8);
    }

    /** How high it stands so many blocks from its water line, over its edge there: a level belt of sand, the wider the river, then a block up to the grass. */
    private static double barTop(double up, double w) {
        return Math.min(1.1, 0.65 * up / (2.6 + 0.1 * w));
    }

    /**
     * Beside some winding reaches lies an old arm: the crescent of a bend that the river has cut off, with
     * still water at the river's level. On the outer side of the river's bend, where its own next bends turn away.
     */
    private void leaveArm(Piece p, long n, double w, long hash) {
        double cx = p.x[p.segs / 2], cz = p.z[p.segs / 2];
        double own = Hash.unit(Hash.mix(hash + 41));
        if (own > MathUtil.lerp(mood(cx, cz), 0.02, 0.13)) return;
        // (Never by two pieces in a row: such arms ran into each other.)
        for (long o : new long[]{next(n), mainUpstream(n)}) {
            if (o != NONE && Hash.unit(Hash.mix(Hash.mix(o ^ seed ^ 0x3EA7DE55L) + 41)) < own) return;
        }
        double level = Math.floor(p.surface(0, 0, false) + 1e-4);
        if (level != Math.floor(p.surface(0.999, 0, false) + 1e-4)) return;
        int m = p.segs / 2;
        double vx = p.x[m + 1] - p.x[m - 1], vz = p.z[m + 1] - p.z[m - 1], l = Math.hypot(vx, vz);
        if (l < 1e-6) return;
        boolean left = Math.abs(p.k[m]) * w > 0.06 ? p.k[m] < 0 : Hash.unit(Hash.mix(hash + 42)) < 0.5;
        if (room(n, left) < 0.25) return;
        double ux = (left ? -vz : vz) / l, uz = (left ? vx : -vx) / l, turn = 0.7 * (Hash.unit(Hash.mix(hash + 43)) - 0.5);
        double r = Math.min(46, w * (0.85 + 0.9 * Hash.unit(Hash.mix(hash + 44))) + 4), half = 0.5 * w * (0.34 + 0.24 * Hash.unit(Hash.mix(hash + 45))) + 0.8;
        double open = 1.5 + 0.7 * Hash.unit(Hash.mix(hash + 46)), loop = 0.8 + 0.7 * Hash.unit(Hash.mix(hash + 48)), lean = 0.9 * (Hash.unit(Hash.mix(hash + 49)) - 0.5);
        double cos = Math.cos(turn), sin = Math.sin(turn), dirX = ux * cos - uz * sin, dirZ = ux * sin + uz * cos;
        // Land lies between the river and the nearer end of the arm.
        double end = loop * r * Math.cos(open), away = 0.75 * w + 3 + 0.1 * r + 6 * Hash.unit(Hash.mix(hash + 47)) - end * (cos - lean * sin) + r * Math.sin(open) * Math.abs(sin);
        double ax = cx + ux * away, az = cz + uz * away;
        // (Only in the level land by the river: no pit in a hillside, nor a pond over lower ground.)
        TerrainEngine.Column c = new TerrainEngine.Column();
        for (int q = -1; q <= 1; q++) {
            double a = loop * r * Math.cos(1.2 * q), b = r * Math.sin(1.2 * q) + lean * a, px = ax + a * dirX - b * dirZ, pz = az + a * dirZ + b * dirX;
            double land = Math.max(groundAt(px, pz, c), sediment(id((int) Math.round(px / G), (int) Math.round(pz / G)))) - level;
            if (land < 1 || land > 9) return;
        }
        p.arm = new double[]{ax, az, r, half, open, dirX, dirZ, level, loop, lean};
    }

    /** How high the land stands at a column by an old arm (see {@link #leaveArm}): its bed, its edge, then a gentle side. */
    private double besideArm(double[] arm, double x, double z) {
        double dx = x - arm[0], dz = z - arm[1], r = arm[2], open = arm[4];
        if (Math.hypot(dx, dz) > 2.4 * r + 45) return Double.POSITIVE_INFINITY;
        // (Every loop is long or short, leans to one side and wavers: drawn with compasses they looked made.)
        double size = 2.6 * r, wave = bedNoise.sample(x / size + 14.6, z / size - 88.1), other = bedNoise.sample(x / size - 41.3, z / size + 27.9);
        dx += 0.3 * r * wave;
        dz += 0.3 * r * other;
        double out = arm[5] * dx + arm[6] * dz, a = out / arm[8], b = arm[5] * dz - arm[6] * dx - arm[9] * out, l = Math.hypot(a, b);
        double at = Math.atan2(b, a), end = MathUtil.clamp(at, -open, open), e;
        if (at == end) {
            e = Math.abs(l - r) - arm[3] * Math.sqrt(1 - at * at / (open * open)) * (1 + 0.4 * wave - 0.25 * other);
        } else {
            e = Math.hypot(a - r * Math.cos(end), b - r * Math.sin(end));
        }
        return arm[7] + (e < 0 ? Math.max(-1.4, 0.45 * e - 0.15) : 0.15 + 0.12 * Math.min(e, 3) + (l < r ? 0.1 : 0.42) * Math.max(0, e - 3)); // (Low and level inside.)
    }

    /** How far a river of width w may run in a hollow with sides of grass (see {@link #rounded}), 0..1: small and middle ones in green, gentle country. */
    private static double hollow(double w, double green, double steep) {
        return MathUtil.smoothstep(3.2, 5.5, w) * (1 - MathUtil.smoothstep(18, 30, w)) * MathUtil.smoothstep(0.3, 0.6, green) * (1 - MathUtil.smoothstep(0.35, 0.7, steep));
    }

    /** The side of such a hollow, {@code foot} blocks up from its foot: steepest there, rounding off into land {@code high} blocks above. */
    private static double rounded(double foot, double high) {
        return high <= 0 ? 0 : Math.min(5, 0.8 * high) * (1 - Math.exp(-foot / 6));
    }

    /** Width of the level ground on either side of a river: wide in wet lowlands. */
    private static double floodplain(double w, double steep, double damp) {
        return Math.min(MathUtil.clamp(w * 0.6, 2, 70) * (1 + 1.6 * damp) + 3 * damp, Math.min(70, 10 + 0.7 * w)) / (1 + 2 * steep);
    }

    /**
     * The lowest valley wall any segment of block b of piece p could give the column at x, z
     * (land level {@code land}), or minus infinity where the block may reach the channel.
     * Mirrors the valley wall in {@link #valleySide} with each term at its most favourable.
     */
    private static double wallBound(Piece p, int b, double x, double z, double land, double spur, double fray, double broad) {
        double ex = Math.max(0, Math.max(p.bx0[b] - x, x - p.bx1[b])), ez = Math.max(0, Math.max(p.bz0[b] - z, z - p.bz1[b]));
        double dm = Math.sqrt(ex * ex + ez * ez), half = p.bw[b] * 0.5 + ragSize(p.bw[b] * 0.5);
        if (dm < half) return Double.NEGATIVE_INFINITY;
        if (dm >= p.reach) return Double.POSITIVE_INFINITY;
        double floodMax = floodplain(p.bw[b], p.steep, p.bDamp[b]) * 1.8 * Math.max(broad, broadness(broad, p.bw[b])) + (p.seep == null ? 0 : SEEP * (1 + p.niche));
        double climbMin = Math.max(p.steep, (land - p.bankTop - 1) / (VALLEY_CLIMB + 3 * p.bw[b]));
        double edgeMin = Math.max(0, dm - (p.reach - p.rim));
        double foot = Math.max(0, dm - half - floodMax + (p.seep == null ? spur * p.spurs + fray : Math.min(0, spur) * p.spurs + Math.min(0, fray)));
        return p.bBank[b] + p.bRise[b] + upFrom(foot) * climbMin + 0.03 * edgeMin * edgeMin;
    }

    /**
     * What a river is known by: its last node before it joins a greater one or ends. The same all along it. Followed
     * down for at most so many nodes.
     */
    long riverOf(long n, int most) {
        long m;
        for (int k = 0; k < most && (m = next(n)) != NONE && (!runs(n) || mainUpstream(m) == n || mainUpstream(m) == NONE); k++) n = m;
        return n;
    }

    /** What a lake is known by: the deepest place of its hollow. */
    long lakeAt(double x, double z) {
        return sinkOf(nearestNode(x, z));
    }

    /** Whether the lake at a place has no way out. */
    boolean lakeEnds(double x, double z) {
        long pit = lakeAt(x, z);
        return pit != NONE && pit != SINK_OCEAN && lake(pit).outlet == NONE;
    }

    /** Nearest lattice node to a block position. */
    long nearestNode(double x, double z) {
        int ci = (int) Math.round(x / G), cj = (int) Math.round(z / G);
        long best = NONE;
        double bd = Double.MAX_VALUE;
        for (int a = -1; a <= 1; a++) {
            for (int b = -1; b <= 1; b++) {
                long m = id(ci + a, cj + b);
                double dx = nodeX(m) - x, dz = nodeZ(m) - z;
                double d = dx * dx + dz * dz;
                if (d < bd) {
                    bd = d;
                    best = m;
                }
            }
        }
        return best;
    }

    /** Every river piece in a box of blocks. */
    void forEachRiver(int x0, int z0, int x1, int z1, RiverVisitor v) {
        // A piece reaches from its node up to its downstream node, up to ~2 cells away.
        for (int i = Math.floorDiv(x0, G) - 2; i <= Math.floorDiv(x1, G) + 2; i++) {
            for (int j = Math.floorDiv(z0, G) - 2; j <= Math.floorDiv(z1, G) + 2; j++) {
                Piece p = cachedPiece(id(i, j));
                if (p != null) v.visit(p);
            }
        }
    }

    private static final Piece NO_PIECE = new Piece();

    /** Biggest share of the drop that fits as these tiers, or 0. */
    private static double fallShare(int tiers, double drop, double top, double len, boolean trib, double steepM,
                                     double r5, double[] allowed, int samples, double[] startOut, double r2) {
        for (double share = 0.9; share >= 0.3; share -= 0.1) {
            double total = drop * share, each = total / tiers;
            if (each < 4) continue;
            double spacing = tiers == 1 ? 0 : (trib ? each / steepM + 3 : 6 + 0.3 * each + 8 * r5);
            double[] hs = new double[tiers];
            java.util.Arrays.fill(hs, each);
            // Every start that keeps the water in; pick one of them at random.
            int found = 0;
            double[] starts = new double[64];
            for (double st = 0.1; st <= 0.9; st += 1.0 / 48) {
                double[] ps = new double[tiers];
                for (int i = 0; i < tiers; i++) ps[i] = st + i * spacing / len;
                if (ps[tiers - 1] > 0.93) break;
                if (holds(top, drop - total, ps, hs, allowed, samples) && found < starts.length) starts[found++] = st;
            }
            if (found == 0) continue;
            if (startOut != null) startOut[0] = starts[Math.min(found - 1, (int) (r2 * found))];
            return share;
        }
        return 0;
    }

    private static double[] placeFalls(int tiers, double drop, double top, double len, boolean trib, double steepM,
                                       double r2, double r5, double[] allowed, int samples) {
        double[] start = new double[1];
        double share = fallShare(tiers, drop, top, len, trib, steepM, r5, allowed, samples, start, r2);
        if (share == 0) return null;
        double each = drop * share / tiers;
        double spacing = tiers == 1 ? 0 : (trib ? each / steepM + 3 : 6 + 0.3 * each + 8 * r5);
        double[] at = new double[tiers];
        for (int i = 0; i < tiers; i++) at[i] = start[0] + i * spacing / len;
        return at;
    }

    private static double lastFallHeight(int tiers, double drop, double top, double len, boolean trib, double steepM,
                                         double r5, double[] allowed, int samples) {
        return drop * fallShare(tiers, drop, top, len, trib, steepM, r5, allowed, samples, null, 0) / tiers;
    }

    /** This height in so many unequal parts. */
    private static double[] unequal(int parts, double all, long hash) {
        double[] hs = new double[parts];
        double sum = 0;
        for (int i = 0; i < parts; i++) sum += hs[i] = 0.35 + 1.65 * Hash.unit(Hash.mix(hash + 20 + i));
        for (int i = 0; i < parts; i++) hs[i] *= all / sum;
        return hs;
    }

    /** True when a profile with these falls never runs above the allowed levels. */
    private static boolean holds(double top, double lin, double[] at, double[] height, double[] allowed, int samples) {
        for (int j = 0; j <= samples; j++) {
            double tau = j / (double) samples, s = top - lin * tau;
            for (int i = 0; i < at.length; i++) if (tau >= at[i]) s -= height[i];
            if (s > allowed[j] + 0.01) return false;
        }
        return true;
    }

    /**
     * How broken the rock by a waterfall is here, 0..1: in buttresses a dozen steps wide, their edges in whole blocks of it.
     * (With each of those at a depth of its own no ledge ran on from one to the next, and the cliff was a row of pillars.)
     */
    private double crag(double x, double z) {
        return MathUtil.clamp(0.5 + 0.6 * bedNoise.sample(x / 13 + 61.2, z / 13 - 18.4) + 0.3 * (joint(x, z) - 0.5), 0, 1);
    }

    /** Width of a block of rock between its joints. */
    private static final double JOINT = 3.6;

    /**
     * Rock breaks along its joints into blocks: a number 0..1, the same all over the one that stands here. (Every other
     * block has one of the upper half: with chance alone three in a row stood in line, and that was a flat wall again.)
     */
    private static double joint(double x, double z) {
        int ci = (int) Math.floor(x / JOINT), cj = (int) Math.floor(z / JOINT);
        double best = Double.MAX_VALUE;
        long of = 0;
        int odd = 0;
        for (int i = ci - 1; i <= ci + 1; i++) {
            for (int j = cj - 1; j <= cj + 1; j++) {
                long own = Hash.cell(0x101A7L, i, j);
                double dx = (i + 0.1 + 0.8 * Hash.unit(own)) * JOINT - x, dz = (j + 0.1 + 0.8 * Hash.unit(Hash.mix(own + 1))) * JOINT - z, d = dx * dx + dz * dz;
                if (d < best) {
                    best = d;
                    of = own;
                    odd = i + j & 1;
                }
            }
        }
        return 0.5 * (odd + Hash.unit(Hash.mix(of + 2)));
    }

    /**
     * True for the fast water above and below a waterfall and the ground wet by its spray: there is no ice there.
     * Also says what the ground around a fall is: rock right by the water, soil on the slopes further away. And how far the
     * layers of rock stand out of its cliffs, as on every other wall in the mountains ({@link Strata}): ledges that run level
     * along the cliff. (Without them each column of it ended at a height of its own, like the pipes of an organ.)
     */
    private boolean byFall(double x, double z, double h, List<Piece> pieces, double[] near, int[] nearK, int count, Water out) {
        boolean rush = false;
        out.ledge = 0;
        for (int i = 0; i < count; i++) {
            Piece p = pieces.get(i);
            double gap = near[i * 3] - near[i * 3 + 2];
            if (gap < 2.5 && p.byLip((nearK[i] + 0.5) / p.segs)) rush = true;
            if (!p.falls() || gap > 45) continue;
            int k = nearK[i];
            double vx = p.x[k + 1] - p.x[k], vz = p.z[k + 1] - p.z[k], len2 = vx * vx + vz * vz;
            double t = len2 == 0 ? 0 : MathUtil.clamp(((x - p.x[k]) * vx + (z - p.z[k]) * vz) / len2, 0, 1);
            double tg = (k + t) / p.segs, past = p.past(tg);
            boolean by = past > -9 && past < 14;
            rush |= by && gap < 2.5;
            boolean water = !Double.isNaN(out.surface);
            if (water && !(by && out.riverWidth > 0 && out.ground >= Math.floor(out.surface))) continue;
            if (out.bank != 0 && out.bank != Surface.SOFT && out.bank != Surface.EARTH) continue;
            double crag = crag(x, z);
            if (!water) {
                // How steep the cliff is here, over five blocks of it, where it is cut into the land at all. (Above the lip the bank holds the water: nothing is broken out of it.)
                double way = 2.5 / Math.max(1, Math.sqrt(len2) * p.segs);
                double u = Math.copySign(Math.min(gap, 2) + near[i * 3 + 2], vx * (p.z[k] - z) - vz * (p.x[k] - x));
                double steep = 0.2 * (p.beside(tg - way, gap, crag, out.cleft, out.evenOut, u) - p.beside(tg + way, gap, crag, out.cleft, out.evenOut, u));
                // (The sides of the ravine below it count by how far they have climbed. Nor does a layer come out below the water of the pool.)
                double up = Math.max(0, out.ground - Math.floor(near[i * 3 + 1] + 1e-4) - 1.05);
                steep = Math.max(steep, 0.8 * up / (gap + 3));
                double ledge = Math.min(Math.min(8, 2 * steep), Math.min(up, 1 + 1.5 * gap)) * MathUtil.smoothstep(0.3, 0.9, steep) * MathUtil.smoothstep(44, 28, gap) * MathUtil.smoothstep(0.5, 4, h - out.ground)
                        * MathUtil.lerp(MathUtil.smoothstep(2, 5, gap), MathUtil.smoothstep(0, 1, past), 1);
                out.ledge = Math.max(out.ledge, ledge);
            }
            out.bank = by && (water || gap < 2.2 + 1.6 * crag) ? Surface.ROCKS : out.ledge > 0.8 || past > -4 && past < 14 && gap < 9 + 5 * crag ? Surface.CRAG : Surface.SOFT;
        }
        return rush;
    }

    private double groundAt(double x, double z, TerrainEngine.Column c) {
        engine.sampleBase((int) Math.floor(x), (int) Math.floor(z), c);
        return c.height;
    }

    /** Every waterfall in a box of blocks: position, total height and river width. */
    void forEachFall(int x0, int z0, int x1, int z1, FallVisitor v) {
        for (int i = Math.floorDiv(x0, G) - 1; i <= Math.floorDiv(x1, G) + 1; i++) {
            for (int j = Math.floorDiv(z0, G) - 1; j <= Math.floorDiv(z1, G) + 1; j++) {
                long n = id(i, j);
                if (ocean(n)) continue;
                double a = acc(n);
                if (stream(n) != WATER || next(n) == NONE) continue;
                Profile p = profile(n);
                if (p.falls() == 0) continue;
                long d = next(n);
                double total = 0;
                for (double hgt : p.height) total += hgt;
                double tau = p.at[0];
                double x = MathUtil.lerp(tau, nodeX(n), nodeX(d)), z = MathUtil.lerp(tau, nodeZ(n), nodeZ(d));
                if (x >= x0 && x <= x1 && z >= z0 && z <= z1) v.visit(x, z, total, p.falls(), width(a));
            }
        }
    }

    interface FallVisitor {
        void visit(double x, double z, double height, int tiers, double width);
    }

    interface RiverVisitor {
        void visit(Piece p);
    }
}
