package dev.tellus.engine;

/**
 * What a column is made of at its surface: the top block, the filler under it, and the water
 * over it. Pure Java, so the chunk generator and the preview renderer build the same columns.
 *
 * <p>Works on a grid of sampled columns (height, water top, kind, beach) with a one-column
 * border, so it can see the neighbours: slopes, water next door, falls.
 */
public final class Surface {
    private Surface() {}

    // Materials.
    public static final int GRASS = 0, DIRT = 1, SAND = 2, GRAVEL = 3, STONE = 4, SNOW = 5, CLAY = 6, MUD = 7,
            MOSSY = 8, COARSE = 9, COBBLE = 10, SANDSTONE = 11, RED_SAND = 12, PODZOL = 13, PACKED_ICE = 14,
            ANDESITE = 15, GRANITE = 16, DIORITE = 17, CALCITE = 18, TUFF = 19, TERRACOTTA = 20,
            ORANGE_TERRACOTTA = 21, YELLOW_TERRACOTTA = 22, WHITE_TERRACOTTA = 23, GRAY_TERRACOTTA = 24,
            RED_TERRACOTTA = 25, BROWN_TERRACOTTA = 26, MOSS = 27, ROOTED = 28, PACKED_MUD = 29;
    // What lies under the filler, down to strataDepth.
    private static final int PLAIN = 0, BANDS = 1, ROCK = 2, SAND_ROCK = 3;
    // Water plants on beds.
    public static final int NO_PLANT = 0, SEAGRASS = 1, TALL_SEAGRASS = 2, LILY_PAD = 3;

    // Kinds of water a column belongs to.
    public static final byte LAND = 0, STREAM = 1, RIVER = 2, LAKE = 3, DELTA = 4, MARSH = 5, BROOK = 6, DRY_BED = 7, SHORE = 8, SALT = 9, DAMP = 10,
            BAR = 11, EDGE = 12, DRY_SIDE = 13, DRY_BIG = 14, HIGH_EDGE = 15, CUT = 16, SCAR = 17, ROCKS = 18, SOFT = 19;

    /** River width from which a river counts as big (sandy bed, sandy banks). */
    public static final double BIG_RIVER = 14;

    /** Narrower water is a brook, with a bed made of what lies around it. */
    static final double BROOK_WIDTH = 2.9;

    public static byte kind(TerrainEngine.Column c) {
        return c.lake ? LAKE : c.flood ? MARSH : c.offshore ? LAND : c.delta ? DELTA : c.dryBed ? c.bank != 0 ? c.bank : DRY_BED : c.salt && c.riverWidth <= 0 ? SALT : c.shore ? SHORE
                : c.bank == ROCKS && c.waterTop <= Math.floor(c.height) ? ROCKS : c.riverWidth >= BIG_RIVER ? RIVER : c.riverWidth >= BROOK_WIDTH ? STREAM : c.riverWidth > 0 ? BROOK : c.bank != 0 ? c.bank : c.damp ? DAMP : LAND;
    }

    /** For {@link TerrainEngine.Column#beach}: grass, forest or rock down to the water. */
    static final double NO_BEACH = -1;

    /** Where hills this high come down to the sea, the shore is rock and gravel instead of sand. */
    static final double ROCKY_COAST = 7;

    /** Low land right by the sea: sand, and the beach biome. */
    public static boolean isBeach(TerrainEngine.Column c) {
        return c.height < EngineSettings.SEA_LEVEL + 3 && c.continent < c.beach && !c.delta;
    }

    /** One decided column. */
    public static final class Result {
        /** Top solid block, and the water surface over it (no water when not above top). */
        public int top, waterTop;
        /** Falling water from waterTop + 1 up to pour - 1, flowing water at pour; none if pour <= waterTop. */
        public int pour;
        public int topBlock, filler, fillerDepth;
        /** Layers under the filler (see {@link Surface#below}) and how deep they go under the top. */
        int strata, strataDepth;
        /** Per-column random bits (also used for bedrock). */
        public long rnd;
        /** A water plant standing on the bed: NO_PLANT, SEAGRASS or TALL_SEAGRASS. */
        public int plant;
    }

