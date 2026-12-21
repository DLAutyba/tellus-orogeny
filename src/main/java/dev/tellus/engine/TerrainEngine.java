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
    public static final int ALGORITHM_VERSION = 2;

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
        /** The fine-detail part of the height (bumps of a few blocks). */
        public double detail;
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
    }

    private static final int RIVER_CELL = 64;

    // Base elevation by continentalness: abyss, slope, shelf, coast, lowland, inland.
    private static final double[] CONT_X = {-1.0, -0.55, -0.25, -0.08, 0.0, 0.12, 0.4, 0.8, 1.0};
    private static final double[] CONT_Y = {-40, -20, 30, 52, 63, 68, 78, 92, 100};

    private final EngineSettings s;
    private final Plates plates;
    private final Noise coast;
    private final Noise mountains;
    private final Noise hills;
    private final Noise plateaus;
    private final Noise detail;
    private final Noise warp;

    public TerrainEngine(long seed, EngineSettings settings) {
        this.s = settings;
        this.plates = new Plates(seed, settings);
        this.coast = new Noise(Hash.derive(seed, 10));
        this.mountains = new Noise(Hash.derive(seed, 11));
        this.hills = new Noise(Hash.derive(seed, 12));
        this.plateaus = new Noise(Hash.derive(seed, 13));
        this.detail = new Noise(Hash.derive(seed, 14));
        this.warp = new Noise(Hash.derive(seed, 15));
        this.hydrology = new Hydrology(seed, this);
    }

    private final Hydrology hydrology;

    Hydrology hydrology() {
        return hydrology;
    }

    /** Fills {@code out} for the column at (x, z), with rivers and lakes. */
    public void sample(int x, int z, Column out) {
        sampleBase(x, z, out);
        out.baseHeight = out.height;
        out.riverWidth = 0;
        out.lake = false;
        int sea = EngineSettings.SEA_LEVEL;
        if (out.height < sea - 1) {
            out.waterTop = sea - 1;
            return;
        }
        long cell = ((long) Math.floorDiv(x, RIVER_CELL) << 32) | (Math.floorDiv(z, RIVER_CELL) & 0xffffffffL);
        if (out.riverOwner != hydrology || out.riverCell != cell) {
            int cx = Math.floorDiv(x, RIVER_CELL) * RIVER_CELL, cz = Math.floorDiv(z, RIVER_CELL) * RIVER_CELL;
            out.rivers = hydrology.collect(cx, cz, cx + RIVER_CELL - 1, cz + RIVER_CELL - 1);
            out.riverOwner = hydrology;
            out.riverCell = cell;
        }
        Hydrology.Water w = out.water;
        hydrology.apply(x, z, out.height, out.detail, out.rivers, w);
        out.height = Math.max(w.ground, EngineSettings.MIN_Y + 8);
        out.riverWidth = w.riverWidth;
        out.lake = w.lake;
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
        void segment(double ax, double az, double bx, double bz, double width);
    }

    /** Every river segment near the block box, for maps and tools. */
    public void forEachRiver(int x0, int z0, int x1, int z1, RiverSink sink) {
        hydrology.forEachRiver(x0, z0, x1, z1, p -> {
            for (int k = 0; k < Hydrology.Piece.K; k++) {
                sink.segment(p.x[k], p.z[k], p.x[k + 1], p.z[k + 1], (p.w[k] + p.w[k + 1]) * 0.5);
            }
        });
    }

    /** Lake surface over (x, z) at map resolution, or NaN. */
    public double lakeLevel(double x, double z) {
        Hydrology.Lake l = hydrology.wetLakeAt(hydrology.nearestNode(x, z));
        return l == null ? Double.NaN : l.level;
    }

    /** Terrain before water: plates, mountains, hills, plateaus. Fast, for maps. */
    public void sampleBase(int x, int z, Column out) {
        Plates.Sample ps = out.plates;
        plates.sample(x, z, ps);

        // Coastline noise: bends coasts, makes bays, inland seas and offshore islands.
        double c = ps.continent + s.coastNoise() * coast.fbm(x, z, 1.0 / 5200, 5);
        double base = MathUtil.curve(c, CONT_X, CONT_Y);
        double land = MathUtil.smoothstep(-0.04, 0.2, c);

        // Medium warp gives mountains and hills twisting, non-grid shapes.
        double mx = x + 260 * warp.fbm(x, z, 1.0 / 1400, 3);
        double mz = z + 260 * warp.fbm(x + 9000, z - 5000, 1.0 / 1400, 3);

        // Mountains: plate uplift shaped by ridged noise. Uplift sets where, ridges set how.
        double up = MathUtil.smoothstep(0, 1, ps.uplift);
        double ridge = mountains.ridged(mx, mz, 1.0 / 1500, 6);
        double mountainH = s.mountainHeight() * up * (0.25 + 0.75 * ridge) * (0.35 + 0.65 * land);

        // Titans: rare giant peaks inside the strongest continent collisions.
        double titanMask = ps.titanZone * MathUtil.smoothstep(0.35, 0.75, mountains.fbm(x, z, 1.0 / 6000, 2));
        double titanH = s.titanHeight() * titanMask * ridge * ridge;

        // Hills: rolling ground inside plates, stronger near mountain belts (foothills).
        double hillMask = MathUtil.smoothstep(-0.1, 0.5, hills.fbm(x, z, 1.0 / 4200, 3));
        double foothill = MathUtil.smoothstep(0, 0.5, ps.uplift) * (1 - up * 0.6);
        double hillShape = 0.5 + 0.5 * hills.fbm(mx, mz, 1.0 / 700, 4);
        double hillH = s.hillHeight() * land * Math.max(hillMask, foothill) * hillShape;

        // Rifts: long valleys where plates pull apart; under the sea they become ridges.
        double riftH = ps.rift * MathUtil.lerp(land, 25, -45);

        double h = base + mountainH + titanH + hillH + riftH;

        // Plateaus: raised flat tables with steep edges, away from mountain cores.
        // Rarer and larger than plain noise blobs; edges vary from sheer cliffs to gentle slopes.
        double pn = plateaus.fbm(mx, mz, 1.0 / 5200, 4);
        double edgeSoftness = MathUtil.lerp(0.5 + 0.5 * plateaus.fbm(x, z, 1.0 / 3000, 2), 0.025, 0.14);
        double plateau = MathUtil.smoothstep(0.38, 0.38 + edgeSoftness, pn) * land * (1 - up);
        if (plateau > 0) {
            // Two levels of tables, like Orogeny: a second step rises on the biggest plateaus.
            double step2 = MathUtil.smoothstep(0.55, 0.55 + edgeSoftness, pn);
            double top = base + s.plateauHeight() * (0.6 + 0.5 * plateaus.fbm(x, z, 1.0 / 9000, 2) + 0.55 * step2)
                    + 6 * plateaus.fbm(x, z, 1.0 / 250, 3);
            h = MathUtil.lerp(plateau, h, Math.max(h, top));
        }

        // Fine detail so nothing is perfectly smooth; less on beaches and seabeds.
        double fine = (2.5 + 5 * up) * detail.fbm(x, z, 1.0 / 90, 3) * (0.3 + 0.7 * land);
        h += fine;
        out.detail = fine;

        h = MathUtil.softCap(h, 560, EngineSettings.MAX_Y - 12);
        h = Math.max(h, EngineSettings.MIN_Y + 8);

        out.height = h;
        out.continent = c;
        out.uplift = ps.uplift;
        out.plateau = plateau;
        out.rift = ps.rift;
        out.plateId = ps.plateId;
        out.boundaryDistance = ps.boundaryDistance;
        out.convergence = ps.convergence;
    }

    /** Ground Y of the top solid block at (x, z). */
    public int groundY(int x, int z, Column scratch) {
        sample(x, z, scratch);
        return (int) Math.floor(scratch.height);
    }
}
