package dev.tellus.engine;

/**
 * The heart of Tellus: given a seed, settings and a column (x, z), says how high the ground is and
 * why. Pure Java with no Minecraft classes, so the game and the preview tool run the same code.
 *
 * <p>Thread safety: all fields are immutable. Per-call scratch lives in a {@link Column} owned by
 * the caller, so many threads can sample one engine at once (C2ME).
 */
public final class TerrainEngine {
    /** Stands for this engine in what a thread remembers: a reference to the engine itself would keep a closed world in memory. */
    public final Object mark = new Object();

    /** Bump when the shape of generated terrain changes, so old worlds can be detected. */
    public static final int ALGORITHM_VERSION = 91;

    /** Everything known about one column. Reuse one instance per thread. */
    public static final class Column {
        /** How far from the water of the nearest fjord, in blocks: negative on it, 999 far from all. See {@link Fjords}. */
        double fjord = 999;
        /** Sampled for a map (see {@link #sampleMap}): without rivers. */
        boolean map;
        /** Ground height: Y of the top solid block. */
        public double height;
        /** Y of the top water block (sea, river or lake), or below the ground when dry. */
        public int waterTop;
        /** How full the top water block is, 1..8: 8 still water, less where a river comes down to its next level. */
        public byte slide;
        /** How full a block of running water on top of that is, 1..7, where the water runs out below a step of a fall; 0: none. */
        public byte apron;
        /** Where a spring comes out of the rock of this column: the block of water in it. Or where that water falls into the pond from, as a negative number. 0: none. */
        public int spout;
        /** Where a river goes through the hill below this column: the top of its bed, the top block of its water (the bed where it is dry), the last block of air, 0 where there is none; how full that water is, and what the bed is made of. */
        public int caveFloor, caveWater, caveTop;
        public byte caveSlide, caveSoil;
        /** The hollow behind a waterfall, under the river's bed: its floor and the last block of its air. None where the two are 0. */
        public int hollowFloor, hollowTop;
        /** How many blocks from there to the nearest daylight. */
        public byte caveIn;
        /** Ground height before rivers and lakes shaped it. */
        public double baseHeight;
        /** Width of the river this column is in, 0 outside rivers. */
        public double riverWidth;
        /** How strong the current of the river is here or right beside here, 0 hardly moving .. 1 a torrent, and which way it runs (east, south). */
        public double power, flowX, flowZ;
        /** What a river has with it, 0 (fine mud) to 1 (stones): it decides what lies on its bed. */
        public double load;
        /** How far the water of the nearest river is, in blocks; 99 where there is none close by. */
        double beside;
        /** True when the water here is a lake. */
        public boolean lake;
        /** True when a river delta built this ground. */
        public boolean delta;
        /** A river channel out in the sea past the coast (made of sea floor, in a sea biome). */
        public boolean offshore;
        /** The wall of a cliff by the sea, or a stack or an arch in the water before it: see {@link SeaCliffs}. */
        public boolean seaCliff;
        /** Bare rock washed by the sea: a fallen block or the foot of a stack. */
        public boolean seaRock;
        SeaCliffs.Near shoreline;
        /** The bed of a river near its mouth where already the floor of the sea shows. */
        public boolean silted;
        /** Low ground beside a river that its water stands on: a marsh, not the channel. */
        public boolean flood;
        /** The bed of a gully or seasonal stream, without water. */
        public boolean dryBed;
        /** The strip of dry ground along a mountain lake: pebbles and rock. */
        public boolean shore;
        /** The bare flat of salt and clay along a lake that has no way out. */
        public boolean salt;
        /** Soil right by a river or a lake, hardly above its water: always damp. */
        public boolean damp;
        /** Fast water above and below a waterfall, and the ground right by it: never frozen. */
        public boolean rush;
        /** How much of the height is the work of {@link Erosion} (mostly less than nothing). */
        double worn;
        /** Loose rock that {@link Erosion} left here, in blocks, and whether it shows: scree and fans of rubble. */
        double loose;
        /** Of a wall: how far its layers of rock stand out, in blocks (0 elsewhere), its ground without them, and how the layers lie. */
        public double face, plain, fold;
        boolean scree;
        /** How high a gentle mountain ({@link Downs}) stands here over the land around it. */
        double down;

        /** How high hills count for the width of the valley between them: a gentle mountain stands back further, but not where a tunnel goes under it. */
        double mountainSize(Water w) {
            return Math.max(hillSize, (1 - w.close) * Math.min(80, 0.9 * down));
        }

        /** How high the side of a lone mountain ({@link Massifs}) stands here over the land around it. */
        double alone;
        /** The tile of {@link Erosion} used last. */
        float[] wornTile;
        long wornKey;
        Object wornOwner;
        /** The biome, but for rivers and lakes the one of the land around them (filled in with the biome). */
        public int country;
        /** The kind of ground by a river or in a dry bed ({@link Surface#BAR} and others), or 0. */
        public byte bank;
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
        /** The same without the sides of mountains. */
        double rolling;
        /** Temperature here at sea level, in degrees; see {@link Climate#at} for the ground's height. */
        public double temperature;
        /** 0 desert .. 1 rain forest. */
        public double humidity;
        /** The same without what lakes, rivers and shady slopes add: what the wind alone brings. */
        double rain;
        /** What the lakes around add to it, and what rivers do through the ground ({@link LakeShores#moisten}). */
        double lakeAir, moist;
        /** How well roots reach the water of a river, 0..1. */
        double roots;
        /** How far a semi-desert here is on the way from the sand, 0, to the grass, 1. */
        public double green;
        /** How much this is the floor of a broad river valley, 0..1. */
        public double floor;
        /** How mountainous the ground is, 0..1: young ranges at plate edges and old worn ones. */
        public double rugged;
        /** Continentalness, -1 deep ocean .. 1 deep inland. */
        public double continent;
        /** Up to which continentalness the low ground by the sea is a beach; {@link Surface#NO_BEACH} where it has none. */
        public double beach;
        /** How high the sand of the beach reaches. */
        public double beachTop;
        public double uplift;
        public double plateau;
        public double rift;
        public long plateId;
        public double boundaryDistance;
        public double convergence;
        final Plates.Sample plates = new Plates.Sample();
        final Macro.Sample macro = new Macro.Sample();
        final Valleys.State valleys = new Valleys.State(macro);
        /** See {@link TerrainEngine#summit}. */
        double crest, top;
        /** The top block of the water of one of the {@link Tarns} here, or 0; and whether they are not to be looked for. */
        int tarn;
        boolean tarnless;
        /** How close the edge of a spur of one of the {@link Peaks} is. */
        final double[] edge = new double[1];
        /** What a volcano adds here. */
        final Volcanoes.State volcano = new Volcanoes.State();
        /** Bare young rock of a volcano. */
        public boolean ash;
        /** Lava in a crater, level with the ground around it. */
        public boolean lava;
        /** Lava in a crater that has grown cold. */
        public boolean crusted;
        /** A dune: loose sand however steep it is. */
        public boolean dune;
        /** The ground in the middle of the crater asked for last. */
        private Volcanoes.Volcano crater;
        private double craterFloor;
        private Column inner;
        // River pieces near the last sampled 64-block cell; columns are sampled in runs.
        final Water water = new Water();
        Object riverOwner;
        java.util.List<Gorges.Gorge> gorges;
        /** Whether this is in a canyon or a gorge or right by it: each has a rock of its own, see {@link Surface#family}. */
        public boolean canyon;
        long riverCell = Long.MIN_VALUE;
        /** Whether far below sea level there may be a lake or sediment in the cell instead of the sea. */
        private boolean deepFilled;
        private Object deepOwner;
        private long deepCell;
        java.util.List<RiverPiece> rivers;
        /** Lake nodes near that cell: x, z of each. */
        double[] lakes;
    }

    private static final int RIVER_CELL = 64;

    /** How far uplands inside a continent stand above its lowlands, in blocks. */
    private static final double UPLAND = 54;
    /** How far the land in front of a mountain belt rises towards it. */
    private static final double PIEDMONT = 32;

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

    /** The lowest and the highest block of the world. */
    private final int bottom, top;
    /** How much broader the ranges are than usual: those far higher than the usual ones would be needles on the same ground. */
    private final double broad;

    public TerrainEngine(long seed, EngineSettings settings) {
        this.s = settings;
        this.bottom = settings.room().bottom;
        this.top = settings.room().top;
        this.broad = Math.max(1, settings.mountainHeight() / 600);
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
        this.macro = new Macro(plates, this::macroFields, new Lines(this::crestNoise), new Lines(this::branchNoise), new Lines(this::valleyNoise));
        this.peaks = new Peaks(Hash.derive(seed, 62), broad, new Peaks.Range() {
            @Override
            public void at(double x, double z, double[] out) {
                Macro.Sample m = FOR_PEAKS.get();
                macro.sample(x, z, m);
                double[] v = m.v;
                out[0] = v[Macro.MOUNTAIN];
                out[1] = v[Macro.CREST];
                out[2] = (1 - 0.75 * gentle(v[Macro.KIND])) * (1 - v[Macro.TABLELAND]) * (1 - MathUtil.smoothstep(0.1, 0.5, v[Macro.OLD]));
            }

            @Override
            public double room(double height) {
                return Math.max(0, top - 190 - height * body(height));
            }
        });
        this.valleys = new Valleys(Hash.derive(seed, 19), this::mountainAt);
        this.volcanoes = new Volcanoes(Hash.derive(seed, 41), plates, this::underVolcano);
        this.massifs = new Massifs(Hash.derive(seed, 43), this::lowland, this::inland);
        this.downs = new Downs(Hash.derive(seed, 64));
        this.erosion = new Erosion(Hash.derive(seed, 40), this);
        this.climate = new Climate(seed, this);
        this.weatherSeed = seed;
        this.dunes = new Dunes(Hash.derive(seed, 55));
        this.hydrology = new Hydrology(seed, this);
        this.gorges = new Gorges(seed, this);
        this.seaFloor = new SeaFloor(Hash.derive(seed, 59), macro);
        this.seaCliffs = new SeaCliffs(Hash.derive(seed, 60), this);
        this.caves = new Caves(Hash.derive(seed, 61), this, settings.room().bottom);
        this.tarns = new Tarns(Hash.derive(seed, 63), this);
        this.fjords = new Fjords(Hash.derive(seed, 58), this);
    }

    /** Scratch of {@link Peaks}, which are looked for in the middle of working out a column. */
    private static final ThreadLocal<Macro.Sample> FOR_PEAKS = ThreadLocal.withInitial(Macro.Sample::new);