    /** Smooth value noise in 0..1 with features about one unit across. */
    public static double blob(long salt, double x, double z) {
        int ix = (int) Math.floor(x), iz = (int) Math.floor(z);
        double fx = x - ix, fz = z - iz;
        fx = fx * fx * (3 - 2 * fx);
        fz = fz * fz * (3 - 2 * fz);
        double a = Hash.unit(Hash.cell(salt, ix, iz)), b = Hash.unit(Hash.cell(salt, ix + 1, iz));
        double c = Hash.unit(Hash.cell(salt, ix, iz + 1)), d = Hash.unit(Hash.cell(salt, ix + 1, iz + 1));
        double top = a + (b - a) * fx, bottom = c + (d - c) * fx;
        return top + (bottom - top) * fz;
    }

    /** Patches of irregular shape and mixed size (not squares), 0..1. */
    static double patches(long salt, int x, int z) {
        return 0.65 * blob(salt, x / 7.0, z / 7.0) + 0.35 * blob(salt + 1, x / 2.5, z / 2.5);
    }

    /** No layer goes deeper than this under the top. */
    public static final int MAX_LAYERS = 90;

    /** Material of the decided column r at height y below its top. Plain stone goes on for ever. */
    public static int below(Result r, int x, int z, int y) {
        int d = r.top - y;
        if (d < r.fillerDepth) return r.filler;
        if (d >= r.strataDepth) return STONE;
        return r.strata == BANDS ? band(x, z, y) : r.strata == ROCK ? rock(x, z, y) : SANDSTONE;
    }

    /** Level bands of coloured clay, the same over a whole badlands. */
    static int band(int x, int z, int y) {
        int layer = Math.floorMod(y + (int) (7 * blob(0xBA2D5L, x / 140.0, z / 140.0)), 64);
        double u = Hash.unit(Hash.cell(0xBA2D6L, layer, layer >> 2));
        return u < 0.40 ? TERRACOTTA : u < 0.62 ? ORANGE_TERRACOTTA : u < 0.71 ? YELLOW_TERRACOTTA
                : u < 0.79 ? BROWN_TERRACOTTA : u < 0.88 ? RED_TERRACOTTA : u < 0.95 ? WHITE_TERRACOTTA : GRAY_TERRACOTTA;
    }

    /** Bare rock: stone with gently tilted layers of another kind, which one depends on the region. */
    static int rock(int x, int z, int y) {
        int layer = (int) Math.floor((y + 14 * blob(0x20C4L, x / 160.0, z / 160.0)) / 3.0);
        long own = Hash.cell(0x20C5L, layer, 0);
        double u = Hash.unit(own);
        if (u < 0.6) return STONE;
        // Every layer thins out and changes at places of its own: with one border for the whole
        // region all the stripes of a mountain ended on one vertical line.
        if (u < 0.62 + 0.3 * (blob(own, x / 130.0, z / 130.0) - 0.4)) return STONE;
        double region = blob(0x20C6L, x / 900.0, z / 900.0) + 0.3 * (Hash.unit(Hash.mix(own)) - 0.5);
        if (region < 0.38) return u < 0.85 ? ANDESITE : TUFF;
        if (region < 0.52) return u < 0.8 ? GRANITE : STONE;
        if (region < 0.6) return u < 0.64 ? CALCITE : u < 0.75 ? TUFF : ANDESITE;
        return u < 0.8 ? ANDESITE : STONE;
    }

