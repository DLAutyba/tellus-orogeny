package dev.tellus.engine;

/**
 * The heart of Tellus: given a seed, settings and a column (x, z), says how high the ground is and
 * why. Pure Java with no Minecraft classes, so the game and the preview tool run the same code.
 *
 * <p>Thread safety: all fields are immutable. Per-call scratch lives in a {@link Column} owned by
 * the caller, so many threads can sample one engine at once (C2ME).
 */
public final class TerrainEngine {
    /** Bump when the shape of generated terrain changes, so old worlds can be detected. */
    public static final int ALGORITHM_VERSION = 14;

    /** Everything known about one column. Reuse one instance per thread. */
    public static final class Column {
        /** Ground height: Y of the top solid block. */
        public double height;
        /** Y of the top water block (sea, river or lake), or below the ground when dry. */
        public int waterTop;
        /** Ground height before rivers and lakes shaped it. */
        public double baseHeight;
        /** Width of the river this column is in, 0 outside rivers. */
        public double riverWidth;
        /** True when the water here is a lake. */
        public boolean lake;
        /** True when a river delta built this ground. */
        public boolean delta;
        /** A river channel out in the sea past the coast (made of sea floor, in a sea biome). */
        public boolean offshore;
        /** Low ground beside a river that its water stands on: a marsh, not the channel. */
        public boolean flood;
        /** The bed of a gully or seasonal stream, without water. */
        public boolean dryBed;
        /** The strip of dry ground along a mountain lake: pebbles and rock. */
        public boolean shore;
        /** The fine-detail part of the height (bumps of a few blocks). */
        public double detail;
        /**
         * Hills that stand on the ground given by {@link #sampleBase}, in blocks (never negative).
         * Rivers and lakes are laid out without them; {@link #sample} adds them where no water is
         * near, so hills rise from the valleys instead of being cut in half by them.
         */
        public double hills;
        /** Highest hills of this area, in blocks: how rough the land is around here. */
        public double hillSize;
        /** Temperature here at sea level, in degrees; see {@link Climate#at} for the ground's height. */
        public double temperature;
        /** 0 desert .. 1 rain forest. */
        public double humidity;
        /** How mountainous the ground is, 0..1: young ranges at plate edges and old worn ones. */
        public double rugged;
        /** Continentalness, -1 deep ocean .. 1 deep inland. */
        public double continent;
        public double uplift;
        public double plateau;
        public double rift;
        public long plateId;
        public double boundaryDistance;
        public double convergence;
        final Plates.Sample plates = new Plates.Sample();
        // River pieces near the last sampled 64-block cell; columns are sampled in runs.
        final Hydrology.Water water = new Hydrology.Water();
        Hydrology riverOwner;
        long riverCell = Long.MIN_VALUE;
        java.util.List<Hydrology.Piece> rivers;
        /** Lake nodes near that cell: x, z of each. */
        double[] lakes;
    }

    private static final int RIVER_CELL = 64;

    /** How far uplands inside a continent stand above its lowlands, in blocks. */
    private static final double UPLAND = 54;

    // Lowest land by continentalness: abyss, slope, shelf, coast, lowland. What rises above the
    // lowland inside a continent is up to the regions; see sampleBase.
    private static final double[] CONT_X = {-1.0, -0.55, -0.25, -0.08, 0.0, 0.12, 0.4, 0.8, 1.0};
    private static final double[] CONT_Y = {-40, -20, 30, 52, 63, 67, 71, 75, 78};

    private final EngineSettings s;
    private final Plates plates;
    private final Noise coast;
    private final Noise mountains;
    private final Noise hills;
    private final Noise plateaus;
    private final Noise detail;
    private final Noise warp;
    private final Noise shore;
    private final Noise relief;
    private final Noise regions;

    // Highest hills of an area by its character: calm plains, rolling land, high hills.
    private static final double[] HILL_X = {0, 0.44, 0.58, 0.71, 0.87, 1};
    private static final double[] HILL_Y = {3, 7, 20, 50, 90, 124};