    private final Climate climate;
    private final Dunes dunes;
    private final Macro macro;
    private final Valleys valleys;
    private final Volcanoes volcanoes;
    private final Massifs massifs;
    private final Downs downs;
    private final Peaks peaks;
    private final Tarns tarns;
    private final Erosion erosion;

    private final long weatherSeed;

    /** At what height a world of the usual height is like this one at y: see {@link Climate#usual}. */
    /** The caves under the ground. */
    public Caves caves() {
        return caves;
    }

    public double usual(double y) {
        return climate.usual(y);
    }

    /** Where and when it rains in this world. (Not cheap: to be kept.) */
    public Rains rains() {
        return new Rains(weatherSeed, this);
    }

    Climate climate() {
        return climate;
    }

    /**
     * Lets go of what is remembered about places nobody has asked for lately; to be called every now and then. All of
     * it can be worked out again, always the same. {@code old}: how many calls back is long ago. True if all of it went.
     */
    public boolean tidy(int old) {
        if (hydrology.nodes.tidy(old) > 0) return false;
        release();
        return true;
    }

    /** Lets go of everything remembered. (Threads of the game keep a world's engine long after the player has left it.) */
    public void release() {
        hydrology.nodes.release();
        gorges.release();
        fjords.release();
        seaFloor.release();
        seaCliffs.release();
        caves.release();
        climate.release();
        macro.release();
        valleys.release();
        peaks.release();
        tarns.release();
        volcanoes.release();
        erosion.release();
    }

    /** The biome ({@link Biomes} number) of a column just sampled into {@code c}; fills in its climate. */
    public int biome(int x, int z, Column c) {
        climate.sample(x, z, c);
        // (In humid country the ground is moist all over; for what grows by the rivers of dry country see Biomes#byWater.)
        c.humidity = Math.min(1, c.humidity + c.lakeAir + c.moist * MathUtil.smoothstep(0.12, 0.3, c.rain) * (1 - MathUtil.smoothstep(0.4, 0.6, c.humidity)));
        // Where there is just enough rain for trees they stand on the shady side of a hill, and grass on the sunny one.
        // (Green grass, that is: with patches of dry steppe on every sunny slope the meadows looked stained.)
        double scarce = MathUtil.smoothstep(0.28, 0.34, c.humidity) * (1 - MathUtil.smoothstep(0.46, 0.6, c.humidity));
        if (scarce > 0) c.humidity = Math.max(0.275, c.humidity + 0.09 * scarce * shade(x, z, c));
        c.country = -1;
        // (By the height before erosion, so that it is the same however the column was sampled.)
        double height = c.height;
        c.height -= c.worn;
        int b = Biomes.pick(climate, c, x, z);
        c.height = height;
        if (c.country < 0) c.country = b;
        return b;
    }

    /**
     * How far the ground leans away from the sun: 1 on a side that rises to the south, -1 on one that falls to it. By the
     * hills and the great ranges alone, so that it is the same however the column was sampled.
     */
    private double shade(int x, int z, Column c) {
        double[] v = c.macro.v;
        double rise = 0;
        if (c.rolling > 6) {
            double mx = x + v[Macro.WARP_X], mz = z + v[Macro.WARP_Z], large = MathUtil.smoothstep(26, 64, c.rolling);
            rise = c.rolling * v[Macro.HILL_TOPS] * (hills(x, z + 22, mx, mz + 22, large, 2) - hills(x, z - 22, mx, mz - 22, large, 2)) / 44;
        }
        if (v[Macro.MOUNTAIN] > 20) rise += (macro.value(Macro.MOUNTAIN, x, z + 60, c.macro) - macro.value(Macro.MOUNTAIN, x, z - 60, c.macro)) / 120;
        return MathUtil.clamp(rise / 0.2, -1, 1);
    }

    /** How much smaller the small unevenness of hills is in high country. */
    private static final double CALM = 0.2;

    /** The shape of the hills, 0..1; {@code large}: how much they are of the large kind. */
    private double hills(double x, double z, double mx, double mz, double large, int fine) {
        // A second, finer warp makes the valleys wind; tops differ in height from hill to hill.
        double hx = mx + 46 * warp.fbm(x - 3000, z + 7000, 1.0 / 310, 2);
        double hz = mz + 46 * warp.fbm(x + 5000, z + 1000, 1.0 / 310, 2);
        double shape = large > 0 ? hills.dissected(hx, hz, 1.0 / 980, fine) : 0;
        return large < 1 ? MathUtil.lerp(large, hills.dissected(hx + 7000, hz, 1.0 / 460, Math.min(fine, 3)), shape) : shape;
    }

    /** How high the wind has heaped up sand on a column of a desert (see {@link Dunes}): only in flat dry country, and not by water. */
    private double sand(int x, int z, Column c, Water w) {
        double much = (1 - MathUtil.smoothstep(0.05, 0.25, c.rugged)) * (1 - MathUtil.smoothstep(14, 42, c.hillSize)) * MathUtil.smoothstep(0.05, 0.16, c.continent);
        if (much > 0) much *= dunes.sea(x, z);
        if (much <= 0) return 0;
        climate.sample(x, z, c);
        much *= (1 - MathUtil.smoothstep(0.05, 0.135, c.humidity)) * MathUtil.smoothstep(13.8, 16, temperatureAt(c));
        if (much > 0) much *= hydrology.shores.hillRoom(x, z, 10, w, c.lakes);
        return much <= 0 ? 0 : much * dunes.at(x, z, climate.wind(x, z));
    }

    /**
     * What {@link #snow} says: none; a patch below the snow line; everywhere; everywhere but on bare
     * rock, which is too steep here; everywhere, but still thin, with the ground right under it.
     */
    public static final int NO_SNOW = 0, PATCH_OF_SNOW = 1, SNOW = 2, STEEP_SNOW = 3, THIN_SNOW = 4;

    /** Whether there can be snow at all on a chunk around (x, z) whose highest ground is {@code high}: a quick look. */
    public boolean snowNear(int x, int z, int high, Column c) {
        climate.sample(x, z, c);
        // (The borders wobble by two degrees at most.)
        double coldest = c.temperature - 2.5;
        return climate.at(coldest, high) < Biomes.snowLine(coldest, c.rain) + 4.6;
    }

    /**
     * How snow lies on the ground of a column at height y, given how fast the ground rises to the south (it faces
     * north then, away from the sun), how much lower it lies than the ground around it and how steep it is.
     */
    public int snow(int x, int z, double y, double south, double hollow, double slope, Column c) {
        volcanoes.at(x, z, true, c.volcano);
        if (c.volcano.hot()) return NO_SNOW;
        climate.sample(x, z, c);
        return climate.snow(x, z, y, south, hollow, slope, c.temperature, c.rain);
    }

    /** Where the wind comes from at a place, like NW. */
    public String wind(double x, double z) {
        String[] from = {"W", "NW", "N", "NE", "E", "SE", "S", "SW"};
        return from[Math.floorMod(Math.round(climate.wind(x, z) / (Math.PI / 4)), 8)];
    }

    /** Which way the wind blows at a place: an angle, 0 is east, a quarter turn is south. */
    public double windAngle(double x, double z) {
        return climate.wind(x, z);
    }

    /** How near a volcano a sampled column is, 0..1. */
    public double volcanoAt(Column c) {
        return c.volcano.volcano == null ? 0 : c.volcano.part;
    }

    /** Temperature at the ground of a column whose climate is filled in. */
    public double temperatureAt(Column c) {
        return climate.at(c.temperature, c.height);
    }

    /** The land with its hills but without rivers, lakes and the valleys on mountain sides: fast, for maps of wide areas. */
    public void sampleMap(int x, int z, Column out) {
        macro.single(x, z, out.plates, out.macro);
        shape(x, z, out, MAP);
        out.map = true;
        out.height += out.hills;
        out.baseHeight = out.height;
        out.riverWidth = out.power = out.load = 0;
        out.beside = 99;
        out.lake = false;
        out.delta = false;
        out.offshore = out.silted = out.seaCliff = out.seaRock = false;
        out.flood = false;
        out.dryBed = false;
        out.shore = false;
        out.salt = false;
        out.damp = false;
        out.bank = 0;
        out.rush = false;
        out.slide = 8;
        out.apron = 0;
        out.spout = 0;
        out.worn = 0;
        out.lakeAir = out.moist = out.roots = out.floor = 0;
        out.scree = out.dune = false;
        out.waterTop = EngineSettings.SEA_LEVEL - 1;
        out.beach = 0.006;
    }

    private final Hydrology hydrology;
    private final Gorges gorges;
    private final Fjords fjords;
    private final SeaFloor seaFloor;
    private final SeaCliffs seaCliffs;
    private final Caves caves;

    Fjords fjords() {
        return fjords;
    }

    Hydrology hydrology() {
        return hydrology;
    }

    /** Fills {@code out} for the column at (x, z), with rivers and lakes. */
    public void sample(int x, int z, Column out) {
        sample(x, z, out, true);
    }

    /**
     * The same without the wear of the mountains, for single places far apart (which biome is
     * there?): erosion is worked out for a whole tile of 256 x 256 blocks at a time.
     */
    public void sampleFar(int x, int z, Column out) {
        sample(x, z, out, false);
    }

