package dev.tellus.engine;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * Rivers and lakes from real drainage.
 *
 * <p>Water moves on a lattice of nodes (one per {@link #G} blocks, slightly jittered). Every node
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
    private static final int TILE = 64;
    private static final int MAX_TILES = Integer.getInteger("tellus.maxTiles", 256);
    /** Discharge where a stream starts, in node areas of rain. */
    static final double RIVER_MIN_ACC = 18;
    /** A flood bigger than this is an endorheic basin: its lake keeps the level it reached. */
    private static final int FLOOD_CAP = 20_000;
    /** Distance from a river where it can still shape the ground (widest half-width + valley). */
    static final int REACH = 420;
    /** How far from a wet node its water may reach, and the bank beyond that. */
    private static final double LAKE_REACH = G * 1.1, LAKE_BANK = 40;
    /** Sediment floors fade out before this distance from their node. (The 4x4 window holds 1.65 G.) */
    private static final double FILL_REACH = G * 1.4;

    private static final int[] DI = {1, 1, 0, -1, -1, -1, 0, 1};
    private static final int[] DJ = {0, 1, 1, 1, 0, -1, -1, -1};
    private static final byte DIR_UNKNOWN = -3, DIR_OCEAN = -2, DIR_PIT = -1;
    private static final long SINK_UNKNOWN = Long.MIN_VALUE, SINK_OCEAN = Long.MIN_VALUE + 1;
    static final long NONE = Long.MIN_VALUE + 2;
    // Release/acquire for caches whose value depends on other writes (C2ME fills chunks in parallel).
    private static final VarHandle FLOATS = MethodHandles.arrayElementVarHandle(float[].class);
    private static final VarHandle PIECES = MethodHandles.arrayElementVarHandle(Piece[].class);
    private static final VarHandle TILES = MethodHandles.arrayElementVarHandle(Tile[].class);

    /** A pit's basin after flooding. */
    static final class Lake {
        final long pit;
        final double level;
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

        Lake(long pit, double level, long outlet, long[] path, int area, double depth, boolean wet, double sediment) {
            this.pit = pit;
            this.level = level;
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

    private static final class Tile {
        final float[] h = new float[TILE * TILE];
        final float[] rain = new float[TILE * TILE];
        final float[] steep = new float[TILE * TILE];
        /** Deepest cut a river may make here before a lake forms instead. */
        final float[] maxCut = new float[TILE * TILE];
        final byte[] dir = new byte[TILE * TILE];
        final long[] sink = new long[TILE * TILE];
        final long[] next = new long[TILE * TILE];
        final float[] acc = new float[TILE * TILE];
        final float[] surf = new float[TILE * TILE];
        final Lake[] lake = new Lake[TILE * TILE];
        final Lake[] wetAt = new Lake[TILE * TILE];
        final Piece[] piece = new Piece[TILE * TILE];
        /** Sediment floor at the node: NaN unknown, -inf none. */
        final float[] sedAt = new float[TILE * TILE];

        final int ti, tj;

        Tile(int ti, int tj) {
            this.ti = ti;
            this.tj = tj;
            Arrays.fill(sedAt, Float.NaN);
            Arrays.fill(dir, DIR_UNKNOWN);
            Arrays.fill(sink, SINK_UNKNOWN);
            Arrays.fill(next, SINK_UNKNOWN);
            Arrays.fill(acc, Float.NaN);
        }
    }

    private final TerrainEngine engine;
    private final long seed;
    private final Noise rainNoise;
    private final Map<Long, Tile> tiles = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Tile> eldest) {
            return size() > MAX_TILES;
        }
    };

    Hydrology(long seed, TerrainEngine engine) {
        this.engine = engine;
        this.seed = Hash.derive(seed, 40);
        this.rainNoise = new Noise(Hash.derive(seed, 41));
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
        return i * (double) G + G * 0.35 * (2 * Hash.unit(Hash.cell(seed, i, j)) - 1);
    }

    double nodeZ(int i, int j) {
        return j * (double) G + G * 0.35 * (2 * Hash.unit(Hash.mix(Hash.cell(seed, i, j) + 1)) - 1);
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
    private final Tile[] fast = new Tile[256];

    private Tile tile(int i, int j) {
        int ti = Math.floorDiv(i, TILE), tj = Math.floorDiv(j, TILE);
        int slot = (ti * 31 + tj) & 255;
        Tile t = (Tile) TILES.getAcquire(fast, slot);
        if (t != null && t.ti == ti && t.tj == tj) return t;
        long key = id(ti, tj);
        synchronized (tiles) {
            t = tiles.get(key);
        }
        if (t == null) {
            t = buildTile(ti, tj);
            synchronized (tiles) {
                Tile other = tiles.get(key);
                if (other != null) t = other;
                else tiles.put(key, t);
            }
        }
        TILES.setRelease(fast, slot, t); // release: readers also see the heights inside
        return t;
    }

    private Tile buildTile(int ti, int tj) {
        Tile t = new Tile(ti, tj);
        TerrainEngine.Column c = new TerrainEngine.Column();
        for (int a = 0; a < TILE; a++) {
            for (int b = 0; b < TILE; b++) {
                int i = ti * TILE + a, j = tj * TILE + b;
                double x = nodeX(i, j), z = nodeZ(i, j);
                engine.sampleBase((int) Math.round(x), (int) Math.round(z), c);
                int k = a * TILE + b;
                t.h[k] = (float) (c.height - c.detail);
                // Rain: large wet and dry zones, more rain on mountains.
                double wet = 0.5 + 0.5 * rainNoise.fbm(x, z, 1.0 / 11000, 3);
                t.rain[k] = (float) MathUtil.clamp(0.12 + 1.25 * wet * wet + 0.5 * c.uplift, 0.08, 1.6);
                double up = MathUtil.clamp(c.uplift, 0, 1);
                // Valley wall steepness: gentle in lowlands, steep in mountains, canyons in plateaus.
                t.steep[k] = (float) (0.22 + 0.95 * up + 1.6 * c.plateau);
                // Rivers may cut a little deeper in mountains and much deeper through plateaus
                // (rare canyons); elsewhere a deeper obstacle makes a lake.
                t.maxCut[k] = (float) (12 + 6 * up + 22 * c.plateau);
            }
        }
        return t;
    }

    private static int idx(long n) {
        return Math.floorMod(ni(n), TILE) * TILE + Math.floorMod(nj(n), TILE);
    }

    double h(long n) {
        return tile(n).h[idx(n)];
    }

    double rain(long n) {
        return tile(n).rain[idx(n)];
    }

    double steep(long n) {
        return tile(n).steep[idx(n)];
    }

    boolean ocean(long n) {
        return h(n) < EngineSettings.SEA_LEVEL;
    }

    /** Steepest-descent neighbour index 0..7, DIR_PIT or DIR_OCEAN. */
    private byte dir(long n) {
        Tile t = tile(n);
        int k = idx(n);
        byte d = t.dir[k];
        if (d != DIR_UNKNOWN) return d;
        double h0 = t.h[k];
        if (h0 < EngineSettings.SEA_LEVEL) {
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
            l = flood(pit);
            t.lake[k] = l;
        }
        return l;
    }

    /**
     * Floods a pit's basin in height order. The water rises over rims; the first node below the
     * current level that drains to a lower pit (or the sea) is where it spills.
     */
    private Lake flood(long pit) {
        record Entry(double h, long id) {}
        PriorityQueue<Entry> queue = new PriorityQueue<>((a, b) ->
                a.h != b.h ? Double.compare(a.h, b.h) : Long.compare(a.id, b.id));
        HashMap<Long, Long> parent = new HashMap<>();
        List<Double> popped = new ArrayList<>();
        double level = h(pit);
        queue.add(new Entry(level, pit));
        parent.put(pit, NONE);
        while (!queue.isEmpty()) {
            Entry e = queue.poll();
            if (e.id != pit && (e.h < EngineSettings.SEA_LEVEL || (e.h < level && before(sinkOf(e.id), pit)))) {
                return finish(pit, level, e.id, parent, popped);
            }
            level = Math.max(level, e.h);
            popped.add(e.h);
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

    private Lake finish(long pit, double level, long outlet, Map<Long, Long> parent, List<Double> popped) {
        int area = 0;
        for (double ph : popped) if (ph < level) area++;
        double depth = level - h(pit);
        long[] path;
        if (outlet == NONE) {
            path = new long[]{pit};
        } else {
            ArrayList<Long> rev = new ArrayList<>();
            for (long cur = outlet; cur != NONE; cur = parent.get(cur)) rev.add(cur);
            path = new long[rev.size()];
            for (int k = 0; k < path.length; k++) path[k] = rev.get(rev.size() - 1 - k);
        }
        // A lake where breaching would cut too deep, in endorheic basins, and now and then a
        // wide shallow lake on the plains.
        // Shallow basins are breached. Deeper ones become a lake or fill with sediment into a
        // flat valley floor. Now and then a wide shallow basin on the plains keeps a lake too.
        double maxCut = tile(pit).maxCut[idx(pit)];
        double roll = Hash.unit(Hash.mix(pit ^ seed));
        boolean wet;
        double sediment = Double.NaN;
        if (outlet == NONE) {
            wet = depth >= 2;
        } else if (depth > maxCut) {
            wet = roll < 0.3;
            if (!wet) sediment = level - maxCut;
        } else {
            wet = area >= 20 && depth >= 4 && roll < 0.15;
        }
        return new Lake(pit, level, outlet, path, area, depth, wet, sediment);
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

    private static final Lake NO_LAKE = new Lake(NONE, 0, NONE, new long[0], 0, 0, false, Double.NaN);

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
                if (l.wet && l.level > hn) {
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

    /** Node height with sediment filled in: what the rivers actually flow on. */
    double ground(long n) {
        return Math.max(h(n), sediment(n));
    }

    // ------------------------------------------------- discharge and surface

    /** Water gathered at this node from everything upstream, in node areas of rain. */
    double acc(long n) {
        Tile t = tile(n);
        float v = (float) FLOATS.getAcquire(t.acc, idx(n));
        return Float.isNaN(v) ? solve(n)[0] : v;
    }

    /** River surface Y at this node; never higher than upstream. */
    double surf(long n) {
        Tile t = tile(n);
        int k = idx(n);
        return Float.isNaN((float) FLOATS.getAcquire(t.acc, k)) ? solve(n)[1] : t.surf[k];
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
    private double[] solve(long n) {
        Map<Long, double[]> done = new HashMap<>();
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
            double sum = rain(cur);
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
                s = Math.min(wet.level, upSurf);
            } else {
                double cut = 1.2 + 0.04 * width(sum);
                s = Math.min(ground(cur) - cut, upSurf);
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

    // --------------------------------------------------------------- rivers

    /** River width in blocks for a discharge. */
    static double width(double acc) {
        return MathUtil.clamp(3 * StrictMath.pow(acc / RIVER_MIN_ACC, 0.45), 3, 150);
    }

    /** Water depth in the middle of the channel. */
    static double depth(double width) {
        return Math.min(9, 1.5 + 0.09 * width);
    }

    /** One smoothed piece of river around a node, as a short polyline. */
    static final class Piece {
        static final int K = 8;
        final double[] x = new double[K + 1], z = new double[K + 1];
        final double[] s = new double[K + 1], w = new double[K + 1];
        double steep;
        double minX, minZ, maxX, maxZ;
    }

    /** All river pieces that may affect the block box [x0..x1] x [z0..z1]. */
    List<Piece> collect(int x0, int z0, int x1, int z1) {
        List<Piece> out = new ArrayList<>();
        forEachRiver(x0 - REACH, z0 - REACH, x1 + REACH, z1 + REACH, p -> {
            if (p.maxX >= x0 - REACH && p.minX <= x1 + REACH && p.maxZ >= z0 - REACH && p.minZ <= z1 + REACH) {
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

        double cx = nodeX(n), cz = nodeZ(n);
        double dx = nodeX(down), dz = nodeZ(down);
        long main = NONE;
        double mainAcc = -1;
        for (int d = 0; d < 8; d++) {
            long m = step(n, d);
            if (ocean(m) || next(m) != n) continue;
            double ua = acc(m);
            if (ua >= RIVER_MIN_ACC && (ua > mainAcc || (ua == mainAcc && m < main))) {
                mainAcc = ua;
                main = m;
            }
        }
        double ax = main == NONE ? cx : (cx + nodeX(main)) * 0.5;
        double az = main == NONE ? cz : (cz + nodeZ(main)) * 0.5;
        boolean intoSea = ocean(down);
        boolean isMain = !intoSea && isMainUpstream(n, down, a);
        double bx = isMain ? (cx + dx) * 0.5 : dx;
        double bz = isMain ? (cz + dz) * 0.5 : dz;

        double sN = surf(n);
        double sD = intoSea ? EngineSettings.SEA_LEVEL - 1 : surf(down);
        double sA = main == NONE ? sN : (surf(main) + sN) * 0.5;
        double sB = isMain ? (sN + sD) * 0.5 : sD;
        double wN = width(a);
        double downW = intoSea ? wN : width(acc(down));
        double wA = main == NONE ? wN : (width(mainAcc) + wN) * 0.5;
        double wB = isMain ? (wN + downW) * 0.5 : wN;

        Piece p = new Piece();
        p.steep = steep(n);
        p.minX = p.minZ = Double.MAX_VALUE;
        p.maxX = p.maxZ = -Double.MAX_VALUE;
        for (int k = 0; k <= Piece.K; k++) {
            double t = k / (double) Piece.K, u = 1 - t;
            double px = u * u * ax + 2 * u * t * cx + t * t * bx;
            double pz = u * u * az + 2 * u * t * cz + t * t * bz;
            p.x[k] = px;
            p.z[k] = pz;
            p.s[k] = t < 0.5 ? MathUtil.lerp(t * 2, sA, sN) : MathUtil.lerp((t - 0.5) * 2, sN, sB);
            p.w[k] = t < 0.5 ? MathUtil.lerp(t * 2, wA, wN) : MathUtil.lerp((t - 0.5) * 2, wN, wB);
            p.minX = Math.min(p.minX, px);
            p.maxX = Math.max(p.maxX, px);
            p.minZ = Math.min(p.minZ, pz);
            p.maxZ = Math.max(p.maxZ, pz);
        }
        return p;
    }

    /** True when n brings the most water into {@code down} (ties by id). */
    private boolean isMainUpstream(long n, long down, double a) {
        for (int d = 0; d < 8; d++) {
            long u = step(down, d);
            if (u == n || ocean(u) || next(u) != down) continue;
            double ua = acc(u);
            if (ua > a || (ua == a && u < n)) return false;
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
    }

    /**
     * Carves river channels and valleys into {@code h} at (x, z) and fills lakes. Only lowers
     * ground, except for low banks that keep water from leaking out.
     */
    void apply(double x, double z, double h, double detail, List<Piece> pieces, Water out) {
        double ground = h;
        double surface = Double.NaN;
        double riverW = 0;
        boolean lake = false;
        // A 4x4 window anchored at the lattice cell holds every node closer than WINDOW blocks,
        // wherever the column is, so nothing jumps when the column crosses into the next cell.
        int ci = Math.floorDiv((int) Math.floor(x), G) - 1, cj = Math.floorDiv((int) Math.floor(z), G) - 1;

        // Lakes: the distance to the nearest wet node shapes a tent-like rim (the bed rises to the
        // level at the edge of the nodes' reach, then a bank slopes down to the land).
        Lake wet = null;
        double wetDist = LAKE_REACH + LAKE_BANK;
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
            double level = Math.floor(wet.level);
            // The outer slope steepens, so it meets the land long before the end of its reach.
            double beyond = Math.max(0, wetDist - LAKE_REACH);
            double rim = wetDist < LAKE_REACH ? level - 0.5 * (LAKE_REACH - wetDist)
                    : level - 0.5 * beyond - 0.06 * beyond * beyond;
            double base = Math.max(ground - detail, rim);
            if (wetDist < LAKE_REACH && base < level - 1) {
                // Lake bed: bumps fade out towards the shore, at least one block of water.
                double fade = MathUtil.clamp((level - base) / 4, 0, 1);
                ground = Math.max(rim, Math.min(base + detail * fade, level - 1.01));
                surface = level - 0.01;
                lake = true;
            } else {
                // Shore: bumps fade in away from the water line, so it is clean on both sides.
                double fade = Math.max(MathUtil.clamp((base - level) / 3, 0, 1),
                        MathUtil.smoothstep(LAKE_REACH + LAKE_BANK - 16, LAKE_REACH + LAKE_BANK, wetDist));
                ground = Math.max(rim, base + detail * fade);
            }
        }

        // Sediment-filled basins: a smooth blend of the filled nodes around, weighted by
        // distance. Towards the basin edge the floor sinks under the slopes instead of ending.
        if (!lake) {
            double wAll = 0, wSed = 0, sum = 0;
            for (int a = 0; a < 4; a++) {
                for (int b = 0; b < 4; b++) {
                    long m = id(ci + a, cj + b);
                    double dx = nodeX(m) - x, dz = nodeZ(m) - z;
                    double d = Math.sqrt(dx * dx + dz * dz);
                    if (d >= FILL_REACH) continue;
                    double w = MathUtil.smoothstep(FILL_REACH, G * 0.5, d);
                    wAll += w;
                    double sed = sediment(m);
                    if (sed == Double.NEGATIVE_INFINITY) continue;
                    wSed += w;
                    sum += w * sed;
                }
            }
            if (wSed > 0) {
                // Less than one node's worth of weight around: the floor fades out too.
                double f = wSed / Math.max(wAll, 1);
                double fill = sum / wSed - 50 * (1 - f) * (1 - f) - 12 * (1 - f) + 0.35 * detail;
                if (ground < fill) ground = fill;
            }
        }

        // Rivers, segment by segment: each segment has its own channel and valley, and the ground
        // is their smooth minimum. (Taking only the nearest point would jump inside bends.)
        double channel = Double.NaN, channelDist = Double.MAX_VALUE;
        double bed = Double.POSITIVE_INFINITY;
        // Per piece: its lowest shape here and its highest levee. A levee may not rise above
        // another river's shape, or a higher stream would wall off a lower one.
        double shape1 = Double.POSITIVE_INFINITY, shape2 = Double.POSITIVE_INFINITY;
        int shape1Of = -1, pieceIndex = -1;
        double[] levees = LEVEES.get();
        if (levees.length < pieces.size()) {
            levees = new double[pieces.size() * 2];
            LEVEES.set(levees);
        }
        for (Piece p : pieces) {
            pieceIndex++;
            levees[pieceIndex] = Double.NEGATIVE_INFINITY;
            if (x < p.minX - REACH || x > p.maxX + REACH || z < p.minZ - REACH || z > p.maxZ + REACH) continue;
            double shape = Double.POSITIVE_INFINITY;
            double nearD = Double.MAX_VALUE, nearS = 0, nearHalf = 0;
            for (int k = 0; k < Piece.K; k++) {
                double ax = p.x[k], az = p.z[k], vx = p.x[k + 1] - ax, vz = p.z[k + 1] - az;
                double len2 = vx * vx + vz * vz;
                double t = len2 == 0 ? 0 : MathUtil.clamp(((x - ax) * vx + (z - az) * vz) / len2, 0, 1);
                double qx = ax + t * vx - x, qz = az + t * vz - z;
                double d = Math.sqrt(qx * qx + qz * qz);
                if (d >= REACH) continue;
                double bs = MathUtil.lerp(t, p.s[k], p.s[k + 1]);
                double bw = MathUtil.lerp(t, p.w[k], p.w[k + 1]);
                double half = bw * 0.5;
                if (d < nearD) {
                    nearD = d;
                    nearS = bs;
                    nearHalf = half;
                }
                if (d < half) {
                    // Channel: parabolic bed under a flat water surface.
                    double r = d / half;
                    double bk = bs - depth(bw) * (1 - r * r) - 0.6;
                    bed = Math.min(bed, bk);
                    shape = Math.min(shape, bk);
                    if (d < channelDist) {
                        channelDist = d;
                        channel = bs;
                    }
                    riverW = Math.max(riverW, bw);
                } else {
                    // Valley: flat floodplain, then walls rising with the local steepness. The
                    // wall bends up steeply before REACH, so a valley never ends at a cell edge.
                    double flood = MathUtil.clamp(bw * 0.6, 2, 70) / (1 + 2 * p.steep);
                    double edge = Math.max(0, d - (REACH - 140));
                    double wall = bs + 1 + Math.max(0, d - half - flood) * p.steep + 0.03 * edge * edge;
                    ground = MathUtil.smoothMin(ground, wall, 3);
                    shape = Math.min(shape, wall);
                }
            }
            // Where the river runs above the land around it (on its own deposits), a gentle
            // natural levee keeps the water in instead of a wall. Measured from the nearest
            // point only: on a steep stream the water upstream must not raise the banks here.
            if (nearD >= nearHalf && nearD < REACH) {
                double e = Math.max(0, nearD - nearHalf - 1.5); // steepens: only right by the river
                levees[pieceIndex] = nearS + 1 - 0.3 * e - 0.05 * e * e;
            }
            if (shape < shape1) {
                shape2 = shape1;
                shape1 = shape;
                shape1Of = pieceIndex;
            } else if (shape < shape2) {
                shape2 = shape;
            }
        }
        double bankTo = Double.NEGATIVE_INFINITY;
        for (int i = 0; i <= pieceIndex; i++) {
            double cap = i == shape1Of ? shape2 : shape1;
            bankTo = Math.max(bankTo, Math.min(levees[i], cap));
        }
        if (!Double.isNaN(channel)) {
            // The channel keeps its own shape: deeper ground is filled up to the bed, so a river
            // on its deposits is not a deep trench. Inside a lake it only digs.
            ground = lake ? Math.min(ground, bed) : bed;
            if (!lake) surface = channel;
        } else if (!lake && ground < bankTo) {
            ground = bankTo;
        }
        // Fills, banks and levees fade out towards the sea, which is not shaped here.
        double maxRaise = Math.max(0, (h - detail - (EngineSettings.SEA_LEVEL - 1)) * 1.5);
        if (ground > h + maxRaise) ground = h + maxRaise;
        out.ground = ground;
        out.surface = surface;
        out.riverWidth = riverW;
        out.lake = lake;
    }

    private static final ThreadLocal<double[]> LEVEES = ThreadLocal.withInitial(() -> new double[64]);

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
                long n = id(i, j);
                if (ocean(n)) continue;
                double a = acc(n);
                if (a < RIVER_MIN_ACC) continue;
                Tile t = tile(n);
                int k = idx(n);
                Piece p = (Piece) PIECES.getAcquire(t.piece, k);
                if (p == null) {
                    p = piece(n, a);
                    if (p == null) p = NO_PIECE;
                    PIECES.setRelease(t.piece, k, p);
                }
                if (p != NO_PIECE) v.visit(p);
            }
        }
    }

    private static final Piece NO_PIECE = new Piece();

    interface RiverVisitor {
        void visit(Piece p);
    }
}