    public TerrainEngine(long seed, EngineSettings settings) {
        this.s = settings;
        this.plates = new Plates(seed, settings);
        this.coast = new Noise(Hash.derive(seed, 10));
        this.mountains = new Noise(Hash.derive(seed, 11));
        this.hills = new Noise(Hash.derive(seed, 12));
        this.plateaus = new Noise(Hash.derive(seed, 13));
        this.detail = new Noise(Hash.derive(seed, 14));
        this.warp = new Noise(Hash.derive(seed, 15));
        this.shore = new Noise(Hash.derive(seed, 16));
        this.relief = new Noise(Hash.derive(seed, 17));
        this.regions = new Noise(Hash.derive(seed, 18));
        this.climate = new Climate(seed, this);
        this.hydrology = new Hydrology(seed, this);
    }

    private final Climate climate;

    Climate climate() {
        return climate;
    }

    /** The biome ({@link Biomes} number) of a column just sampled into {@code c}; fills in its climate. */
    public int biome(int x, int z, Column c) {
        climate.sample(x, z, c);
        return Biomes.pick(climate, c, x, z);
    }

    /** Temperature at the ground of a column whose climate is filled in. */
    public static double temperatureAt(Column c) {
        return Climate.at(c.temperature, c.height);
    }

    /** The land with its hills but without rivers and lakes: fast, for maps. */
    public void sampleMap(int x, int z, Column out) {
        sampleBase(x, z, out);
        out.height += out.hills;
        out.baseHeight = out.height;
        out.riverWidth = 0;
        out.lake = false;
        out.delta = false;
        out.offshore = false;
        out.flood = false;
        out.dryBed = false;
        out.shore = false;
        out.waterTop = EngineSettings.SEA_LEVEL - 1;
    }

    private final Hydrology hydrology;

    Hydrology hydrology() {
        return hydrology;
    }

    /** Fills {@code out} for the column at (x, z), with rivers and lakes. */
    public void sample(int x, int z, Column out) {
        sampleBase(x, z, out);
        out.baseHeight = out.height + out.hills;
        out.riverWidth = 0;
        out.lake = false;
        out.delta = false;
        out.offshore = false;
        out.flood = false;
        out.dryBed = false;
        out.shore = false;
        int sea = EngineSettings.SEA_LEVEL;
        // Deep sea needs no rivers; shallow sea may hold a river mouth or a delta.
        if (out.height < sea - 32) {
            out.waterTop = sea - 1;
            return;
        }
        long cell = ((long) Math.floorDiv(x, RIVER_CELL) << 32) | (Math.floorDiv(z, RIVER_CELL) & 0xffffffffL);
        if (out.riverOwner != hydrology || out.riverCell != cell) {
            int cx = Math.floorDiv(x, RIVER_CELL) * RIVER_CELL, cz = Math.floorDiv(z, RIVER_CELL) * RIVER_CELL;
            out.rivers = hydrology.collect(cx, cz, cx + RIVER_CELL - 1, cz + RIVER_CELL - 1);
            out.lakes = hydrology.lakesNear(cx, cz, cx + RIVER_CELL - 1, cz + RIVER_CELL - 1);
            out.riverOwner = hydrology;
            out.riverCell = cell;
        }
        Hydrology.Water w = out.water;
        hydrology.apply(x, z, out.height, out.detail, out.rivers, w);
        double ground = w.ground;
        if (out.hills > 0 && !w.lake && Double.isNaN(w.surface)) {
            ground += out.hills * hydrology.hillRoom(x, z, out.hillSize, w, out.lakes);
            ground = MathUtil.softCap(ground, 600, EngineSettings.MAX_Y - 12);
        }
        out.height = Math.max(ground, EngineSettings.MIN_Y + 8);
        out.riverWidth = w.riverWidth;
        out.lake = w.lake;
        out.delta = w.delta;
        out.offshore = w.offshore;
        out.flood = w.flood;
        out.dryBed = w.dryBed;
        out.shore = w.shore;
        int top = Integer.MIN_VALUE;
        if (!Double.isNaN(w.surface)) top = (int) Math.floor(w.surface);
        if (out.height < sea - 1) top = Math.max(top, sea - 1);
        out.waterTop = top;
    }

    public EngineSettings settings() {
        return s;
    }

    /** Receives river segments for maps. */
    public interface RiverSink {
        void segment(double ax, double az, double bx, double bz, double width, boolean dry);
    }

