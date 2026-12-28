package dev.tellus.engine;

import static dev.tellus.engine.RiverNodes.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/** Where the water of every node goes: down to a neighbour, into the sea, or through the basins and lakes in between. */
final class Drainage {
    private final Hydrology hub;
    private final long seed;

    Drainage(Hydrology hub) {
        this.hub = hub;
        this.seed = hub.seed;
    }

    /** Low ground joined to fewer nodes of low ground than this (about 4 square km) is no sea. */
    private static final int SEA_NODES = 256;

    /**
     * Whether a node lies in the sea or a big inland sea. A small hollow below sea level is land:
     * water gathers there, but the rivers run on through it instead of ending in a pond.
     */
    boolean ocean(long n) {
        Tile t = hub.nodes.tile(n);
        int k = idx(n);
        if (t.h[k] >= EngineSettings.SEA_LEVEL) return false;
        byte c = t.sea[k];
        if (c != UNKNOWN) return c == WATER;
        if (hub.nodes.fjord(n)) {
            t.sea[k] = WATER;
            return true;
        }
        // How far low ground goes from here. (The same answer for all of it, whoever asks first.)
        ArrayList<Long> seen = new ArrayList<>();
        HashSet<Long> known = new HashSet<>();
        seen.add(n);
        known.add(n);
        boolean sea = false;
        for (int q = 0; q < seen.size() && !sea; q++) {
            for (int d = 0; d < 8 && !sea; d++) {
                long m = step(seen.get(q), d);
                if (hub.nodes.h(m) >= EngineSettings.SEA_LEVEL || !known.add(m)) continue;
                seen.add(m);
                sea = seen.size() >= SEA_NODES || hub.nodes.tile(m).sea[idx(m)] == WATER || hub.nodes.fjord(m);
            }
        }
        c = sea ? WATER : NOTHING;
        for (long m : seen) hub.nodes.tile(m).sea[idx(m)] = c;
        return sea;
    }