    /**
     * Decides column k of the grid (stride = grid width) at world position (x, z). The grid
     * holds height, water top, kind, beach flag and biome ({@link Biomes}) of the sampled columns.
     */
    public static void decide(double[] h, int[] water, byte[] kind, boolean[] beach, byte[] biome, int k, int stride,
                              int x, int z, Result r) {
        int sea = EngineSettings.SEA_LEVEL;
        int top = (int) Math.floor(h[k]);
        double slope = Math.max(Math.abs(h[k + 1] - h[k - 1]), Math.abs(h[k + stride] - h[k - stride])) * 0.5;
        long rnd = Hash.cell(0x7E11A5L, x, z);
        // Patches of a few blocks, so beds and banks are not speckled.
        double v = patches(0x5ED1L, x, z);
        // The kind of loose ground changes along a river, not from block to block.
        double stretch = blob(0x5ED7L, x / 31.0, z / 31.0);
        int waterTop = water[k];
        boolean wet = waterTop > top;

        // Water from the neighbours: a higher wet neighbour pours into this column (a fall, or a
        // one-block rapid); a lower dry neighbour would let it spill.
        int pour = Integer.MIN_VALUE, nextWet = Integer.MIN_VALUE, nearKind = 0;
        boolean brook = true; // no other water next to it
        for (int q = 0; q < 4; q++) {
            int m = q == 0 ? k + 1 : q == 1 ? k - 1 : q == 2 ? k + stride : k - stride;
            if (water[m] <= (int) Math.floor(h[m])) continue;
            nextWet = Math.max(nextWet, water[m]);
            if (kind[m] != MARSH) nearKind = Math.max(nearKind, kind[m] == BROOK ? STREAM : kind[m]);
            brook &= kind[m] == BROOK;
            if (wet && water[m] > waterTop) pour = Math.max(pour, water[m]);
        }
        // A dry corner one or two blocks below the water next to it is raised to the water line,
        // so a stream turning on a slope does not spill over its bank.
        if (!wet && nextWet > top && nextWet - top <= 2 && (kind[k] == LAND || kind[k] >= DRY_BED) && top >= sea) top = nextWet;
        // By the lip of a fall a column at the side can end up on the fall face, below the river
        // above it: it becomes rock at the water line, the side of the lip.
        boolean lipRock = false;
        if (!wet && nextWet - top > 2 && nextWet - top <= 16 && (nearKind == STREAM || nearKind == RIVER)
                && kind[k] != LAKE && top >= sea) {
            top = nextWet;
            lipRock = true;
        }

        int topBlock, filler, fillerDepth = 3 + (int) (rnd & 1);
        int b = biome[k], soaked = wet || slope > 1.6 && kind[k] != ROCKS ? -1 : kind[k] == BAR ? barSoil(b, v, stretch, rnd)
                : kind[k] == CUT ? cutSoil(b, v, rnd) : kind[k] == ROCKS ? fallRock(rnd) : kind[k] == SCAR ? scarSoil(b, rnd)
                : kind[k] == EDGE || kind[k] == HIGH_EDGE ? edgeSoil(b, v, stretch, top >= sea + 100, kind[k] == HIGH_EDGE) : kind[k] == DAMP && slope < 1.3 ? dampSoil(b, patches(0x5ED9L, x, z), stretch) : -1;
        boolean dryBed = kind[k] == DRY_BED || kind[k] == DRY_SIDE || kind[k] == DRY_BIG;
        int dry = -1;
        if (dryBed && !wet) {
            dry = dryBed(b, kind[k], x, z, v, stretch, rnd, top >= sea + 70);
            // A puddle left in the bed of a big river, where the ground around holds it.
            if (dry == MUD) {
                if (kind[k] == DRY_BIG && h[k + 1] >= top && h[k - 1] >= top && h[k + stride] >= top && h[k - stride] >= top) {
                    waterTop = top--;
                    wet = true;
                } else {
                    dry = PACKED_MUD;
                }
            }
        }
        r.strata = PLAIN;
        r.strataDepth = 0;
        if (wet) {
            int depth = waterTop - top;
            if (top < sea - 18) {
                topBlock = GRAVEL;
            } else if (dryBed) {
                topBlock = MUD;
            } else if (kind[k] == LAKE) {
                // Lake floors: sand and gravel by the shore, then clay, gravel, mud and sand.
                // (Mountain lakes have a stony edge.)
                boolean stony = top >= sea + 45 && !sandy(b);
                topBlock = depth <= 2 && stony ? (v < 0.62 ? GRAVEL : v < 0.74 ? STONE : SAND)
                        : depth <= 2 ? (v < 0.4 ? GRAVEL : SAND) : v < 0.38 ? CLAY : v < 0.58 ? GRAVEL : v < 0.66 ? MUD : SAND;
            } else if (kind[k] == RIVER) {
                // Big rivers: sandy, with gravel bars, clay in places and mud in the shallows.
                topBlock = v > 0.6 ? GRAVEL : v < 0.32 ? CLAY : depth <= 1 && v < 0.44 ? MUD : SAND;
            } else if (kind[k] == MARSH) {
                // Flooded grassland: mud, drowned soil and a little clay.
                topBlock = v < 0.42 ? MUD : v > 0.68 ? CLAY : DIRT;
            } else if (kind[k] == DELTA) {
                // Delta channels: silt; the shallow bays mostly sand.
                topBlock = v < 0.22 ? CLAY : SAND;
            } else if (kind[k] == STREAM) {
                // Streams: gravel, sandy where they slow down, coarse dirt in places.
                topBlock = pour > waterTop + 2 ? MOSSY : v > 0.63 ? SAND : v < 0.34 ? COARSE : GRAVEL;
            } else if (kind[k] == BROOK) {
                topBlock = pour > waterTop + 2 ? MOSSY : brookBed(b, v, stretch, top >= sea + 80 || slope > 0.7);
            } else {
                boolean cold = b == Biomes.COLD_OCEAN || b == Biomes.FROZEN_OCEAN || b == Biomes.STONY_SHORE;
                topBlock = top >= sea && (rnd & 6) != 0 || cold && v < 0.6 ? GRAVEL : SAND;
            }
            if ((kind[k] == STREAM || kind[k] == RIVER || kind[k] == BROOK && topBlock != MUD) && pour == Integer.MIN_VALUE && topBlock != MOSSY) {
                // Loose stones on the bed, and now and then a boulder standing on it.
                int roll = (int) ((rnd >>> 20) % 1000);
                int chance = kind[k] == RIVER ? 12 : top > sea + 80 ? 110 : 60;
                if (roll < chance) {
                    if (depth >= 2 && roll < chance / 3) top++;
                    topBlock = ((rnd >>> 40) & 1) == 0 ? COBBLE : MOSSY;
                }
            }
            filler = topBlock == STONE ? STONE : topBlock == CLAY || topBlock == MOSSY || topBlock == COBBLE || topBlock == COARSE ? GRAVEL : topBlock;
        } else if ((kind[k] == RIVER || kind[k] == STREAM) && top <= nextWet + 1) {
            // A bar in the river, just above the water: sand and gravel, no grass.
            topBlock = kind[k] == RIVER ? riverBar(v, stretch, rnd) : GRAVEL;
            filler = topBlock == SAND ? SAND : GRAVEL;
        } else if (kind[k] == RIVER && slope < 1.5 && top >= sea - 1) {
            // The back of a wide bar, away from the water: grass begins to grow over it.
            topBlock = 0.6 * blob(0xBA25L, x / 17.0, z / 17.0) + 0.4 * v > 0.6 ? GRASS : riverBar(v, stretch, rnd);
            filler = topBlock == GRASS ? DIRT : topBlock == SAND ? SAND : GRAVEL;
        } else if (dry >= 0) {
            // The bed of a stream that only runs after rain.
            topBlock = dry;
            filler = dry == COBBLE || dry == COARSE || dry == PACKED_MUD || dry == ANDESITE ? GRAVEL : dry == GRASS ? DIRT : dry;
        } else if (kind[k] == SALT && slope < 1.1) {
            // The bed of a lake that dried up, or the edge of one without a way out: one white crust
            // of salt. Sand blows over it in drifts and bare clay shows, each in places of its own
            // (sorted by one noise they would lie around each other in rings).
            boolean drift = 0.62 * blob(0x5A17CL, x / 44.0, z / 44.0) + 0.38 * v > 0.64;
            boolean clay = 0.55 * blob(0x5A17DL, x / 15.0, z / 15.0) + 0.45 * patches(0x5A17EL, x, z) < 0.36;
            topBlock = drift ? (b == Biomes.BADLANDS || b == Biomes.WOODED_BADLANDS ? RED_SAND : SAND) : clay ? CLAY : CALCITE;
            filler = topBlock == CALCITE ? CLAY : topBlock;
        } else if (kind[k] == SHORE && (slope > 1 || v > 0.33) && beachStones(b)) {
            // Along a mountain lake: pebbles washed out by the waves, rock where it is steep, here
            // and there grass down to the water.
            topBlock = slope > 1 ? rock(x, z, top) : (rnd >>> 20) % 100 < 3 ? COBBLE : stretch < 0.3 && v < 0.6 && b != Biomes.DESERT ? COARSE : GRAVEL;
            filler = slope > 1 ? STONE : topBlock == COARSE ? DIRT : GRAVEL;
        } else if (kind[k] == DELTA) {
            // Delta islands: low marsh of grass and mud.
            topBlock = v < 0.27 ? MUD : GRASS;
            filler = topBlock == MUD ? MUD : DIRT;
        } else if (beach[k] && top <= sea + 2 && slope < 1.2) {
            // Beaches: only right by the sea. Sand, or pebbles and rock under a steep coast.
            topBlock = b != Biomes.STONY_SHORE ? SAND : v < 0.5 ? GRAVEL : v < 0.72 ? STONE : COBBLE;
            filler = topBlock == SAND ? SAND : GRAVEL;
        } else if (lipRock) {
            topBlock = STONE;
            filler = STONE;
            fillerDepth = 0;
        } else if (soaked >= 0) {
            topBlock = soaked;
            filler = soaked == CLAY || soaked == GRAVEL || soaked == SAND || soaked == RED_SAND ? soaked : kind[k] == ROCKS ? STONE : soaked == COBBLE || soaked == MOSSY ? GRAVEL : DIRT;
        } else if (nearKind != LAND && kind[k] != EDGE && kind[k] != HIGH_EDGE && kind[k] != BAR && kind[k] != CUT && kind[k] != SCAR && top <= nextWet && !sandy(b) && b != Biomes.SWAMP && b != Biomes.MANGROVE
                && v > (brook ? 0.68 : nearKind == STREAM ? 0.5 : 0.4)) {
            // Bare places on the banks, level with the water (a strip of gravel on top of a bank
            // looked like a kerb), one material per stretch: sand by lakes and big rivers,
            // gravel or bare soil by streams. A brook has grass right up to the water, almost
            // everywhere. (Desert banks are the sand that is there anyway.)
            // (Around lakes it changes along the shore: sand, pebbles, bare soil.)
            topBlock = nearKind == LAKE ? (stretch < 0.36 ? COARSE : stretch < 0.56 ? GRAVEL : SAND) : !brook && nearKind != STREAM ? SAND : stretch < 0.42 ? COARSE : GRAVEL;
            filler = topBlock == COARSE ? DIRT : topBlock;
        } else {
            topBlock = ground(b, kind[k] == SOFT && slope < 2.8 ? 0.5 * slope : slope, v, x, z, top, r);
            // (The bank of a river in the desert is the sand it cut into, not a kerb of sandstone.)
            if (topBlock == SANDSTONE && nearKind != LAND && top <= nextWet + 3) topBlock = v < 0.62 ? SAND : v < 0.8 ? PACKED_MUD : COARSE;
            filler = topBlock == GRASS || topBlock == PODZOL || topBlock == COARSE ? DIRT : topBlock;
            if (r.strata == ROCK || r.strata == BANDS && topBlock != RED_SAND && filler != DIRT) fillerDepth = 0;
        }
        // Water plants in patches on soft beds of rivers, lakes and deltas (the sea has its own).
        r.plant = NO_PLANT;
        if (wet && kind[k] != LAND && pour == Integer.MIN_VALUE && waterTop - top >= 2 && top >= sea - 14
                && topBlock != COBBLE && topBlock != MOSSY && topBlock != STONE) {
            double g = blob(0x6EA55L, x / 6.0, z / 6.0);
            int roll = (int) ((rnd >>> 30) % 100);
            if (g > 0.58 && roll < (topBlock == GRAVEL || topBlock == COARSE ? 25 : 55)) {
                r.plant = waterTop - top >= 3 && roll < 15 ? TALL_SEAGRASS : SEAGRASS;
            }
        }
        if (wet && kind[k] == MARSH && pour == Integer.MIN_VALUE && b != Biomes.TAIGA && !Biomes.snowy(b)
                && blob(0x11E1L, x / 9.0, z / 9.0) > 0.5 && (rnd >>> 30) % 100 < 16) {
            r.plant = LILY_PAD;
        }
        r.top = top;
        r.waterTop = waterTop;
        r.pour = pour;
        r.topBlock = topBlock;
        r.filler = filler;
        r.fillerDepth = fillerDepth;
        r.rnd = rnd;
    }