    /** Every river segment near the block box, for maps and tools. */
    public void forEachRiver(int x0, int z0, int x1, int z1, RiverSink sink) {
        hydrology.forEachRiver(x0, z0, x1, z1, p -> {
            for (int k = 0; k < p.segs; k++) {
                sink.segment(p.x[k], p.z[k], p.x[k + 1], p.z[k + 1], (p.w[k] + p.w[k + 1]) * 0.5, p.dry);
            }
        });
    }

    /** Receives waterfalls for maps: position, total height, tiers and river width. */
    public interface FallSink {
        void fall(double x, double z, double height, int tiers, double width);
    }

    /** Every waterfall in the block box, for maps and tools. */
    public void forEachFall(int x0, int z0, int x1, int z1, FallSink sink) {
        hydrology.forEachFall(x0, z0, x1, z1, sink::fall);
    }

    /** Lake surface over (x, z) at map resolution, or NaN. */
    public double lakeLevel(double x, double z) {
        Hydrology.Lake l = hydrology.wetLakeAt(hydrology.nearestNode(x, z));
        return l == null ? Double.NaN : l.water;
    }

    /** Terrain before water: plates, mountains, hills, plateaus. Fast, for maps. */
    public void sampleBase(int x, int z, Column out) {
        sampleBase(x, z, out, true);
    }

    /** The height alone, without hills and fine detail: what hydrology asks for at very many places. */
    double bare(int x, int z, Column out) {
        sampleBase(x, z, out, false);
        return out.height;
    }