    /** Steepest-descent neighbour index 0..7, DIR_PIT or DIR_OCEAN. */
    private byte dir(long n) {
        Tile t = hub.nodes.tile(n);
        int k = idx(n);
        byte d = t.dir[k];
        if (d != DIR_UNKNOWN) return d;
        double h0 = t.h[k];
        if (ocean(n)) {
            d = DIR_OCEAN;
        } else {
            int i = ni(n), j = nj(n);
            d = DIR_PIT;
            double best = 0, x0 = hub.nodes.nodeX(i, j), z0 = hub.nodes.nodeZ(i, j);
            for (int q = 0; q < 8; q++) {
                long m = id(i + DI[q], j + DJ[q]);
                double drop = h0 - hub.nodes.h(m);
                if (drop <= 0) continue;
                double dx = hub.nodes.nodeX(m) - x0, dz = hub.nodes.nodeZ(m) - z0;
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

    static long step(long n, int d) {
        return id(ni(n) + DI[d], nj(n) + DJ[d]);
    }

    /** The pit (or SINK_OCEAN) at the end of this node's steepest-descent path. */
    long sinkOf(long n) {
        List<Long> path = null;
        long cur = n;
        long result;
        while (true) {
            Tile t = hub.nodes.tile(cur);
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
            for (long p : path) hub.nodes.tile(p).sink[idx(p)] = result;
        }
        return result;
    }

    /** Strict total order of pits: lower first, ties by id. The ocean comes before all. */
    private boolean before(long a, long b) {
        if (a == SINK_OCEAN) return b != SINK_OCEAN;
        if (b == SINK_OCEAN) return false;
        double ha = hub.nodes.h(a), hb = hub.nodes.h(b);
        return ha < hb || (ha == hb && a < b);
    }

    Lake lake(long pit) {
        Tile t = hub.nodes.tile(pit);
        int k = idx(pit);
        Lake l = t.lake[k];
        if (l == null) {
            l = fill(pit);
            t.lake[k] = l;
        }
        return l;
    }

    private Basin basin(long pit) {
        Tile t = hub.nodes.tile(pit);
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
        double level = hub.nodes.h(pit);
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
                    queue.add(new Entry(hub.nodes.h(m), m));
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
        for (long m : popped) if (hub.nodes.h(m) < level) area++;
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
        double bottom = hub.nodes.h(pit), arid = (1 - MathUtil.smoothstep(0.26, 0.42, hub.nodes.rain(pit))) * MathUtil.smoothstep(11, 15, hub.nodes.wise(pit).heat[idx(pit)]);
        // Only wide basins gather enough water to have a lake at all.
        if (arid <= 0 || inside.size() < 30 || rim - bottom < 8 || hub.nodes.desert(pit)) return null;
        long hash = Hash.mix(pit ^ seed ^ 0xD5EAL);
        if (Hash.unit(hash) >= arid * MathUtil.lerp(MathUtil.smoothstep(30, 300, inside.size()), 0.35, 0.7)) return null;
        // The more rain, the bigger the part of the basin that is under water.
        double[] heights = new double[inside.size()];
        for (int k = 0; k < heights.length; k++) heights[k] = hub.nodes.h(inside.get(k));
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
        double depth = b.level - hub.nodes.h(pit), maxCut = maxCut(pit);
        double roll = Hash.unit(Hash.mix(pit ^ seed)), ice = hub.nodes.wise(pit).ice[idx(pit)];
        boolean wet;
        if (b.outlet == NONE) {
            wet = depth >= 2;
        } else if (depth > maxCut) {
            // Dry country evaporates its lakes, and inland seas are rare.
            // (Beyond some twelve square kilometres hardly ever, and only in really wet country: one slope that ran out a little further made a sea of a whole lowland.)
            double chance = MathUtil.lerp(ice, 0.3, 0.85) * MathUtil.smoothstep(0.16, 0.4, hub.nodes.moist(pit)) * (b.area > 250 ? 0.4 * (1 - MathUtil.smoothstep(450, 800, b.area) * (1 - 0.3 * MathUtil.smoothstep(0.45, 0.6, hub.nodes.moist(pit)))) : 1);
            wet = roll < chance && !hub.nodes.desert(pit);
        } else {
            wet = b.area >= MathUtil.lerp(ice, 20, 2) && depth >= 4 - ice && roll < MathUtil.lerp(ice, 0.15, 0.5) && !hub.nodes.desert(pit);
        }
        if (wet && b.outlet != NONE && crossed(pit, b)) wet = false;
        double water = b.level;
        if (wet && b.outlet != NONE) {
            // The land itself has to hold the lake. Where its shore has a gap lower than the
            // nodes tell, the water stands at that gap instead of behind a bank built for it. No
            // lake at all when little is left of it, or its river would have to cut too deep.
            water = Math.min(b.level, spill(pit, b));
            if (water - hub.nodes.h(pit) < Math.min(4 - ice, depth) || b.level - water > maxCut) wet = false;
            // The sea comes in through such a gap: no lake of its own.
            if (water < EngineSettings.SEA_LEVEL + 1) wet = false;
        }
        if (wet && b.outlet == NONE && b.area < FLOOD_CAP / 2) water = Math.max(Math.min(b.level, spill(pit, b)), Math.max(hub.nodes.h(pit) + 2, EngineSettings.SEA_LEVEL + 0.2));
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
        long start = id((int) Math.round(hub.nodes.nodeX(pit) / step), (int) Math.round(hub.nodes.nodeZ(pit) / step));
        double level = Math.min(b.level, hub.nodes.low(ni(start) * (double) step, nj(start) * (double) step, c));
        queue.add(new Cell(level, start));
        seen.add(start);
        while (!queue.isEmpty() && seen.size() < 60_000) {
            Cell e = queue.poll();
            if (e.h >= b.level) return b.level;
            level = Math.max(level, e.h);
            long n = hub.nearestNode(ni(e.id) * (double) step, nj(e.id) * (double) step);
            if (e.h < level && hub.nodes.h(n) < level && n != pit && !contains(pit, b, n)) return level;
            for (int d = 0; d < 8; d += 2) {
                long m = step(e.id, d);
                if (seen.add(m)) queue.add(new Cell(hub.nodes.low(ni(m) * (double) step, nj(m) * (double) step, c), m));
            }
        }
        return b.level;
    }

    /** Level of the lake in a wet basin. */
    double water(long pit) {
        return decided(pit).water;
    }

    private double maxCut(long n) {
        return hub.nodes.wise(n).maxCut[idx(n)];
    }

    /** What stands in a pit's basin: water, sediment, or a river that cuts through its rim. */
    private Lake fill(long pit) {
        Basin b = decided(pit);
        boolean wet = b.wet == 2;
        double depth = b.level - hub.nodes.h(pit), sediment = Double.NaN, base = Double.NEGATIVE_INFINITY, water = b.water;
        if (wet) {
            // (Where its shore has a low gap, but a lake further down its river stands higher than that gap, the water backs up to that lake's level.)
            if (b.outlet != NONE) water = Math.max(water, Math.min(b.level, Math.max(base(b.outlet), onWayOut(pit, b)) + 0.02));
            base = Math.floor(water) - 0.01;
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
            base = Math.max(base, onWayOut(pit, b));
        }
        // A river cannot cut its way to a lake deeper than that lake's water: the basin above it
        // fills up with sediment to the lake's level. (Otherwise the river would cross the lake in
        // a ditch below its surface.)
        if (!wet && base > hub.nodes.h(pit) - 2) sediment = Double.isNaN(sediment) ? base + 2 : Math.max(sediment, base + 2);
        // Since the basin filled up the water has worn its way out deeper, the more the higher the basin lies over the
        // sea: the rivers have cut into the old level floor.
        if (!Double.isNaN(sediment)) {
            double since = 8 * MathUtil.smoothstep(4, 20, sediment - EngineSettings.SEA_LEVEL) * MathUtil.smoothstep(0.1, 0.75, Hash.unit(Hash.mix(pit ^ seed ^ 0x51F7L)));
            sediment += Math.max(0, Math.min(since, b.level - 1.5 - sediment));
        }
        double rough = wet ? Math.max(MathUtil.smoothstep(0.25, 0.7, hub.nodes.steep(pit)), MathUtil.smoothstep(10, 30, depth)) : 0;
        return new Lake(pit, b.level, wet ? water : b.level, b.outlet, b.path, b.area, depth, wet, sediment, base, rough);
    }

    /** Level of the highest lake that the river of a pit's basin passes before it is out of that basin, with what backs up those lakes themselves. */
    private double onWayOut(long pit, Basin b) {
        double base = Double.NEGATIVE_INFINITY;
        List<Long> pits = new ArrayList<>(4);
        List<Double> caps = new ArrayList<>(4);
        pits.add(pit);
        caps.add(Double.POSITIVE_INFINITY);
        // (Each lake once: they lie within each other, and going through them again and again took minutes.)
        for (int q = 0; q < pits.size() && q < 32; q++) {
            long from = pits.get(q);
            double cap = caps.get(q);
            for (long m : q == 0 ? b.path : basin(from).path) {
                double need = hub.nodes.h(m);
                long p = sinkOf(m);
                for (int guard = 0; guard < 32 && p != from && p != SINK_OCEAN; guard++) {
                    Basin in = basin(p);
                    if (in.level >= need && !pits.contains(p) && wet(p)) {
                        base = Math.max(base, Math.min(cap, Math.floor(water(p)) - 0.01));
                        if (in.outlet != NONE) {
                            pits.add(p);
                            caps.add(Math.min(cap, Math.floor(in.level) - 0.01));
                        }
                    }
                    need = Math.max(need, in.level);
                    if (in.outlet == NONE) break;
                    p = sinkOf(in.outlet);
                }
            }
        }
        return base;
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
        double need = hub.nodes.h(m);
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
        double need = hub.nodes.h(n);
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
        Tile t = hub.nodes.tile(n);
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
        Tile t = hub.nodes.tile(n);
        int k = idx(n);
        Lake c = t.wetAt[k];
        if (c != null) return c == NO_LAKE ? null : c;
        Lake found = NO_LAKE;
        if (!ocean(n)) {
            // A lake inside a basin that filled with sediment is buried under the floor.
            double hn = Math.max(hub.nodes.h(n), sediment(n) + 1);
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
        Tile t = hub.nodes.tile(n);
        int k = idx(n);
        float c = t.sedAt[k];
        if (!Float.isNaN(c)) return c;
        double best = Double.NEGATIVE_INFINITY;
        if (!ocean(n)) {
            double hn = hub.nodes.h(n);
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
        Tile t = hub.nodes.tile(n);
        int k = idx(n);
        byte p = t.pan[k];
        if (p == UNKNOWN) {
            p = NOTHING;
            double floor = sediment(n);
            if (floor > Double.NEGATIVE_INFINITY && hub.nodes.desert(n)) {
                for (Lake l : chain(n)) {
                    // (Only the lowest part of the basin, where the last water stood.)
                    if ((float) l.sediment == (float) floor && l.area >= 12 && hub.nodes.desert(l.pit) && Hash.unit(Hash.mix(l.pit ^ seed ^ 0x5A17L)) < 0.3
                            && Math.hypot(hub.nodes.nodeX(n) - hub.nodes.nodeX(l.pit), hub.nodes.nodeZ(n) - hub.nodes.nodeZ(l.pit)) < 430) p = WATER;
                }
            }
            t.pan[k] = p; // the same value whoever computes it
        }
        return p == WATER;
    }

    /** The river at a node cannot lie lower than a lake it runs into further down. Cached. */
    double lakeBelow(long n) {
        List<Long> path = null;
        long cur = n;
        double v = Double.NEGATIVE_INFINITY;
        while (cur != NONE && !ocean(cur)) {
            float c = hub.nodes.tile(cur).lakeBelow[idx(cur)];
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
                hub.nodes.tile(m).lakeBelow[idx(m)] = (float) v;
                v = (float) v;
            }
        }
        return v;
    }

    /** Node height with sediment filled in: what the rivers actually flow on. */
    double ground(long n) {
        return Math.max(hub.nodes.h(n), sediment(n));
    }
}