    /** Biomes where the shore of a mountain lake is pebbles (elsewhere it is snow, mud or coloured clay). */
    private static boolean beachStones(int b) {
        return b != Biomes.SWAMP && b != Biomes.MANGROVE && b != Biomes.BADLANDS && b != Biomes.WOODED_BADLANDS;
    }

    /** Biomes whose ground is loose sand. */
    private static boolean sandy(int b) {
        return b == Biomes.DESERT || b == Biomes.BADLANDS || b == Biomes.WOODED_BADLANDS;
    }

    /**
     * What a river leaves on the inside of its bends: pebbles, sand or silt, by the country it comes
     * through; -1 where grass has grown over it.
     */
    private static int barSoil(int b, double v, double stretch, long rnd) {
        if (v > 0.8) return -1;
        int soil = barSoil(b, v, stretch);
        // (Washed pebbles: lighter than the gravel of the bed, all sorts of stone.)
        if (soil != GRAVEL || stretch < 0.42 || b == Biomes.DESERT) return soil;
        int pick = (int) (rnd >>> 9 & 15);
        return pick < 2 ? DIORITE : pick < 3 ? CALCITE : pick < 5 ? ANDESITE : GRAVEL;
    }

    /** Bars of a big river: sweeps of pebbles and of sand. */
    private static int riverBar(double v, double stretch, long rnd) {
        if (0.4 * v + 0.6 * stretch < 0.56) return SAND;
        int pick = (int) (rnd >>> 9 & 15);
        return pick < 1 ? DIORITE : pick < 3 ? ANDESITE : GRAVEL;
    }