    private void sampleBase(int x, int z, Column out, boolean all) {
        Plates.Sample ps = out.plates;
        plates.sample(x, z, ps);

        // Coastline noise: bends coasts, makes bays, inland seas and offshore islands.
        double c = ps.continent + s.coastNoise() * coast.fbm(x, z, 1.0 / 5200, 5);
        double base = c < 0 && c > -0.25 ? shoreFloor(x, z, c) : MathUtil.curve(c, CONT_X, CONT_Y);
        double land = MathUtil.smoothstep(-0.04, 0.2, c);

        // Regions, thousands of blocks wide: great lowlands, plains, uplands. Along the inner foot
        // of a mountain belt the land is pressed down (Po, Ganges); most coasts have a coastal
        // plain, on some the high ground comes close to the sea.
        double steepCoast = MathUtil.smoothstep(-0.05, 0.3, relief.fbm(x + 17_000, z + 17_000, 1.0 / 3400, 2));
        double coastal = MathUtil.smoothstep(MathUtil.lerp(steepCoast, 0.16, 0.04), MathUtil.lerp(steepCoast, 0.97, 0.45), c);
        double foreland = ps.foreland * MathUtil.smoothstep(0.1, 0.5, c);
        double high = MathUtil.smoothstep(-0.2, 0.5, regions.fbm(x, z, 1.0 / 11_500, 3)) * coastal * (1 - 0.9 * foreland);
        // Broad valleys: they join each other, run through mountains and uplands and open into the
        // lowlands, so the big rivers have somewhere to go.
        double vn = Math.abs(regions.fbm(x + 50_000, z - 20_000, 1.0 / 7400, 3));
        double valley = 1 - MathUtil.smoothstep(0.02, 0.13, vn);
        base += UPLAND * high * (1 - 0.7 * valley);

        // Medium warp gives mountains and hills twisting, non-grid shapes.
        double mx = x + 260 * warp.fbm(x, z, 1.0 / 1400, 3);
        double mz = z + 260 * warp.fbm(x + 9000, z - 5000, 1.0 / 1400, 3);

        // Mountains: plate uplift shaped by ridged noise. Uplift sets where, ridges set how.
        double up = MathUtil.smoothstep(0, 1, ps.uplift);
        double ridge = mountains.ridged(mx, mz, 1.0 / 1800, 6);
        double peak = 1 - (1 - ridge) * Math.sqrt(1 - ridge);
        double mountainH = s.mountainHeight() * up * (0.2 + 0.8 * peak) * (0.35 + 0.65 * land) * (1 - 0.7 * valley);

        // Old mountains, long worn down (Urals, Appalachians): long winding belts inside the
        // continents, lower and with rounder ridges than the young ranges at the plate edges.
        double inland = MathUtil.smoothstep(0.06, 0.4, c);
        double line = relief.fbm(x + 40_000, z - 40_000, 1.0 / 15_000, 3);
        double old = Math.abs(line) >= 0.24 ? 0 : MathUtil.smoothstep(-0.12, 0.2, regions.fbm(x - 70_000, z, 1.0 / 10_000, 2))
                * inland * (1 - up) * (1 - 0.8 * foreland);
        double oldH = 0;
        if (old > 0) {
            // Distance from the axis in blocks, so that a belt is as wide where the noise is steep.
            double lx = (relief.fbm(x + 40_096, z - 40_000, 1.0 / 15_000, 3) - line) / 96;
            double lz = (relief.fbm(x + 40_000, z - 39_904, 1.0 / 15_000, 3) - line) / 96;
            double axis = line / Math.sqrt(lx * lx + lz * lz + 2.5e-9);
            // A belt narrows and sinks towards its ends.
            double half = MathUtil.lerp(0.5 + 0.8 * relief.fbm(x - 15_000, z + 52_000, 1.0 / 5200, 2), 1400, 2600) * (0.35 + 0.65 * old);
            old *= (1 - MathUtil.smoothstep(0.05, 1, Math.abs(axis) / half)) * (1 - MathUtil.smoothstep(0.16, 0.24, Math.abs(line)));
            if (old > 0) oldH = 0.62 * s.mountainHeight() * old * oldRidges(x, z, mx, mz, axis) * (1 - 0.7 * valley);
        }
        // Where a belt is broad, its middle is a high plain between the outer ranges.
        double tableland = MathUtil.smoothstep(0.25, 0.6, ps.beltCore) * land * (1 - 0.8 * valley);
        double rugged = Math.max(up * (1 - 0.8 * tableland), 0.7 * old);
        // Those outer ranges stand higher than the plain between them.
        mountainH *= 1 + 0.45 * MathUtil.smoothstep(0.02, 0.25, ps.beltCore) * (1 - tableland);

        // Titans: rare giant peaks inside the strongest continent collisions.
        double titanMask = ps.titanZone * MathUtil.smoothstep(0.35, 0.75, mountains.fbm(x, z, 1.0 / 6000, 2));
        double titanH = s.titanHeight() * titanMask * ridge * ridge;

        // The land between is not level either: broad swells and hollows, a few thousand blocks wide.
        double swell = 5 + 10 * high;
        swell *= MathUtil.smoothstep(0.1, 0.6, c) * (1 - rugged) * relief.fbm(x - 8000, z + 8000, 1.0 / 2700, 2);

        // Rifts: long valleys where plates pull apart; under the sea they become ridges.
        double riftH = ps.rift * MathUtil.lerp(land, 25, -45);

        double h = base + mountainH + titanH + oldH + swell + riftH;
        if (tableland > 0) {
            double top = base + 0.36 * s.mountainHeight() + 14 * relief.fbm(x - 8000, z + 8000, 1.0 / 2700, 2);
            h = MathUtil.lerp(tableland, h, top + 0.12 * (mountainH + titanH));
        }

        // Plateaus: raised flat tables with steep edges, away from mountain cores.
        // Rarer and larger than plain noise blobs; edges vary from sheer cliffs to gentle slopes.
        double pn = plateaus.fbm(mx, mz, 1.0 / 8200, 4) + 0.14 * (high - 0.4) - 0.18 * foreland;
        // Edges are cut into spurs and side valleys, like real escarpments.
        if (pn > 0.12 && pn < 0.6) pn += 0.05 * MathUtil.smoothstep(0.12, 0.2, pn) * (1 - MathUtil.smoothstep(0.5, 0.6, pn)) * plateaus.fbm(mx - 900, mz + 400, 1.0 / 520, 3);
        double edgeSoftness = MathUtil.lerp(0.5 + 0.5 * plateaus.fbm(x, z, 1.0 / 3000, 2), 0.025, 0.14);
        double plateau = MathUtil.smoothstep(0.24, 0.24 + edgeSoftness, pn) * land * (1 - up) * (1 - 0.8 * valley);
        if (plateau > 0) {
            // Two levels of tables, like Orogeny: a second step rises on the biggest plateaus.
            double step2 = MathUtil.smoothstep(0.42, 0.42 + edgeSoftness, pn);
            double top = base + s.plateauHeight() * (0.6 + 0.5 * plateaus.fbm(x, z, 1.0 / 9000, 2) + 0.55 * step2)
                    + 6 * plateaus.fbm(x, z, 1.0 / 250, 3);
            h = MathUtil.lerp(plateau, h, Math.max(h, top));
        }

        // Fine detail so nothing is perfectly smooth; less on beaches and seabeds, least on
        // shallow flats (no speckle of tiny islands).
        double fine = !all ? 0 : (2.5 + 5 * up) * detail.fbm(x, z, 1.0 / 90, 3) * (0.3 + 0.7 * land);
        fine *= 0.3 + 0.7 * MathUtil.smoothstep(0, 5, Math.abs(h - EngineSettings.SEA_LEVEL + 0.5));
        h += fine;
        out.detail = fine;

        h = MathUtil.softCap(h, 560, EngineSettings.MAX_Y - 12);
        h = Math.max(h, EngineSettings.MIN_Y + 8);
        if (!all) {
            out.height = h;
            return;
        }

        // Hills. Every area has its own character, from calm plains through rolling land to high
        // hills; near and on mountains they are foothills and spurs.
        // Lowlands are calm, uplands are rougher.
        double rough = 0.5 + 0.5 * relief.fbm(x, z, 1.0 / 7000, 3) / 0.62 + 0.4 * (high - 0.5) - 0.3 * foreland;
        double foot = MathUtil.smoothstep(0.03, 0.5, ps.uplift);
        double size = s.hillHeight() / 60 * Math.max(MathUtil.curve(rough, HILL_X, HILL_Y), Math.max(70 * foot, 62 * old));
        size *= (1 - 0.7 * valley) * (1 - 0.6 * tableland);
        // On some coasts the hills come right down to the sea and end in slopes and cliffs, on
        // others the land rises slowly.
        size *= MathUtil.smoothstep(0.004, MathUtil.lerp(steepCoast, 0.24, 0.06), c) * (1 - 0.7 * plateau);
        // None on the floors of rifts, which may lie under the sea.
        double noRift = 1 - MathUtil.smoothstep(0, 0.5, ps.rift * land);
        size *= noRift;
        if (size > 0.5) {
            // A second, finer warp makes the valleys wind; tops differ in height from hill to hill.
            double hx = mx + 46 * warp.fbm(x - 3000, z + 7000, 1.0 / 310, 2);
            double hz = mz + 46 * warp.fbm(x + 5000, z + 1000, 1.0 / 310, 2);
            double tops = 0.78 + 0.34 * relief.fbm(x + 3000, z - 9000, 1.0 / 1300, 2);
            // Low hills are also smaller and closer together, or they would read as flat ground.
            double large = MathUtil.smoothstep(26, 64, size);
            double shape = large > 0 ? hills.dissected(hx, hz, 1.0 / 980, 4) : 0;
            if (large < 1) shape = MathUtil.lerp(large, hills.dissected(hx + 7000, hz, 1.0 / 460, 3), shape);
            out.hills = size * tops * shape;
        } else {
            out.hills = 0;
        }
        // Rock ridges and gullies on the flanks of the mountains, sharp on the young ranges.
        double crag = s.mountainHeight() / 390 * Math.max(up * MathUtil.smoothstep(0.02, 0.35, ridge), 0.55 * old) * land * noRift
                * (1 - 0.75 * valley) * (1 - 0.9 * tableland);
        if (crag > 0.02) {
            double gx = x + 0.5 * (mx - x) + 30 * warp.fbm(x + 700, z - 300, 1.0 / 220, 2);
            double gz = z + 0.5 * (mz - z) + 30 * warp.fbm(x - 900, z + 400, 1.0 / 220, 2);
            out.hills += 88 * crag * mountains.ridged(gx + 5000, gz - 9000, 1.0 / 430, 4);
        }
        out.hillSize = size + 40 * crag;
        out.rugged = rugged;

        out.height = h;
        out.continent = c;
        out.uplift = ps.uplift;
        out.plateau = Math.max(plateau, tableland);
        out.rift = ps.rift;
        out.plateId = ps.plateId;
        out.boundaryDistance = ps.boundaryDistance;
        out.convergence = ps.convergence;
    }