    private void sample(int x, int z, Column out, boolean wear) {
        sampleBase(x, z, out);
        out.map = false;
        out.face = 0;
        out.lakeAir = out.moist = out.roots = out.floor = 0;
        // Water and frost wear down the mountains only; the plains know nothing of it.
        double worn = wear && out.rugged > 0.16 ? MathUtil.smoothstep(0.16, 0.36, out.rugged) * erosion.at(x, z, out) : 0, face = out.face;
        out.face = out.worn = 0;
        out.scree = out.ash = out.lava = out.crusted = out.dune = false;
        out.baseHeight = out.height + out.hills + worn;
        out.riverWidth = out.power = out.load = 0;
        out.beside = 99;
        out.lake = false;
        out.delta = false;
        out.offshore = out.silted = out.seaCliff = out.seaRock = false;
        out.flood = false;
        out.dryBed = false;
        out.shore = false;
        out.salt = false;
        out.damp = false;
        out.bank = 0;
        out.rush = false;
        out.slide = 8;
        out.apron = 0;
        out.spout = out.caveTop = out.hollowFloor = out.hollowTop = 0;
        int sea = EngineSettings.SEA_LEVEL;
        out.beach = Surface.NO_BEACH;
        out.canyon = false;
        long cell = ((long) Math.floorDiv(x, RIVER_CELL) << 32) | (Math.floorDiv(z, RIVER_CELL) & 0xffffffffL);
        // Deep sea needs no rivers; shallow sea may hold a river mouth or a delta. (A deep hollow
        // in the land is no sea: a lake stands there, or sediment has filled it up.)
        // The spurs of a volcano count too, or its island would end in a wall where the floor under them gets that deep.
        if (Math.max(out.height, out.baseHeight) < sea - 32) {
            if (out.deepOwner != hydrology.mark || out.deepCell != cell) {
                int cx = Math.floorDiv(x, RIVER_CELL) * RIVER_CELL, cz = Math.floorDiv(z, RIVER_CELL) * RIVER_CELL;
                out.deepFilled = hydrology.shores.filled(cx, cz, cx + RIVER_CELL - 1, cz + RIVER_CELL - 1);
                out.deepOwner = hydrology.mark;
                out.deepCell = cell;
            }
            if (!out.deepFilled) {
                out.height = Math.max(out.baseHeight + (1 - 0.8 * Math.min(1, out.volcano.part)) * seaBed(x, z, out.baseHeight, out), bottom + 8);
                out.worn = worn;
                out.waterTop = sea - 1;
                return;
            }
        }
        if (out.riverOwner != hydrology.mark || out.riverCell != cell) {
            int cx = Math.floorDiv(x, RIVER_CELL) * RIVER_CELL, cz = Math.floorDiv(z, RIVER_CELL) * RIVER_CELL;
            out.rivers = hydrology.reaches.collect(cx, cz, cx + RIVER_CELL - 1, cz + RIVER_CELL - 1);
            out.lakes = hydrology.shores.lakesNear(cx, cz, cx + RIVER_CELL - 1, cz + RIVER_CELL - 1);
            out.gorges = gorges.near(cx, cz, cx + RIVER_CELL - 1, cz + RIVER_CELL - 1);
            out.riverOwner = hydrology.mark;
            out.riverCell = cell;
        }
        out.lakeAir = Math.max(LakeShores.lakeAir(x, z, out.lakes), hydrology.shores.lakeWind(x, z));
        Water w = out.water;
        hydrology.apply(x, z, out.height, out.detail, out.rivers, w);
        hydrology.reaches.under(x, z, out.height, out.rivers, w, out);
        double ground = w.ground;
        // (Low ground beside a river lies under its water only where no hill stands on it: the water ended at a step of five blocks.)
        if (w.flood && out.hills + worn > 0 && ground + (out.hills + worn) * hydrology.shores.hillRoom(x, z, out.hillSize, w, out.lakes) > w.surface) {
            w.flood = false;
            w.surface = Double.NaN;
        }
        if ((out.hills > 0 || worn != 0) && !w.lake && Double.isNaN(w.surface)) {
            // (Like hills, it stands back from rivers and lakes.)
            // (A gentle mountain the further the higher it is: else it stood over the river as a wall. In some places it stays steep.)
            double room = hydrology.shores.hillRoom(x, z, out.mountainSize(w), out.hillSize, w, out.lakes);
            // (Down on the foot of a volcano in the sea no more: from there on nothing is known of rivers, see above.)
            if (out.volcano.part > 0) room = MathUtil.lerp(MathUtil.smoothstep(sea - 32, sea - 20, out.baseHeight), 1, room);
            ground += hydrology.shores.stands(x, z, out.hills + worn, room, out.mountainSize(w), w, out.lakes);
            out.worn = worn * room;
            if (worn != 0 && out.loose * room > 0.9) out.scree = out.loose * room > 1.5 + 0.9 * detail.sample(x / 19.0 + 4.4, z / 19.0 - 7.1) + 0.5 * detail.sample(x / 7.0, z / 7.0 + 3.3);
            ground = MathUtil.softCap(ground, top - 63, top - 12);
            if (face * room > 0.3 && out.volcano.volcano == null) {
                out.face = face * room;
                out.plain = ground;
                out.fold = Strata.fold(x, z);
                ground = Strata.top(ground, out.face, out.fold);
                out.worn += ground - out.plain;
            }
        }
        if (w.ledge > 0.3 && out.face == 0 && !w.lake && Double.isNaN(w.surface)) {
            out.face = w.ledge;
            out.plain = ground;
            out.fold = Strata.fold(x, z);
            ground = Strata.top(ground, out.face, out.fold);
            out.worn += ground - out.plain;
        }
        out.canyon = w.inCanyon;
        if (w.fallen > ground - 0.5 && w.inCanyon && !w.lake && Double.isNaN(w.surface)) out.scree = true;
        if (!w.lake && Double.isNaN(w.surface)) {
            double sand = sand(x, z, out, w);
            ground += sand;
            out.dune = sand > 0.8;
        }
        if (out.volcano.volcano != null && !w.lake && Double.isNaN(w.surface)) ground = crater(x, z, ground, out);
        out.tarn = 0;
        if (!w.lake && Double.isNaN(w.surface) && ground > sea + 24) {
            if (!out.tarnless && out.uplift > 0.02) {
                Peaks.Bowl b = peaks.bowl(x, z);
                if (b != null) ground = tarns.at(x, z, ground, b, out);
            }
        }
        // (Hardly on the flanks of a volcano: they are steep enough without ledges.)
        if (!w.lake) ground += (1 - 0.8 * Math.min(1, out.volcano.part)) * seaBed(x, z, ground, out);
        if (out.baseHeight > sea - 34 && out.baseHeight < sea + 90 && !w.lake && Double.isNaN(w.surface)) ground = seaCliffs(x, z, ground, out, w);
        if (out.gorges != null && !w.lake && Double.isNaN(w.surface)) ground = gorges.cut(x, z, ground, out.gorges, out);
        out.height = Math.max(ground, bottom + 8);
        LakeShores.moisten(x, z, w, out.height - out.worn);
        out.moist = w.moist;
        out.roots = w.roots;
        out.floor = w.floor;
        out.riverWidth = w.riverWidth;
        // (In a lake and out in the sea it soon dies away.)
        out.load = w.load;
        out.power = w.lake ? 0 : w.offshore ? w.power * MathUtil.smoothstep(60, 0, w.seaward) : w.power;
        out.beside = Math.min(w.beside, w.lakeside);
        out.flowX = w.flowX;
        out.flowZ = w.flowZ;
        out.lake = w.lake || out.tarn > 0;
        out.delta = w.delta;
        out.offshore = w.offshore;
        out.silted = w.silted;
        out.flood = w.flood;
        out.dryBed = w.dryBed;
        out.shore |= w.shore;
        out.salt = w.salt;
        out.damp = w.damp;
        out.bank = out.seaRock ? Surface.ROCKS : w.bank == 0 && out.down > 20 && out.riverWidth == 0 && !out.lake && !out.delta && !out.dryBed ? Surface.EARTH : w.bank;
        out.rush = w.rush;
        int top = Integer.MIN_VALUE;
        if (!Double.isNaN(w.surface)) top = (int) Math.floor(w.surface);
        if (out.height < sea - 1) top = Math.max(top, sea - 1);
        if (out.tarn > 0) top = Math.max(top, out.tarn);
        out.waterTop = top;
        if (w.slide < 8 && top == (int) Math.floor(w.surface)) out.slide = (byte) w.slide;
        if (w.apron > 0 && top == (int) Math.floor(w.surface)) out.apron = (byte) w.apron;
        if (w.hollow != 0 && top > out.height) {
            out.hollowFloor = Channels.hollowFloor(w.hollow);
            out.hollowTop = Math.min(Channels.hollowTop(w.hollow), (int) Math.floor(out.height) - 2);
            if (out.hollowTop < out.hollowFloor + 2) out.hollowFloor = out.hollowTop = 0;
        }
        hydrology.springs.fount(x, z, out.rivers, out);
        if (out.continent < 0.06 && out.continent > -0.1 && out.height < sea + 3 && out.height >= sea - 2 && !out.lake) out.beach = beach(x, z, out);
    }

    /** Cliffs by the open sea, see {@link SeaCliffs}. */
    private double seaCliffs(int x, int z, double ground, Column c, Water w) {
        double much = seaCliffs.much(x, z, c.macro.v[Macro.STEEP_COAST], shoreFlats(x, z)) * MathUtil.smoothstep(60, 260, c.fjord)
                * MathUtil.smoothstep(0.2, 0, c.volcano.part);
        if (much > 0) much *= hydrology.shores.seaside(x, z);
        if (much > 0) much *= hydrology.shores.hillRoom(x, z, 24, w, c.lakes);
        // (Not on low ground by a river: they ended in a step at the edge of the flooded land. A brook comes down in steps of its own, so it does not count.)
        for (int k = 0; k < w.near && much > 0; k++) {
            if (w.nearRiver[5 * k + 2] < 300) continue;
            double low = MathUtil.smoothstep(5, 1, ground - w.nearRiver[5 * k + 4]) * MathUtil.smoothstep(90, 50, w.nearRiver[5 * k]);
            much *= 1 - low;
        }
        return much > 0 ? seaCliffs.shape(x, z, ground, much, c) : ground;
    }

    /**
     * How the coast looks here. Sand gathers in bays and on open shallow coasts, in strips of a few
     * to some thirty blocks; capes below hills are bare rock; between them the grass or the forest
     * goes down to the water.
     */
    private double beach(int x, int z, Column c) {
        double around = 0;
        for (int side = -170; side <= 170; side += 340) {
            around += 0.25 * (macro.value(Macro.CONTINENT, x + side, z, c.macro) + macro.value(Macro.CONTINENT, x, z + side, c.macro));
        }
        double bay = MathUtil.clamp((around - c.continent) / 0.02, -1, 1);
        double sand = shore.fbm(x - 9100, z + 6200, 1.0 / 800, 3) + 0.25 * bay + 0.3 * (shoreFlats(x, z) - 0.4) - 0.3 * shoreDrop(x, z);
        double wide = 30 * MathUtil.smoothstep(0.02, 0.6, sand);
        if (c.hillSize > Surface.ROCKY_COAST && bay < 0.3) wide = Math.max(wide, 9);
        wide *= 1 + 0.5 * detail.sample(x / 37.0 + 5.1, z / 37.0 - 8.8) + 0.3 * detail.sample(x / 12.0 - 2.7, z / 12.0 + 6.4);
        // (Behind it sand and grass reach into each other, and up the slope as well, or its edge would follow a step of the ground.)
        c.beachTop = EngineSettings.SEA_LEVEL + 3 - MathUtil.clamp(0.75 + 1.3 * detail.sample(x / 9.5 - 21.7, z / 9.5 + 33.2), 0, 1.5);
        if (wide > 6) wide += 3.5 * detail.sample(x / 6.5 + 17.3, z / 6.5 - 3.9);
        // (The water's edge lies a little out from continentalness 0: see shoreFloor.)
        return wide < 2.5 ? Surface.NO_BEACH : wide * macro.slope(Macro.CONTINENT, x, z, c.macro) - 0.0125;
    }