    /** The foot of a bank the river cuts into: bare soil, stones and grass by turns. */
    private static int cutSoil(int b, double v, long rnd) {
        if (sandy(b) || v > 0.62) return -1;
        int pick = (int) (rnd >>> 9 & 15);
        return pick < 3 ? STONE : pick < 5 ? ANDESITE : pick < 7 ? COBBLE : pick < 11 ? COARSE : pick < 13 ? GRAVEL : pick < 14 ? MOSSY : -1;
    }

    /** Wet rock right by a waterfall, mossy in places. */
    private static int fallRock(long rnd) {
        int pick = (int) (rnd >>> 9 & 15);
        return pick < 6 ? STONE : pick < 9 ? ANDESITE : pick < 12 ? COBBLE : MOSSY;
    }

    /** Soil laid bare on the slope over a river. (No plain dirt: grass would grow over it in a day.) */
    private static int scarSoil(int b, long rnd) {
        if (sandy(b) || b == Biomes.SWAMP || b == Biomes.MANGROVE) return -1;
        int pick = (int) (rnd >>> 9 & 15);
        return pick < 11 ? COARSE : pick < 14 ? ROOTED : -1;
    }

    private static int barSoil(int b, double v, double stretch) {
        return switch (b) {
            case Biomes.DESERT -> v < 0.58 ? SAND : GRAVEL;
            case Biomes.BADLANDS, Biomes.WOODED_BADLANDS -> v < 0.58 ? RED_SAND : GRAVEL;
            case Biomes.SAVANNA, Biomes.SAVANNA_PLATEAU, Biomes.WINDSWEPT_SAVANNA -> v < 0.56 ? SAND : COARSE;
            case Biomes.SWAMP, Biomes.MANGROVE, Biomes.DARK_FOREST, Biomes.JUNGLE, Biomes.SPARSE_JUNGLE, Biomes.BAMBOO ->
                    stretch < 0.68 ? (v < 0.6 ? MUD : CLAY) : v < 0.5 ? SAND : MUD;
            case Biomes.PLAINS, Biomes.SUNFLOWER_PLAINS, Biomes.FOREST, Biomes.FLOWER_FOREST, Biomes.BIRCH_FOREST, Biomes.OLD_BIRCH, Biomes.CHERRY ->
                    stretch < 0.5 ? (v < 0.56 ? SAND : GRAVEL) : v < 0.6 ? GRAVEL : SAND;
            default -> v < 0.62 ? GRAVEL : v < 0.7 ? COBBLE : COARSE;
        };
    }