    /**
     * Ridges of old mountains, 0..1, as the Urals show them from above: several long ridges side by
     * side along the belt with valleys between them. Each rises and dies out on its own, winds a
     * little, and has saddles.
     */
    private double oldRidges(int x, int z, double mx, double mz, double axis) {
        double q = axis / 960 + 0.55 * mountains.fbm(x - 21_000, z + 13_000, 1.0 / 2900, 2) + 0.35 * mountains.fbm(mx + 8000, mz, 1.0 / 900, 2);
        // Spurs and side valleys: the flanks run out and draw back every few hundred blocks.
        double flank = 1 - 2 * Math.abs(q - Math.floor(q + 0.5));
        q += 0.8 * flank * (1 - flank) * mountains.fbm(mx + 3000, mz - 6000, 1.0 / 420, 2);
        double k = Math.floor(q + 0.5), crest = 1 - 2 * Math.abs(q - k);
        double grow = MathUtil.smoothstep(-0.45, 0.3, mountains.fbm(x + 7919 * k, z - 3571 * k, 1.0 / 3300, 2));
        double saddle = 0.72 + 0.28 * mountains.ridged(mx - 5000, mz + 5000, 1.0 / 1100, 3);
        // Long gentle foot, steeper towards a narrow crest.
        return 0.14 + 0.86 * crest * (0.45 + 0.55 * crest) * (0.15 + 0.85 * grow) * saddle;
    }