    /** The grottoes that reach into the block box (at most a chunk), around a column just sampled into {@code c}. */
    public java.util.List<Grotto> grottoes(int x0, int z0, int x1, int z1, Column c) {
        java.util.List<Grotto> out = java.util.List.of();
        long cell = ((long) Math.floorDiv(x0, RIVER_CELL) << 32) | (Math.floorDiv(z0, RIVER_CELL) & 0xffffffffL);
        if (c.riverOwner != hydrology.mark || c.riverCell != cell) return out;
        for (RiverPiece p : c.rivers) {
            if (p.seep == null) continue;
            double sx = p.x[p.segs / 2], sz = p.z[p.segs / 2];
            if (sx < x0 - Grotto.REACH || sx > x1 + Grotto.REACH || sz < z0 - Grotto.REACH || sz > z1 + Grotto.REACH) continue;
            Grotto g = p.grotto(this);
            if (g == null || !g.touches(x0, z0, x1 + 1, z1 + 1)) continue;
            if (out.isEmpty()) out = new java.util.ArrayList<>(2);
            out.add(g);
        }
        return out;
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
        hydrology.falls.forEachFall(x0, z0, x1, z1, sink::fall);
    }

    /** Lake surface over (x, z) at map resolution, or NaN. */
    public double lakeLevel(double x, double z) {
        RiverNodes.Lake l = hydrology.drainage.wetLakeAt(hydrology.nearestNode(x, z));
        return l == null ? Double.NaN : l.water;
    }

    /** Terrain before water: plates, mountains, hills, plateaus. Fast, for maps. */
    public void sampleBase(int x, int z, Column out) {
        macro.sample(x, z, out.macro);
        shape(x, z, out, FULL);
    }

    /** The same without the hills themselves ({@link Column#hills} stays unknown): for the nodes of the rivers, which know nothing of them. */
    void sampleNode(int x, int z, Column out) {
        macro.sample(x, z, out.macro);
        shape(x, z, out, NODE);
    }

    /** The height alone, without hills and fine detail: what hydrology asks for at very many places. */
    double bare(int x, int z, Column out) {
        macro.sample(x, z, out.macro);
        shape(x, z, out, BARE);
        return out.height;
    }

    /**
     * Height, continentalness and size of the hills, without valleys and spurs in the mountains:
     * for the climate and other questions about many places far apart. See {@link Macro#single}.
     */
    double rough(int x, int z, Lines.Near[] around, Column out) {
        macro.single(x, z, around, out.plates, out.macro);
        shape(x, z, out, ROUGH);
        return out.height;
    }

    /** The same for a place that is not known beforehand. */
    double rough(int x, int z, Column out) {
        macro.single(x, z, out.plates, out.macro);
        shape(x, z, out, ROUGH);
        return out.height;
    }

    /** For {@link #rough}: what is around a square. */
    Lines.Near[] around(double x0, double z0, double size) {
        return macro.around(x0, z0, size);
    }

    /** Plate under a column and its nearest boundary, for debug screens and maps. */
    public void plateInfo(int x, int z, Column out) {
        plates.sample(x, z, out.plates);
        out.plateId = out.plates.plateId;
        out.boundaryDistance = out.plates.boundaryDistance;
        out.convergence = out.plates.convergence;
    }

    /**
     * The big shapes at one point: everything that changes little over a few dozen blocks. The
     * plates there are already in ps. See {@link Macro}.
     */
    private void macroFields(double x, double z, Plates.Sample ps, Lines.Near[] lines, float[] out, int at) {
        // Coastline noise: bends coasts, makes bays, inland seas and offshore islands.
        double c = ps.continent + s.coastNoise() * coast.fbm(x, z, 1.0 / 5200, 5);
        double land = MathUtil.smoothstep(-0.04, 0.2, c);
        // Far out at sea; what only matters on land stays 0 there.
        boolean far = c < -0.45;

        // Regions, thousands of blocks wide: great lowlands, plains, uplands. Along the inner foot
        // of a mountain belt the land is pressed down (Po, Ganges); most coasts have a coastal
        // plain, on some the high ground comes close to the sea.
        double steepCoast = far ? 0 : MathUtil.smoothstep(-0.05, 0.3, relief.fbm(x + 17_000, z + 17_000, 1.0 / 3400, 2));
        double coastal = MathUtil.smoothstep(MathUtil.lerp(steepCoast, 0.16, 0.04), MathUtil.lerp(steepCoast, 0.97, 0.45), c);
        double foreland = ps.foreland * MathUtil.smoothstep(0.1, 0.5, c);
        double high = far ? 0 : MathUtil.smoothstep(-0.2, 0.5, regions.fbm(x, z, 1.0 / 11_500, 3)) * coastal * (1 - 0.9 * foreland);
        // Broad valleys: they join each other, run through mountains and uplands and open into the
        // lowlands, so the big rivers have somewhere to go.
        double valley = far ? 0 : 1 - MathUtil.smoothstep(0.02, 0.13, Math.abs(valleyNoise(x, z)));

        // Medium warp gives mountains and hills twisting, non-grid shapes.
        double mx = warpX(x, z), mz = warpZ(x, z);

        // Where a belt is broad, its middle is a high plain between the outer ranges.
        // (Side valleys cut far into its edge, or it lay in the mountains like a coin.)
        double core = ps.beltCore, bay = ps.uplift <= 0 && core <= 0 ? 0 : bay(x - 38_000, z + 12_000, 2500, 0.34);
        if (core > 0.05) core += Math.min(1, 4 * core) * 0.4 * regions.fbm(x + 27_000, z - 66_000, 1.0 / 2100, 3)
                - MathUtil.lerp(MathUtil.smoothstep(0.6, 1, core), 0.85, 0.35) * bay(x - 38_000, z + 12_000, 2900, 0.3);
        double tableland = MathUtil.smoothstep(0.2, 0.72, core) * land * (1 - 0.8 * valley);
        double up = MathUtil.smoothstep(0, 1, ps.uplift);
        // Where a crest runs along the edge of a belt, its outer side is a slope like any other: less than 1.
        // (The valleys took it for the crest, too, and left a smooth wall.)
        double mountain = 0, crest = 0, front = 1;
        // Every massif has a character of its own: rounded and gentle, ridges, or walls of rock (see crags).
        // (Mostly chance, a little the science: in the middle of a collision the land rises fastest and stands steep, at its
        // edges softer rock was only folded and is soon worn round.)
        double kind = far ? 0 : regions.fbm(x + 90_000, z - 47_000, 1.0 / 5200, 2) + (up <= 0 ? 0 : BY_PUSH * (MathUtil.smoothstep(0.15, 0.85, up) - 0.5)), gentle = gentle(kind);
        out[at + Macro.KIND] = (float) kind;
        double[] range = new double[3];
        if (up > 0) {
            // Titans: rare giant ranges inside the strongest continent collisions.
            double titan = ps.titanZone <= 0 ? 0 : ps.titanZone * MathUtil.smoothstep(0.35, 0.75, mountains.fbm(x, z, 1.0 / 6000, 2));
            // (The side valleys cut into the outer slopes and leave passes further in.)
            // (Some massifs stand out over the rest: else all tops were alike and blunt. See ranges.)
            double chief = MathUtil.smoothstep(-0.02, 0.3, mountains.fbm(x + 31_000, z - 12_000, 1 / (2300 * broad), 2));
            double open = openness(lines[2].distance(macro.line(2), x, z)) * (1 + 0.1 * chief);
            // (The front of a belt runs out into a long foot: with the same curve twice it was a wall along a line.)
            double most = MathUtil.lerp(0.55, up, ps.uplift) * (0.35 + 0.65 * land) * open
                    // The outer ranges stand higher than the high plain between them.
                    * (1 + 0.35 * MathUtil.smoothstep(0.02, 0.25, ps.beltCore) * (1 - tableland))
                    * (s.mountainHeight() + s.titanHeight() * titan) * (1 - 0.25 * gentle);
            ranges(x, z, mx, mz, lines[0].distance(macro.line(0), x, z), lines[1].distance(macro.line(1), x, z), most, gentle, crestNoise(mx, mz, ps), range);
            // Passes: the side valleys cut through the crests between the summits, not through a summit. (Where one met a
            // summit by chance, a blunt hump was left of it.)
            most *= 1 - bay * MathUtil.lerp(MathUtil.smoothstep(0.4, 0.95, ps.uplift), 0.5, 0.24) * (1 - 0.92 * MathUtil.smoothstep(0.3, 0.7, range[0]));
            // A range too high for the world is made smaller as a whole: cut off at the top it
            // would end in a table.
            double peak = most * (0.1 + 1.25 * range[2]);
            if (peak > top - 273) most *= MathUtil.softCap(peak, top - 273, top - 183) / peak;
            mountain = most * (0.1 + 1.25 * range[0]);
            crest = mountain * range[1] * Math.min(1, open);
            front = 0.35 + 0.65 * MathUtil.smoothstep(0.15, 0.85, ps.inside);
        }

        // Old mountains, long worn down (Urals, Appalachians): long winding belts inside the
        // continents, lower and with rounder ridges than the young ranges at the plate edges.
        double inland = MathUtil.smoothstep(0.06, 0.4, c);
        double line = far ? 1 : relief.fbm(x + 40_000, z - 40_000, 1.0 / 15_000, 3);
        double old = Math.abs(line) >= 0.24 ? 0 : MathUtil.smoothstep(-0.12, 0.2, regions.fbm(x - 70_000, z, 1.0 / 10_000, 2))
                * inland * (1 - up) * (1 - 0.8 * foreland);
        if (old > 0) {
            // Distance from the axis in blocks, so that a belt is as wide where the noise is steep.
            double lx = (relief.fbm(x + 40_096, z - 40_000, 1.0 / 15_000, 3) - line) / 96;
            double lz = (relief.fbm(x + 40_000, z - 39_904, 1.0 / 15_000, 3) - line) / 96;
            double axis = line / Math.sqrt(lx * lx + lz * lz + 2.5e-9);
            // A belt narrows and sinks towards its ends.
            double half = MathUtil.lerp(0.5 + 0.8 * relief.fbm(x - 15_000, z + 52_000, 1.0 / 5200, 2), 1400, 2600) * (0.35 + 0.65 * old);
            old *= (1 - MathUtil.smoothstep(0.05, 1, Math.abs(axis) / half)) * (1 - MathUtil.smoothstep(0.16, 0.24, Math.abs(line)));
            if (old > 0) {
                double open = openness(lines[2].distance(macro.line(2), x, z));
                oldRidges(x, z, mx, mz, axis, range);
                double height = 0.62 * s.mountainHeight() * old * range[0] * open;
                mountain += height;
                crest += height * range[1] * open;
                front = MathUtil.lerp(height / Math.max(1, mountain), front, 1);
            }
        }
        out[at + Macro.CREST] = (float) (mountain > 0 ? crest / mountain : 0);
        out[at + Macro.FRONT] = (float) front;
        // Where glaciers lay when the world was colder: on cold land everywhere, in the hot zones on
        // the highest ranges only.
        out[at + Macro.ICE] = mountain <= 0 ? 0 : (float) MathUtil.smoothstep(10, 3, climate.at(climate.seaLevelTemperature(x, z), EngineSettings.SEA_LEVEL + mountain + 10));

        // Foothills: broad in some places, while in others the range rises straight out of the plain.
        double apron = far || ps.apron <= 0 ? 0 : ps.apron * land * MathUtil.smoothstep(-0.42, 0.0, regions.fbm(x - 33_000, z + 61_000, 1.0 / 4200, 2));
        out[at + Macro.APRON] = (float) (apron * (1 - 0.75 * valley));
        foreland *= 1 - 0.8 * apron;

        out[at + Macro.CONTINENT] = (float) c;
        out[at + Macro.UPLIFT] = (float) ps.uplift;
        out[at + Macro.RIFT] = (float) ps.rift;
        out[at + Macro.FORELAND] = (float) foreland;
        out[at + Macro.HIGH] = (float) high;
        out[at + Macro.VALLEY] = (float) valley;
        out[at + Macro.WARP_X] = (float) (mx - x);
        out[at + Macro.WARP_Z] = (float) (mz - z);
        out[at + Macro.MOUNTAIN] = (float) mountain;
        out[at + Macro.OLD] = (float) old;
        out[at + Macro.TABLELAND] = (float) tableland;
        out[at + Macro.STEEP_COAST] = (float) steepCoast;
        if (far) {
            // SWELL and what follows it, but not CREST.
            java.util.Arrays.fill(out, at + Macro.ROUGH, at + Macro.CREST, 0);
            out[at + Macro.SWELL] = 0;
            return;
        }
        out[at + Macro.SWELL] = (float) relief.fbm(x - 8000, z + 8000, 1.0 / 2700, 2);
        // Every area has its own character; lowlands are calm, uplands are rougher.
        out[at + Macro.ROUGH] = (float) (0.5 + 0.5 * relief.fbm(x, z, 1.0 / 7000, 3) / 0.62 + 0.4 * (high - 0.5) - 0.3 * foreland);
        double plateau = plateaus.fbm(mx, mz, 1.0 / 8200, 4) + 0.14 * (high - 0.4) - 0.18 * foreland;
        // (Side valleys here, too: small plateaus were round.)
        if (plateau > 0) plateau -= 0.2 * Math.min(1, 10 * plateau) * bay(mx + 5000, mz + 81_000, 2000, 0.17);
        out[at + Macro.PLATEAU] = (float) plateau;
        out[at + Macro.EDGE] = (float) (0.5 + 0.5 * plateaus.fbm(x, z, 1.0 / 3000, 2));
        out[at + Macro.TABLE_TOP] = (float) (0.6 + 0.5 * plateaus.fbm(x, z, 1.0 / 9000, 2));
        out[at + Macro.HILL_TOPS] = (float) (0.78 + 0.34 * relief.fbm(x + 3000, z - 9000, 1.0 / 1300, 2));
    }