    /**
     * The ground right at the edge of a river, one kind of place after another along it: grass down
     * to the water, bare soil with roots, moss, mud, pebbles, by biome. -1 where it is the ground
     * of the biome. A bank that stands above the water is too dry for mud and clay: bare soil shows.
     */
    private static int edgeSoil(int b, double v, double stretch, boolean high, boolean above) {
        int soil = edgeSoil(b, v, stretch, high);
        return !above || soil != MUD && soil != CLAY ? soil : v < 0.3 ? ROOTED : v < 0.55 ? COARSE : -1;
    }

    private static int edgeSoil(int b, double v, double stretch, boolean high) {
        if (v > 0.74) return -1;
        boolean one = v < 0.5;
        if (high && !sandy(b)) return stretch < 0.35 ? -1 : stretch < 0.7 ? (one ? GRAVEL : COBBLE) : one ? MOSSY : GRAVEL;
        return switch (b) {
            case Biomes.PLAINS, Biomes.SUNFLOWER_PLAINS ->
                    stretch < 0.5 ? -1 : stretch < 0.64 ? (one ? MUD : ROOTED) : stretch < 0.8 ? (one ? COARSE : GRAVEL) : one ? CLAY : SAND;
            case Biomes.FOREST, Biomes.FLOWER_FOREST, Biomes.BIRCH_FOREST, Biomes.OLD_BIRCH, Biomes.CHERRY ->
                    stretch < 0.36 ? -1 : stretch < 0.52 ? (one ? ROOTED : MUD) : stretch < 0.68 ? (one ? MOSS : COARSE) : one ? GRAVEL : SAND;
            case Biomes.TAIGA, Biomes.OLD_SPRUCE, Biomes.OLD_PINE, Biomes.MONTANE_FOREST ->
                    stretch < 0.36 ? (one ? PODZOL : -1) : stretch < 0.6 ? (one ? MOSS : COARSE) : stretch < 0.72 ? ROOTED : one ? GRAVEL : MOSSY;
            case Biomes.SWAMP, Biomes.MANGROVE, Biomes.DARK_FOREST, Biomes.JUNGLE, Biomes.SPARSE_JUNGLE, Biomes.BAMBOO ->
                    stretch < 0.3 ? -1 : stretch < 0.62 ? (one ? MUD : ROOTED) : stretch < 0.8 ? MOSS : one ? CLAY : MUD;
            case Biomes.SAVANNA, Biomes.SAVANNA_PLATEAU, Biomes.WINDSWEPT_SAVANNA ->
                    stretch < 0.42 ? -1 : stretch < 0.68 ? (one ? COARSE : PACKED_MUD) : one ? SAND : CLAY;
            // (The only green in a desert is a strip by the water.)
            case Biomes.DESERT -> stretch < 0.5 ? GRASS : stretch < 0.7 ? -1 : one ? CLAY : PACKED_MUD;
            case Biomes.BADLANDS, Biomes.WOODED_BADLANDS -> stretch < 0.55 ? -1 : one ? COARSE : CLAY;
            case Biomes.ALPINE_MEADOW -> stretch < 0.45 ? -1 : one ? GRAVEL : COARSE;
            default -> stretch < 0.6 ? -1 : one ? GRAVEL : -1;
        };
    }