    /**
     * The sea floor from the shoreline (continentalness 0) out to the shelf (-0.25). Coasts differ
     * along their length: wide shallow flats with sandbars, an even slope, or a quick drop into
     * deep water; further out the floor has low banks and hollows.
     */
    private double shoreFloor(int x, int z, double c) {
        int sea = EngineSettings.SEA_LEVEL;
        double t = -c / 0.25; // 0 at the shoreline, 1 at the shelf
        double t0 = 0.05;
        // Land down to the waterline: 63 at the coast, 62 (the water surface) a little out.
        if (t <= t0) return sea - t / t0;
        double u = (t - t0) / (1 - t0);
        double drop = shoreDrop(x, z);
        double p = shoreShape(x, z);
        double f = MathUtil.lerp(drop, Math.pow(u, p), 1 - Math.pow(1 - u, 2.5));
        double y0 = sea - 1 - 32 * f;
        // Sandbars parallel to the shore on the flat coasts, broken into pieces.
        double flats = MathUtil.smoothstep(1.6, 2.3, p) * (1 - drop);
        double extra = 0;
        if (flats > 0) {
            double ub = 0.05 + 0.1 * (0.5 + 0.5 * shore.fbm(x - 400, z + 900, 1.0 / 1500, 1));
            double g = (u - ub) / 0.025;
            double pieces = MathUtil.smoothstep(0.42, 0.68, 0.5 + 0.5 * shore.fbm(x + 300, z + 200, 1.0 / 450, 2));
            extra += 1.8 * flats * pieces * Math.exp(-g * g);
        }
        // Low banks and hollows further out.
        extra += 2.5 * shore.fbm(x - 5000, z + 2500, 1.0 / 700, 3) * MathUtil.smoothstep(0.1, 0.45, u);
        extra *= MathUtil.smoothstep(0.01, 0.06, u);
        // Never up into the air: the shallowest floor stays under the water.
        return Math.min(y0 + extra, Math.max(y0, sea - 1.4));
    }

    /** How quickly the coast here drops into deep water: 0 gently, 1 at once. */
    double shoreDrop(double x, double z) {
        return MathUtil.smoothstep(0.62, 0.85, 0.5 + 0.5 * shore.fbm(x, z, 1.0 / 2600, 2));
    }

    /** Exponent of the shallow-water profile: high values are wide flats. */
    private double shoreShape(double x, double z) {
        return MathUtil.lerp(0.5 + 0.5 * shore.fbm(x + 7100, z - 3300, 1.0 / 1900, 2), 0.9, 2.7);
    }

    /** How much of the coast here is wide sandy flats (0..1). */
    double shoreFlats(double x, double z) {
        return MathUtil.smoothstep(1.6, 2.3, shoreShape(x, z)) * (1 - shoreDrop(x, z));
    }

    /** Ground Y of the top solid block at (x, z). */
    public int groundY(int x, int z, Column scratch) {
        sample(x, z, scratch);
        return (int) Math.floor(scratch.height);
    }
}