    /** Zero along the main crests of the young ranges. */
    private double crestNoise(double x, double z) {
        Plates.Sample ps = new Plates.Sample();
        plates.sample(x, z, ps);
        return crestNoise(warpX(x, z), warpZ(x, z), ps);
    }

    /**
     * The same where the plates are known. The chains of a belt run along it, side by side, for they are folds that the
     * push of the plates has raised across its direction: one main chain with lower ones before it, or two with a
     * high plain between. They wind, draw near each other and part again; only away from belts they go anywhere.
     */
    private double crestNoise(double mx, double mz, Plates.Sample ps) {
        double free = mountains.fbm(mx, mz, 1 / (3500 * broad), 2);
        if (ps.belt <= 0) return free;
        return MathUtil.lerp(ps.belt, free, 0.45 * Math.cos(Math.PI * (1.25 * ps.across + 0.5 * (1 - ps.twin) + 0.85 * free)));
    }

    /** Zero along the side ranges. */
    private double branchNoise(double x, double z) {
        return mountains.fbm(x - 83_000, z + 29_000, 1 / (2200 * broad), 3);
    }

    /** Zero along the axes of the great valleys. */
    private double valleyNoise(double x, double z) {
        return regions.fbm(x + 50_000, z - 20_000, 1.0 / 7400, 3);
    }

    /** 1 along the lines of a net of side valleys, 0 between them; the wider they are, the gentler their sides. */
    private double bay(double x, double z, double size, double wide) {
        return 1 - MathUtil.smoothstep(0.02, wide, Math.abs(regions.fbm(x, z, 1 / size, 3)));
    }

    /** How much of its height a range keeps near a great valley: it comes down to it over a long way. */
    private double openness(double away) {
        return 0.3 + 0.7 * MathUtil.smoothstep(60, 1250 * broad, away);
    }

    private double warpX(double x, double z) {
        return x + 260 * warp.fbm(x, z, 1.0 / 1400, 3);
    }

    private double warpZ(double x, double z) {
        return z + 260 * warp.fbm(x + 9000, z - 5000, 1.0 / 1400, 3);
    }

    /**
     * Young ranges, 0..1. The main crests are long winding lines from which side ranges branch
     * off; along them summits and passes follow each other. The sides run out into a long gentle foot; the valleys
     * and spurs on them come later, see {@link Valleys}. Gives the height, how close the nearest
     * crest is (1 on it), and how high the summits are around here.
     */
    private void ranges(double x, double z, double mx, double mz, double away, double aside, double height, double gentle, double n, double[] out) {
        // Ranges are broad here and narrow there, and one side is steeper than the other. One in
        // four is a block of crust tilted along a fault (Sierra Nevada, Tetons): a wall on this
        // side, a long slope on that.
        double side = n / Math.sqrt(n * n + 0.02);
        // (The highest would be a wall of six hundred blocks: they lean less.)
        double block = MathUtil.smoothstep(0.1, 0.26, mountains.fbm(x + 71_000, z + 23_000, 1.0 / 9000, 2)) * (1 - 0.6 * MathUtil.smoothstep(240, 480, height));
        // (And they are broader, or their sides would be walls from top to bottom.)
        double d = away / ((1650 + (600 - 340 * block) * mountains.fbm(x - 52_000, z + 8000, 1.0 / 2600, 2) + (400 + 560 * block) * side)
                * (1 + 0.3 * MathUtil.smoothstep(240, 480, height)) * (1 + 0.3 * gentle) * broad);
        double crest = Math.exp(-2.3 * (Math.sqrt(d * d + 0.0009) - 0.03));
        // Side ranges leave the main one and sink with the distance from it, as in the Caucasus.
        double branch = (0.3 + 0.62 * crest) * Math.exp(-2.3 * (Math.sqrt(aside * aside + 1600) - 40) / (950 * broad));
        double gap = crest - branch;
        crest = 0.5 * (crest + branch + Math.sqrt(gap * gap + 0.0016)) - 0.02;
        double summits = 0.76 + 0.3 * mountains.fbm(x + 31_000, z - 12_000, 1 / (2300 * broad), 2) + 0.18 * mountains.fbm(x + 7000, z - 3000, 1 / (640 * broad), 2);
        out[0] = summits * crest;
        out[1] = crest;
        out[2] = summits;
    }

    /** How steep the sides of the ranges are, for the valleys in them. (Those of the highest are not cut as deep as they could be.) */
    private static double steepness(double[] v, double land, double noRift) {
        double s = v[Macro.MOUNTAIN] * (1 - 0.88 * v[Macro.TABLELAND]) * (1 - 0.5 * gentle(v[Macro.KIND])) / 480;
        return MathUtil.softCap(s, 0.38, 0.62) * land * noRift;
    }

    /** What the peaks around add to the range, or the hollows between their spurs take away: less than half of it. */
    private double peaks(double x, double z, double[] v, double[] edge) {
        edge[0] = 0;
        double on = MathUtil.smoothstep(0.02, 0.2, v[Macro.UPLIFT]), most = 0.45 * v[Macro.MOUNTAIN];
        if (on == 0) return 0;
        double p = peaks.at(x, z, edge);
        return on * (p >= 0 ? p : p * most / (most - p + 1e-6));
    }

    /** What the valleys ask for: see {@link Valleys.Range}. */
    private void mountainAt(double x, double z, boolean alone, Valleys.State st) {
        double[] v = st.macro.v;
        if (alone) macro.single(x, z, st.plates, st.macro);
        else macro.sample(x, z, st.macro);
        double land = MathUtil.smoothstep(-0.04, 0.2, v[Macro.CONTINENT]);
        st.steep = steepness(v, land, 1 - MathUtil.smoothstep(0, 0.5, v[Macro.RIFT] * land));
        st.crest = v[Macro.CREST] * v[Macro.FRONT];
        st.ice = v[Macro.ICE];
        st.height = v[Macro.MOUNTAIN] * (1 - 0.88 * v[Macro.TABLELAND]);
        // (The spurs of the peaks part the water.)
        st.height += peaks(x, z, v, st.edge);
        st.crest = Math.max(st.crest, SPUR * st.edge[0]);
        volcanoes.at(x, z, false, st.volcano);
        if (st.volcano.part > 0) {
            double part = st.volcano.part;
            st.height += st.volcano.lift - UNDER * part * st.height;
            st.steep = MathUtil.lerp(part, st.steep, coneSteep(st.volcano));
            st.crest = MathUtil.lerp(part, st.crest, st.volcano.up);
            st.ice *= 1 - part;
        }
    }

    /** The valleys leave the edge of a spur alone as they do the crest of a range, a little less. */
    private static final double SPUR = 0.94;

    /** This share of the range under a volcano is gone: the cone stands on it, not on top of its peaks. */
    static final double UNDER = 0.45;

    /** How high the range is on which a volcano grows. */
    private double underVolcano(double x, double z) {
        Column c = new Column();
        macro.single(x, z, c.plates, c.macro);
        return 0.9 * c.macro.v[Macro.MOUNTAIN];
    }