    /**
     * The bed of a river that dried up, by how long ago (one age for a whole river, from a noise as
     * large as a country). Young: cracked mud, gravel and stones, in a big one now and then a
     * puddle (MUD). Later sand and gravel; old ones are almost filled in by sand, or grown over by
     * grass where there is a little rain. -1 for the ground of the biome.
     */
    private static int dryBed(int b, byte kind, int x, int z, double v, double stretch, long rnd, boolean high) {
        double age = 0.85 * blob(0xD21A6EL, x / 1500.0, z / 1500.0) + 0.15 * blob(0xD21A6FL, x / 70.0, z / 70.0);
        boolean red = b == Biomes.BADLANDS || b == Biomes.WOODED_BADLANDS, grassy = !red && b != Biomes.DESERT;
        int sand = red ? RED_SAND : SAND, roll = (int) ((rnd >>> 20) % 1000);
        boolean side = kind == DRY_SIDE;
        // Stones: more in a big bed and in the mountains, fewer as they are buried.
        if (roll < (age < 0.62 ? (kind == DRY_BIG ? 45 : 22) : 8) + (high ? 60 : 0)) return high && (rnd >>> 41 & 1) == 0 ? ANDESITE : COBBLE;
        if (age < 0.4) {
            if (kind == DRY_BIG && blob(0xD21A70L, x / 5.0, z / 5.0) > 0.9 && blob(0xD21A71L, x / 60.0, z / 60.0) > 0.6) return MUD;
            if (side) return v < 0.34 ? PACKED_MUD : v < 0.62 ? COARSE : v < 0.72 ? GRAVEL : -1;
            return v < 0.4 ? PACKED_MUD : v < 0.66 ? GRAVEL : v < 0.76 ? COARSE : sand;
        }
        if (age < 0.62) {
            if (side) return v < 0.4 ? sand : v < 0.58 ? COARSE : -1;
            return v < 0.42 ? GRAVEL : v < 0.68 ? sand : v < 0.78 ? COARSE : PACKED_MUD;
        }
        if (side) return grassy || v > 0.4 ? -1 : COARSE;
        return grassy ? (v < 0.4 ? COARSE : v < 0.52 ? GRAVEL : -1) : v < 0.62 ? sand : v < 0.74 ? GRAVEL : COARSE;
    }

    /**
     * What shows here and there in the damp soil by the water, by how wet the country is: mud, roots
     * and moss in forests, a little bare soil in open grassland; -1 where the ground stays as it is.
     */
    private static int dampSoil(int b, double u, double stretch) {
        return switch (b) {
            case Biomes.JUNGLE, Biomes.SPARSE_JUNGLE, Biomes.BAMBOO, Biomes.DARK_FOREST, Biomes.SWAMP ->
                    u < 0.34 ? MUD : u > 0.66 ? MOSS : -1;
            case Biomes.FOREST, Biomes.FLOWER_FOREST, Biomes.BIRCH_FOREST, Biomes.OLD_BIRCH, Biomes.CHERRY, Biomes.TAIGA,
                 Biomes.OLD_SPRUCE, Biomes.OLD_PINE, Biomes.MONTANE_FOREST ->
                    u < 0.3 ? (stretch < 0.42 ? MUD : stretch < 0.62 ? ROOTED : COARSE) : u > 0.7 ? MOSS : -1;
            case Biomes.PLAINS, Biomes.SUNFLOWER_PLAINS, Biomes.ALPINE_MEADOW ->
                    u < 0.24 && stretch > 0.5 ? COARSE : -1;
            case Biomes.SAVANNA, Biomes.SAVANNA_PLATEAU -> u < 0.27 ? CLAY : u > 0.73 ? COARSE : -1;
            default -> -1;
        };
    }