    /** How far inside a continent a place is, 0 at the sea to 1. */
    private double inland(double x, double z) {
        Column c = new Column();
        macro.single(x, z, c.plates, c.macro);
        return MathUtil.smoothstep(0.3, 0.9, c.macro.v[Macro.CONTINENT]);
    }

    /** Whether a mountain may stand alone here: dry land, low and level. */
    private boolean lowland(double x, double z) {
        Column c = new Column();
        macro.single(x, z, c.plates, c.macro);
        double[] v = c.macro.v;
        return v[Macro.CONTINENT] > 0.25 && v[Macro.MOUNTAIN] < 25 && v[Macro.TABLELAND] < 0.05 && v[Macro.PLATEAU] < FOOT && v[Macro.VALLEY] < 0.5 && v[Macro.RIFT] < 0.1;
    }

    /** How much the push of the plates changes the kind of a range, beside chance (which gives about -0.5 to 0.5). */
    private static final double BY_PUSH = 0.16;

    /** How much likelier gentle mountains are here: near old chains and along the edges of high ones, not on the sunken plain before them. */
    private static double likely(double[] v) {
        return 0.12 * MathUtil.smoothstep(0, 0.3, v[Macro.OLD]) + 0.09 * v[Macro.APRON] - 0.08 * v[Macro.FORELAND] - 0.03;
    }

    /** How much gentle mountains are worn by water: see {@link Erosion}. */
    private static final double WEAR = 0.42;

    /** How much room there is for gentle mountains ({@link Downs}), 0..1: dry land without mountains of another kind. */
    private double open(double x, double z, double[] v, double mountain) {
        double o = MathUtil.smoothstep(0.16, 0.42, v[Macro.CONTINENT]) * (1 - MathUtil.smoothstep(2, 60, mountain)) * (1 - MathUtil.smoothstep(0.3, 0.95, v[Macro.APRON])) * (1 - MathUtil.smoothstep(0, 0.05, v[Macro.TABLELAND])) * (1 - MathUtil.smoothstep(0, 0.1, v[Macro.RIFT]));
        // (Down to a broad valley they sink from far off: cut short at its edge they ended in a wall.)
        if (o > 0) o *= MathUtil.smoothstep(0.03, 0.38, Math.abs(valleyNoise(x, z)));
        return o <= 0 ? 0 : o * massifs.away(x, z);
    }

    /** The top of a young volcano: bare rock, the lava runs down from it in tongues. In some craters it stands, level. */
    private double crater(int x, int z, double ground, Column out) {
        Volcanoes.State st = out.volcano;
        Volcanoes.Volcano v = st.volcano;
        double dx = x - v.x(), dz = z - v.z(), d = Math.sqrt(dx * dx + dz * dz) + 1;
        double tongues = detail.sample(2.7 * dx / d + 31.7 * v.i(), 2.7 * dz / d + d / 900 - 17.3 * v.j()) + 0.45 * detail.sample(x / 37.0 + 2.2, z / 37.0);
        out.ash = st.up + 0.24 * tongues > 0.4 + 0.5 * v.age();
        if (v.quiet() && st.inside < 1) out.ash = true;
        if (!v.lava() && !v.asleep() || st.inside >= 1) return ground;
        if (out.crater != v) {
            if (out.inner == null) out.inner = new Column();
            sampleBase((int) Math.floor(v.x()), (int) Math.floor(v.z()), out.inner);
            double floor = out.inner.height, low = floor;
            // (On the steep side of a range there is none: it stood on the lower side as a wall of twenty blocks.)
            for (int k = 0; k < 12; k++) {
                double a = k * Math.PI / 6;
                sampleBase((int) Math.floor(v.x() + 0.95 * v.rim() * Math.cos(a)), (int) Math.floor(v.z() + 0.95 * v.rim() * Math.sin(a)), out.inner);
                low = Math.min(low, out.inner.height + out.inner.hills);
            }
            // (Nor under the sea, where nobody would see it.)
            out.craterFloor = low < floor - 3 || floor < EngineSettings.SEA_LEVEL + 1 ? Double.NaN : Math.floor(floor) + 0.5;
            out.crater = v;
        }
        if (Double.isNaN(out.craterFloor)) return ground;
        // (With a ragged shore: as a circle the pool looked like a coin.)
        double pool = st.inside * (1 + 0.34 * detail.sample(1.4 * dx / d + 5.1 * v.i(), 1.4 * dz / d - 8.7 * v.j()) + 0.16 * detail.sample(x / 9.0 - 6.3, z / 9.0));
        out.lava = pool < 0.45 && v.lava();
        out.crusted = pool < 0.45 && !out.lava;
        out.ash = pool >= 0.45;
        if (!out.ash) return out.craterFloor;
        // (Down to the lava the crater is a funnel: where the ground lay higher, its shore was a wall.)
        double funnel = Math.min(ground, out.craterFloor + 1.5 + 45 * (pool - 0.45));
        return Math.max(MathUtil.lerp(MathUtil.smoothstep(0.55, 1, st.inside), funnel, ground), out.craterFloor + 1.2 + 5 * (pool - 0.45));
    }

    /** How deep water has cut into the side of a volcano, as steepness for {@link Valleys}: old ones are all ribs and gullies. */
    private static double coneSteep(Volcanoes.State st) {
        return st.volcano == null ? 0 : (0.13 + 0.42 * st.volcano.age()) * MathUtil.smoothstep(0.03, 0.3, st.up);
    }

    /**
     * The very crest of a range. Between the points of {@link Macro} it is round like a roll; young
     * high mountains end in a sharp edge, with peaks and gaps along it. How sharp differs from
     * massif to massif. Sets how close the crest is (1 on it) and what stands on it, as a share of
     * the height of the range.
     */
    private void summit(int x, int z, double steep, Column out) {
        double[] v = out.macro.v;
        double crest = v[Macro.CREST], top = crest * crest;
        top *= top;
        top *= 0.3 * top;
        double sharp = MathUtil.smoothstep(0.42, 0.7, crest) * MathUtil.smoothstep(70, 190, v[Macro.MOUNTAIN]) * (1 - MathUtil.smoothstep(0.1, 0.5, v[Macro.OLD]))
                * (1 - v[Macro.TABLELAND]) * (1 - gentle(v[Macro.KIND]))
                // (By a rift the sides flatten until nothing carves them any more: there the crest is round again, or a wall ran along that line.)
                * MathUtil.smoothstep(Valleys.LEAST, 3 * Valleys.LEAST, steep);
        sharp /= broad;
        if (sharp > 0) {
            double px = x + 17 * warp.sample(x / 97.0 + 4.1, z / 97.0) + 6 * warp.sample(x / 34.0, z / 34.0 + 8.3);
            double pz = z + 17 * warp.sample(x / 97.0 - 9.6, z / 97.0 + 2.2) + 6 * warp.sample(x / 34.0 + 5.7, z / 34.0);
            double wide = Math.max(78, 0.34 * v[Macro.MOUNTAIN]) * broad;
            double main = Math.exp(-macro.distance(0, px, pz, out.macro) / wide);
            double side = crest * crest * Math.exp(-macro.distance(1, px, pz, out.macro) / (0.72 * wide));
            // Valleys end short of the edge, so that it is not cut to pieces. (Where the range
            // comes down to a great valley they may: a wall as thin as a needle would be left.)
            crest += (1 - crest) * sharp * MathUtil.smoothstep(0.62, 0.86, crest) * Math.max(main, 0.5 * side);
            sharp *= MathUtil.lerp(v[Macro.ICE], 0.55, 1) * (0.75 + 0.25 * MathUtil.smoothstep(-0.3, 0.2, mountains.fbm(x - 12_000, z + 44_000, 1.0 / 2600, 2)));
            double peak = 0.4 + 0.95 * MathUtil.smoothstep(-0.32, 0.42, mountains.fbm(x + 2900, z - 7300, 1 / (330 * broad), 2));
            top = MathUtil.lerp(sharp, top, Math.max(0.26 * peak * main, 0.17 * (1.5 - 0.5 * peak) * side)) / broad;
        }
        // (The highest ranges end not far below the top of the world: a peak cut off there would be a table.)
        double room = (this.top - 63 - 130) / v[Macro.MOUNTAIN] - body(v[Macro.MOUNTAIN]);
        if (room < 0.4) top *= Math.max(0.25, room / 0.4);
        out.crest = crest * v[Macro.FRONT];
        out.top = top;
    }

    /** How much of the height of a range is its broad body; the rest stands on the crest. Of the highest it is less, or no room would be left for peaks. */
    private static double body(double mountain) {
        return 0.9 - 0.12 * MathUtil.smoothstep(250, 480, mountain);
    }

    /** How much of the land {@link #shape} works out. */
    private static final int FULL = 0, BARE = 1, ROUGH = 2, MAP = 3, NODE = 4;

    /** The land at a column whose big shapes are already in out.macro. */
    private void shape(int x, int z, Column out, int how) {
        double[] v = out.macro.v;
        double c = v[Macro.CONTINENT], uplift = v[Macro.UPLIFT], rift = v[Macro.RIFT], foreland = v[Macro.FORELAND], high = v[Macro.HIGH];
        double valley = v[Macro.VALLEY], old = v[Macro.OLD], tableland = v[Macro.TABLELAND], steepCoast = v[Macro.STEEP_COAST];
        double mx = x + v[Macro.WARP_X], mz = z + v[Macro.WARP_Z], mountain = v[Macro.MOUNTAIN];
        if (Math.abs(c) < 0.05 && how != ROUGH) c += MathUtil.smoothstep(0.05, 0.025, Math.abs(c)) * Math.min(0.002, macro.slope(Macro.CONTINENT, x, z, out.macro)) * shoreLine(x, z, uplift);
        double base = MathUtil.curve(c, CONT_X, CONT_Y);
        // (Into each other over a stretch: at its outer end the floor by the shore lay a block or two off, which the slope of the sea made a wall.)
        if (c < 0 && c > -0.25) base = MathUtil.lerp(MathUtil.smoothstep(-0.2, -0.25, c), shoreFloor(x, z, c), base);
        double land = MathUtil.smoothstep(-0.04, 0.2, c);
        base += UPLAND * high * (1 - 0.7 * valley);
        double up = MathUtil.smoothstep(0, 1, uplift);
        double rugged = Math.max(up * (1 - 0.8 * tableland), 0.7 * old);

        // The land between is not level either: broad swells and hollows, a few thousand blocks wide.
        // The land rises towards the mountains before they begin.
        base += PIEDMONT * v[Macro.APRON] * (1 - up);
        double swell = (5 + 10 * high) * MathUtil.smoothstep(0.1, 0.6, c) * (1 - rugged) * v[Macro.SWELL];

        // Rifts: long valleys where plates pull apart; under the sea they become ridges.
        double riftH = (rift > 0.02 && land > 0 ? MathUtil.lerp(land, rift, sunken(x, z, rift)) : rift) * MathUtil.lerp(land, 25, -45);
        double noRift = 1 - MathUtil.smoothstep(0, 0.5, rift * land);

        // (The sides of a range are the steeper the higher it stands: see ranges.)
        // The rivers see the big valleys and find their way through them. The smaller ones and the
        // spurs between them stand back from the water like hills, see below.
        double steep = steepness(v, land, noRift), cut = 0;
        double peak = 0;
        if (how != ROUGH && how != MAP) peak = land * noRift * peaks(x, z, v, out.edge);
        else out.edge[0] = 0;
        boolean carved = steep > Valleys.LEAST && (how == FULL || how == BARE || how == NODE);
        if (carved) {
            summit(x, z, steep, out);
            out.crest = Math.max(out.crest, SPUR * out.edge[0]);
            cut = valleys.cut(0, Valleys.BIG, x, z, steep, out.crest, v[Macro.ICE], out.valleys);
        }

        volcanoes.at(x, z, how == FULL || how == NODE, out.volcano);
        double fire = out.volcano.part;
        if (fire > 0) {
            mountain *= 1 - UNDER * fire;
            cut *= 1 - fire;
        }

        // The very crest is narrow; further down the sides flatten out more and more.
        double narrow = v[Macro.CREST] * v[Macro.CREST];
        narrow *= narrow;
        double h = base + mountain * (body(mountain) + (1 - fire) * (carved ? out.top : 0.3 * narrow * narrow)) + (1 - fire) * peak + swell + riftH + out.volcano.lift;
        if (tableland > 0) {
            double top = base + 0.36 * s.mountainHeight() + 14 * v[Macro.SWELL];
            h = MathUtil.lerp(tableland, h, top + 0.12 * mountain);
        }
        h -= cut;

        // Plateaus: raised flat tables with steep edges, away from mountain cores.
        // Rarer and larger than plain noise blobs; edges vary from sheer cliffs to gentle slopes.
        double pn = v[Macro.PLATEAU];
        double plateau = 0;
        if (pn > FOOT) {
            // Edges are cut into spurs and side valleys, like real escarpments. All that bends them
            // is measured in blocks: where the noise is nearly level, the same amount of noise drew
            // a maze of little walls.
            double sheer = 0, ledges = 0;
            if (pn < 0.62) {
                double kind = 0.5 + 0.62 * plateaus.fbm(x + 6100, z - 2700, 1.0 / 1500, 2) + 0.5 * (0.5 - v[Macro.EDGE]);
                sheer = MathUtil.smoothstep(0.3, 0.5, kind);
                double block = how == ROUGH ? 0 : Math.min(0.0014, macro.slope(Macro.PLATEAU, x, z, out.macro))
                        * MathUtil.smoothstep(FOOT, 0.16, pn) * (1 - MathUtil.smoothstep(0.54, 0.62, pn));
                pn += 42 * block * plateaus.fbm(mx - 900, mz + 400, 1.0 / 520, 3);
                if (sheer > 0) {
                    // Ribs and gullies: a wall comes forward and draws back every few dozen blocks.
                    pn += block * sheer * (15 * plateaus.sample(x / 118.0 - 31.7, z / 118.0 + 8.4) + 6 * plateaus.sample(x / 41.0 + 12.9, z / 41.0 - 27.1));
                    ledges = MathUtil.smoothstep(0.02, 0.32, plateaus.sample(x / 1900.0 + 77.7, z / 1900.0 - 41.3));
                }
            }
            plateau = plateauSide(pn - 0.24, sheer, ledges, 0.15) * land * (1 - up) * (1 - 0.8 * valley);
            // Two levels of tables, like Orogeny: a second step rises on the biggest plateaus.
            double step2 = plateauSide(pn - 0.42, sheer, ledges, 0.08);
            double top = base + s.plateauHeight() * (v[Macro.TABLE_TOP] + 0.55 * step2) + 6 * plateaus.fbm(x, z, 1.0 / 250, 3);
            h = MathUtil.lerp(plateau, h, Math.max(h, top));
        }

        // Fine detail so nothing is perfectly smooth; less on beaches and seabeds, least on
        // shallow flats (no speckle of tiny islands).
        double fine = how == BARE || how == ROUGH ? 0 : (2.5 - 0.9 * up) * detail.fbm(x, z, 1.0 / 90, 3) * (0.3 + 0.7 * land);
        fine *= 0.3 + 0.7 * MathUtil.smoothstep(0, 5, Math.abs(h - EngineSettings.SEA_LEVEL + 0.5));
        // Hummocks and folds on the sides of the mountains, the steeper the more: smooth ones came down in even steps, like a staircase.
        if (mountain > 6 && (how == FULL || how == MAP || how == NODE)) {
            double lean = Math.min(0.9, macro.slope(Macro.MOUNTAIN, x, z, out.macro) + 0.8 * steep) * (1 - fire) * (1 - tableland) * MathUtil.smoothstep(6, 20, mountain);
            // (Mostly broad ones: strong ones of ten blocks lay side by side like drops on a pane.)
            if (lean > 0.03) fine += lean * (5.5 * detail.sample(x / 43.0 + 71.7, z / 43.0 - 33.4) + 2.4 * detail.sample(x / 21.0 - 19.2, z / 21.0 + 55.8) + 0.6 * detail.sample(x / 9.5 + 3.6, z / 9.5 - 14.1));
        }
        h += fine;
        out.detail = fine;

        h = MathUtil.softCap(h, this.top - 83, this.top - 12);
        // Fjords. (Not for the climate and for looking where one could be, see Fjords.)
        out.fjord = 999;
        if (how != ROUGH) {
            Fjords.Line[] near = fjords.near(x, z);
            if (near.length > 0) h = fjords.cut(x, z, h, near, out);
        }
        h = Math.max(h, bottom + 8);
        if (how == BARE) {
            out.height = h;
            return;
        }

        // Hills. Every area has its own character, from calm plains through rolling land to high
        // hills; at the feet of the mountains they are foothills, on their sides the spurs stand.
        double foot = Math.max(MathUtil.smoothstep(0.03, 0.4, uplift), v[Macro.APRON]);
        double size = s.hillHeight() / 60 * Math.max(MathUtil.curve(v[Macro.ROUGH], HILL_X, HILL_Y), Math.max(MathUtil.lerp(v[Macro.APRON], 66, 84) * foot, 56 * old));
        size *= (1 - 0.7 * valley) * (1 - 0.6 * tableland) * (1 - 0.9 * MathUtil.smoothstep(0.17, 0.4, steep)) * (1 - fire);
        // On some coasts the hills come right down to the sea and end in slopes and cliffs, on
        // others the land rises slowly.
        size *= MathUtil.smoothstep(0.004, MathUtil.lerp(steepCoast, 0.24, 0.06), c) * (1 - 0.7 * plateau);
        // None on the floors of rifts, which may lie under the sea.
        size *= noRift;
        if (size > 0.5 && how != ROUGH && how != NODE) {
            // Low hills are also smaller and closer together, or they would read as flat ground.
            // (Moved a few blocks here and there: on their smooth sides the steps ran side by side like a staircase. Level ground stays level that way.)
            // (High up they are calmer: every meadow there was a field of lumps.)
            double calm = 1 - CALM * MathUtil.smoothstep(45, 100, h - EngineSettings.SEA_LEVEL);
            double sx = 4.4 * detail.sample(x / 23.0 + 5.3, z / 23.0 - 9.7) + 1.7 * detail.sample(x / 9.0 - 2.4, z / 9.0 + 7.1), sz = 4.4 * detail.sample(x / 23.0 - 13.8, z / 23.0 + 1.9) + 1.7 * detail.sample(x / 9.0 + 8.8, z / 9.0 - 4.6);
            out.hills = size * v[Macro.HILL_TOPS] * hills(x, z, mx + calm * sx, mz + calm * sz, MathUtil.smoothstep(26, 64, size), 4);
        } else {
            out.hills = 0;
        }
        // Walls of rock. (Like hills they stand back from rivers and lakes.)
        double crag = how == ROUGH || how == NODE || mountain < 50 ? 0 : MathUtil.smoothstep(0.1, 0.26, v[Macro.KIND]) * MathUtil.smoothstep(50, 120, mountain) * (1 - fire);
        // (None on high plains: where the ground hardly climbs they were lone lumps.)
        // (Nor on the very crest, where they stood as a tower with a flat lid.)
        if (crag > 0) crag *= (1 - MathUtil.smoothstep(0.1, 0.5, tableland)) * (1 - 0.85 * MathUtil.smoothstep(0.7, 0.92, v[Macro.CREST])) * MathUtil.smoothstep(0.09, 0.2, macro.slope(Macro.MOUNTAIN, x, z, out.macro));
        if (crag > 0) out.hills += crag * crags(x, z, 0.3 * (h - base) + 0.7 * mountain * body(mountain));
        double alone = how == ROUGH ? 0 : (1 - fire) * massifs.at(x, z);
        out.alone = alone;
        if (alone > 0) {
            // (Its top is its own: no hills on a table.)
            out.hills = out.hills * (1 - 0.8 * MathUtil.smoothstep(0, 40, alone)) + alone;
            rugged = Math.max(rugged, 0.7 * MathUtil.smoothstep(2, 14, alone));
        }
        double down = how == ROUGH ? 0 : (1 - fire) * downs.at(x, z, open(x, z, v, mountain), likely(v));
        out.down = down;
        if (down > 0) {
            out.hills = out.hills * (1 - 0.7 * MathUtil.smoothstep(0, 40, down)) + down;
            // (Rain wears them like any mountain.)
            rugged = Math.max(rugged, WEAR * MathUtil.smoothstep(24, 70, down));
        }
        // Smaller spurs and gullies on the sides of the mountains, running straight down them.
        if (fire > 0) {
            steep = MathUtil.lerp(fire, steep, coneSteep(out.volcano));
            out.crest = MathUtil.lerp(fire, carved ? out.crest : v[Macro.CREST], out.volcano.up);
            rugged = Math.max(rugged, 0.7 * fire * MathUtil.smoothstep(0.02, 0.2, out.volcano.up));
            // An island of fire far out at sea has shores like any other.
            if (c < 0.1) c = MathUtil.lerp(MathUtil.smoothstep(0, 0.3, fire), c, Math.max(c, MathUtil.clamp((h - EngineSettings.SEA_LEVEL) / 400, -0.15, 0.1)));
        }
        if (steep > Valleys.LEAST && how == FULL) {
            // (None on the floors of glacier valleys, which are flat.)
            double most = 0, open = carved ? 1 - out.valleys.floor * (1 - fire) : 1;
            for (int q = Valleys.BIG; q < Valleys.SIZES; q++) most += Valleys.depth(q, steep) * (Valleys.MOST - Valleys.OUT);
            out.hills += open * (most - valleys.cut(Valleys.BIG, Valleys.SIZES, x, z, steep, out.crest, v[Macro.ICE], out.valleys));
        }
        // (No spurs inside a crater: the lava stood at the bottom of a well.)
        if (fire > 0 && out.volcano.volcano != null) out.hills *= MathUtil.smoothstep(0.75, 1.35, out.volcano.inside);
        // Where the glacier of a valley ended it left a bow of rubble across the floor.
        if (how == FULL && carved && out.valleys.deep > 0.4 && fire == 0) {
            double end = (v[Macro.ICE] + 0.09 * out.valleys.deep - 0.4 + 0.03 * detail.sample(x / 83.0 + 6.6, z / 83.0)) / 0.05;
            if (Math.abs(end) < 1) out.hills += (6 + 4 * detail.sample(x / 41.0, z / 41.0 - 3.5)) * MathUtil.bump(end) * MathUtil.smoothstep(0.4, 0.7, out.valleys.deep)
                    * MathUtil.smoothstep(Valleys.LEAST, 0.045, steep);
        }
        if (out.fjord < 160) {
            // (No hills in the water or on the foot of the walls; the water there is the sea.)
            out.hills *= MathUtil.smoothstep(0, 160, out.fjord);
            c = Math.min(c, out.fjord < 0 ? Math.max(-0.12, 0.002 * out.fjord) : 0.0016 * out.fjord);
        }
        out.rolling = size;
        out.hillSize = size + 100 * steep + 0.4 * alone;
        out.rugged = rugged;

        out.height = h;
        out.continent = c;
        out.uplift = uplift;
        out.plateau = Math.max(plateau, tableland);
        out.rift = rift;
    }