    /** What the bed of a brook is made of: the soil around it, washed out; bare rock on mountains. */
    private static int brookBed(int b, double v, double stretch, boolean rocky) {
        switch (b) {
            case Biomes.SWAMP, Biomes.MANGROVE -> {
                return v < 0.55 ? MUD : v < 0.75 ? DIRT : CLAY;
            }
            case Biomes.BADLANDS, Biomes.WOODED_BADLANDS -> {
                return v < 0.6 ? RED_SAND : GRAVEL;
            }
            case Biomes.DESERT, Biomes.SAVANNA, Biomes.SAVANNA_PLATEAU -> {
                return v < 0.64 ? SAND : GRAVEL;
            }
            default -> {
                if (rocky) return v < 0.34 ? STONE : v < 0.46 ? COBBLE : v < 0.68 ? GRAVEL : MOSSY;
                return stretch < 0.4 ? (v < 0.55 ? DIRT : GRAVEL) : v < 0.68 ? GRAVEL : SAND;
            }
        }
    }

    /** Top block of dry land: by biome, and bare rock where it is too steep for soil. */
    private static int ground(int b, double slope, double v, int x, int z, int top, Result r) {
        double steep = slope + 0.5 * (v - 0.5); // ragged edges between rock and soil
        switch (b) {
            case Biomes.DESERT -> {
                r.strata = SAND_ROCK;
                r.strataDepth = 14 + (int) Math.min(40, 4 * slope);
                return steep > 1.05 ? SANDSTONE : SAND;
            }
            case Biomes.BADLANDS, Biomes.WOODED_BADLANDS -> {
                r.strata = BANDS;
                r.strataDepth = 70;
                if (steep > 0.75) return band(x, z, top);
                if (b == Biomes.BADLANDS) return RED_SAND;
                return v < 0.45 ? COARSE : GRASS;
            }
            default -> { }
        }
        boolean snow = b == Biomes.SNOWY_SLOPES || b == Biomes.FROZEN_PEAKS || b == Biomes.JAGGED_PEAKS;
        double limit = b == Biomes.STONY_PEAKS ? 0.3 : b == Biomes.JAGGED_PEAKS ? 0.95 : b == Biomes.ALPINE_MEADOW ? 1.05 : 1.45;
        if (steep > limit) {
            r.strata = ROCK;
            r.strataDepth = 6 + (int) Math.min(60, 3 * slope);
            // Loose stones on the gentler of the bare slopes.
            return b == Biomes.STONY_PEAKS && steep < 0.8 && v > 0.62 ? GRAVEL : rock(x, z, top);
        }
        if (snow) return b == Biomes.FROZEN_PEAKS && v < 0.3 ? PACKED_ICE : SNOW;
        // Soil thins out before the bare rock.
        if (steep > limit - 0.18 && v < 0.5) return b == Biomes.STONY_PEAKS || b == Biomes.ALPINE_MEADOW ? GRAVEL : COARSE;
        return switch (b) {
            case Biomes.STONY_PEAKS -> v < 0.4 ? GRAVEL : GRASS;
            case Biomes.ICE_SPIKES -> SNOW;
            case Biomes.OLD_SPRUCE, Biomes.OLD_PINE -> v < 0.5 ? PODZOL : v > 0.72 ? COARSE : GRASS;
            case Biomes.TAIGA, Biomes.MONTANE_FOREST -> v < 0.3 ? PODZOL : GRASS;
            case Biomes.BAMBOO -> v < 0.42 ? PODZOL : GRASS;
            case Biomes.SAVANNA, Biomes.SAVANNA_PLATEAU -> v < 0.27 ? COARSE : GRASS;
            case Biomes.WINDSWEPT_SAVANNA -> v < 0.3 ? STONE : v < 0.45 ? COARSE : GRASS;
            case Biomes.SWAMP -> v < 0.27 ? MUD : GRASS;
            case Biomes.MANGROVE -> MUD;
            default -> GRASS;
        };
    }
}