    /** How much a massif is of the rounded kind, by {@link Macro#KIND}. */
    private static double gentle(double kind) {
        return MathUtil.smoothstep(-0.06, -0.26, kind);
    }

    /**
     * How much the side of a massif is raised to stand in walls with benches between them (Dolomites, Yosemite): the ground
     * climbs a good part of each storey at once and the rest slowly. A wall is high here and dies out there, comes forward in
     * ribs and draws back in bays.
     *
     * @param rise how high the side stands here over the land below it
     */
    private double crags(int x, int z, double rise) {
        double r = rise + 70 * mountains.fbm(x - 4000, z + 9000, 1.0 / 2600, 1) + 34 * mountains.fbm(x + 6000, z - 1000, 1.0 / 420, 2)
                + 5 * detail.sample(x / 61.0 + 8.8, z / 61.0 - 3.1) + 2 * detail.sample(x / 23.0 - 6.7, z / 23.0 + 2.4);
        double q = r / STOREY + 0.4, f = q - Math.floor(q);
        // (The first storey is the foot: no walls right on the plain.)
        if (q < 1) return 0;
        double wall = MathUtil.clamp(0.42 + 0.95 * mountains.fbm(x - 17_000, z - 8000, 1.0 / 640, 2), 0.08, 0.72);
        // (Sheer here, further on a steep side.)
        double steep = WALL + 0.24 * MathUtil.smoothstep(-0.05, 0.32, mountains.fbm(x + 21_000, z - 33_000, 1.0 / 780, 2));
        double up = f < steep ? wall * f / steep : wall + (1 - wall) * (f - steep) / (1 - steep);
        return STOREY * Math.max(0, up - f) * (1 - MathUtil.smoothstep(320, 470, rise));
    }

    /** Height of a wall with the bench on it, in blocks, and the share of the old slope that the wall takes. */
    private static final double STOREY = 140, WALL = 0.08;

    /**
     * How far the floor of a rift has sunk at (x, z), 0..1, where it would be {@code rift} if it bent down evenly: the land broke
     * into long blocks that slid down one below the other, each leaning back a little, with a scarp between two of them. In
     * places the scarps die out and the side goes down as a slope.
     */
    private double sunken(double x, double z, double rift) {
        double broken = MathUtil.smoothstep(-0.3, 0.05, plateaus.sample(x / 2100.0 - 15.3, z / 2100.0 + 63.9));
        if (broken == 0) return rift;
        double u = 3.2 * rift + 0.16 * plateaus.sample(x / 310.0 + 5.1, z / 310.0 - 8.8) * MathUtil.smoothstep(0.02, 0.15, rift);
        double k = Math.floor(u), part = u - k;
        // (Each block leans back: its surface rises a little towards the next scarp.)
        double step = k + MathUtil.smoothstep(0.44, 0.52, part) - 0.1 * StrictMath.sin(2 * Math.PI * part);
        return MathUtil.lerp(broken, rift, MathUtil.clamp(step / 3.2, 0, 1));
    }

    /** Where the ground first begins to rise towards a plateau, in units of the plateau noise. */
    private static final double FOOT = 0.09;

    /**
     * The side of a plateau, 0 on the land below it to 1 on its top. Real ones change along their
     * length, and so do these: a long hilly rise without any cliff (sheer 0); a wall over an apron
     * of spurs and scree (Drakensberg); or a stair of ledges (Putorana).
     *
     * @param q     place across the edge in units of the plateau noise (about 0.0012 a block), 0 at the foot of the wall
     * @param apron how far out the apron reaches
     */
    private static double plateauSide(double q, double sheer, double ledges, double apron) {
        if (q <= -apron) return 0;
        if (q >= 0.2) return 1;
        double gentle = MathUtil.smoothstep(-apron, 0.2, q);
        if (sheer <= 0) return gentle;
        double low = 0.32 - 0.04 * ledges, out = MathUtil.clamp((q + apron) / apron, 0, 1);
        double wall = low * out * out + (1 - low) * MathUtil.smoothstep(0, MathUtil.lerp(ledges, 0.03, 0.09), q);
        wall += ledges * 0.04 * Math.sin(2 * Math.PI * 3.6 * wall) * MathUtil.smoothstep(0, 0.12, wall * (1 - wall));
        return MathUtil.lerp(sheer, gentle, wall);
    }

    /**
     * Ridges of old mountains, 0..1, as the Urals show them from above: several long ridges side by
     * side along the belt with valleys between them. Each rises and dies out on its own, winds a
     * little, and has saddles. Gives the same as {@link #ranges}.
     */
    private void oldRidges(double x, double z, double mx, double mz, double axis, double[] out) {
        double q = axis / 960 + 0.55 * mountains.fbm(x - 21_000, z + 13_000, 1.0 / 2900, 2) + 0.35 * mountains.fbm(mx + 8000, mz, 1.0 / 900, 2);
        // Spurs and side valleys: the flanks run out and draw back every few hundred blocks.
        double flank = 1 - 2 * Math.abs(q - Math.floor(q + 0.5));
        q += 0.8 * flank * (1 - flank) * mountains.fbm(mx + 3000, mz - 6000, 1.0 / 420, 2);
        double k = Math.floor(q + 0.5), crest = 1 - 2 * Math.abs(q - k);
        double grow = MathUtil.smoothstep(-0.45, 0.3, mountains.fbm(x + 7919 * k, z - 3571 * k, 1.0 / 3300, 2));
        double saddle = 0.72 + 0.28 * mountains.ridged(mx - 5000, mz + 5000, 1.0 / 1100, 3);
        // Long gentle foot, steeper towards a narrow crest.
        out[1] = crest;
        out[0] = 0.14 + 0.86 * crest * (0.45 + 0.55 * crest) * (0.15 + 0.85 * grow) * saddle;
    }

    /** How many blocks the shoreline is moved out here: small bays and points of land. (The coast noise has nothing smaller than three hundred blocks, and the shore ran straight.) */
    private double shoreLine(int x, int z, double uplift) {
        // (Not below mountains: rivers are worked out without this line, and there it would leave steps beside them. On about half the other coasts bays of some two hundred blocks between points of land; the others stay calm.)
        double bays = MathUtil.smoothstep(-0.05, 0.3, shore.sample(x / 1100.0 + 71.6, z / 1100.0 + 18.3)) * (1 - MathUtil.smoothstep(0.02, 0.15, uplift));
        return 26 * bays * shore.sample(x / 215.0 - 63.8, z / 215.0 + 27.1) + 21 * shore.sample(x / 127.0 + 31.4, z / 127.0 - 8.2) + 9 * shore.sample(x / 51.0 - 5.5, z / 51.0 + 44.7) + 3 * shore.sample(x / 19.0 + 9.1, z / 19.0 + 2.6);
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

    /**
     * Hollows, ribs and ledges on the floor of the sea, none by the shore itself. (Where the side of a hill goes on below the
     * water it came down in even steps along the whole coast, like a staircase.)
     */
    private double seaBed(int x, int z, double y, Column out) {
        double c = out.continent, was = y;
        if (c < -0.03 && out.fjord > 40) y = MathUtil.lerp(MathUtil.smoothstep(40, 240, out.fjord), y, seaFloor.at(x, z, y, c));
        double deep = EngineSettings.SEA_LEVEL - 1 - y;
        if (deep <= 0.8 || c >= 0.02) return y - was;
        // (Plains of mud far out are smooth.)
        double much = MathUtil.smoothstep(0.8, 8, deep) * MathUtil.smoothstep(0.02, -0.06, c) * (y < 0 ? 1 - 0.8 * MathUtil.smoothstep(0, -20, y) * seaFloor.plain(x, z) : 1);
        double ribs = 8 * shore.fbm(x + 830, z - 1270, 1.0 / 105, 3) + 1.8 * detail.sample(x / 19.0 + 3.7, z / 19.0 - 12.9);
        // Ledges some seven blocks high, level on top and steep in front.
        double ledge = (y + ribs) / 7 + 1.2 * shore.sample(x / 230.0 - 14.2, z / 230.0 + 5.8), k = Math.floor(ledge);
        // (Never up to the surface: no islets.)
        return y - was + Math.min(0.6 * (deep - 0.8), much * (ribs + 7 * 0.6 * (k + MathUtil.smoothstep(0.25, 1, ledge - k) - ledge + 0.1)));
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
