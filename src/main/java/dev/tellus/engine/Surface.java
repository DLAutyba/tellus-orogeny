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
            RED_TERRACOTTA = 25, BROWN_TERRACOTTA = 26, MOSS = 27, ROOTED = 28, PACKED_MUD = 29,
            BASALT = 30, SMOOTH_BASALT = 31, MAGMA = 32, LAVA = 33, SLATE = 34;
    // What lies under the filler, down to strataDepth.
    private static final int PLAIN = 0, BANDS = 1, ROCK = 2, SAND_ROCK = 3, WET_ROCK = 4;
    // Water plants on beds.
    public static final int NO_PLANT = 0, SEAGRASS = 1, TALL_SEAGRASS = 2, LILY_PAD = 3;

    // Kinds of water a column belongs to.
    public static final byte LAND = 0, STREAM = 1, RIVER = 2, LAKE = 3, DELTA = 4, MARSH = 5, BROOK = 6, DRY_BED = 7, SHORE = 8, SALT = 9, DAMP = 10,
            BAR = 11, EDGE = 12, DRY_SIDE = 13, DRY_BIG = 14, HIGH_EDGE = 15, CUT = 16, SCAR = 17, ROCKS = 18, SOFT = 19, VERGE = 20, SCREE = 21, ASH = 22, CRATER = 23, EARTH = 24, DUNE = 25, CRAG = 26, OOZE = 27, FACE = 28, WASH = 29, SOIL = 30, CRUST = 31;

    /** River width from which a river counts as big (sandy bed, sandy banks). */
    public static final double BIG_RIVER = 14;

    /** Narrower water is a brook, with a bed made of what lies around it. */
    static final double BROOK_WIDTH = 8;

    public static byte kind(TerrainEngine.Column c) {
        return c.lake ? LAKE : c.flood ? MARSH : c.offshore || c.silted ? LAND : c.delta ? DELTA : c.dryBed ? c.bank != 0 ? c.bank : DRY_BED : c.salt && c.riverWidth <= 0 ? SALT : c.shore ? SHORE
                : c.bank == ROCKS && c.waterTop <= Math.floor(c.height) ? c.bank : c.riverWidth >= BIG_RIVER ? RIVER : c.riverWidth >= BROOK_WIDTH ? STREAM : c.riverWidth > 0 ? BROOK : c.bank != 0 && c.bank != EARTH ? c.bank : c.damp ? DAMP : c.lava ? CRATER : c.crusted ? CRUST : c.ash ? ASH : c.scree ? SCREE : c.dune ? DUNE : c.bank;
    }

    /** How full the running water of a column is (the lower four bits, see {@link TerrainEngine.Column#slide}) how strong its current (the next four) and how coarse what it carries (the four above); below 0 in a canyon. */
    public static short running(TerrainEngine.Column c) {
        return (short) (c.slide | (int) MathUtil.clamp(c.power * 16, 0, 15) << 4 | (int) MathUtil.clamp(c.load * 16, 0, 15) << 8 | c.apron << 12 | (c.canyon ? 0x8000 : 0));
    }

    /** For {@link TerrainEngine.Column#beach}: grass, forest or rock down to the water. */
    static final double NO_BEACH = -1;

    /** Where hills this high come down to the sea, the shore is rock and gravel instead of sand. */
    static final double ROCKY_COAST = 7;

    /** Low land right by the sea: sand, and the beach biome. */
    public static boolean isBeach(TerrainEngine.Column c) {
        return c.height < c.beachTop && c.continent < c.beach && !c.delta;
    }

    /** One decided column. */
    public static final class Result {
        /** Top solid block, and the water surface over it (no water when not above top). */
        public int top, waterTop;
        /** Falling water from waterTop + 1 up to pour - 1, flowing water at pour; none if pour <= waterTop. */
        public int pour;
        /** How full that flowing water is, 1..7: a little less than the water it comes from. */
        public int edge;
        /** How full the top block of water is, 1..8: see {@link TerrainEngine.Column#slide}. */
        public int slide;
        /** Running water on top of that, 1..7, or 0: see {@link TerrainEngine.Column#apron}. */
        public int apron;
        public int topBlock, filler, fillerDepth;
        /** Layers under the filler (see {@link Surface#below}) and how deep they go under the top. */
        int strata, strataDepth;
        /** The highest step beside plain ground, 0 elsewhere. */
        double step;
        /** To be set before: see {@link TerrainEngine.Column#green}. */
        public double green;

        /** Whether this is the cliff by a waterfall. */
        public boolean cliff() {
            return strata == WET_ROCK;
        }

        /** How the layers of rock lie here (see {@link Strata#fold}); only where there is rock. */
        double fold;
        /** What is added to that in a canyon: see {@link Surface#family}. */
        double family;
        /** To be set before: how much lower the belts of a world of the usual height lie (see {@link TerrainEngine#usual}), 1 or less. */
        public double belts = 1;
        /** Per-column random bits (also used for bedrock). */
        public long rnd;
        /** A water plant standing on the bed: NO_PLANT, SEAGRASS or TALL_SEAGRASS. */
        public int plant;

        /** From this depth under the top on there is nothing but plain stone. */
        public int layers() {
            return Math.min(MAX_LAYERS + 1, Math.max(1, Math.max(fillerDepth, strataDepth)));
        }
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

    /** Larger stains of the ground about size blocks wide, 0..1, with edges that crumble. */
    private static double stains(long salt, int x, int z, double size) {
        return islands(salt, x, z, size) + 0.11 * (Hash.unit(Hash.cell(salt + 4, x, z)) - 0.5);
    }

    /** The same with whole edges: turned and bent so that none runs along the axes. */
    static double islands(long salt, double x, double z, double size) {
        double bend = 0.9 * size, near = 0.6 * size;
        double wx = x + bend * (blob(salt + 2, x / near, z / near) - 0.5), wz = z + bend * (blob(salt + 3, x / near, z / near) - 0.5);
        double fine = 0.27 * size;
        return 0.72 * blob(salt, (0.8 * wx + 0.6 * wz) / size, (0.8 * wz - 0.6 * wx) / size)
                + 0.28 * blob(salt + 1, (0.36 * x - 0.93 * z) / fine, (0.93 * x + 0.36 * z) / fine);
    }

    /**
     * Whether one of the tufts of dry country stands here. Each needs the water of the ground around it, so they
     * keep their distance and never grow together; {@code share} is how many of the places are taken.
     */
    private static boolean tuft(long salt, int x, int z, double share) {
        int cx = Math.floorDiv(x, 5), cz = Math.floorDiv(z, 5);
        for (int i = cx - 1; i <= cx + 1; i++) {
            for (int j = cz - 1; j <= cz + 1; j++) {
                long own = Hash.cell(salt, i, j);
                if (Hash.unit(own) >= share) continue;
                double size = Hash.unit(Hash.mix(own + 1)), dx = 5 * (i + 0.1 + 0.8 * Hash.unit(Hash.mix(own + 2))) - x - 0.5, dz = 5 * (j + 0.1 + 0.8 * Hash.unit(Hash.mix(own + 3))) - z - 0.5;
                if (dx * dx + dz * dz < MathUtil.sq(0.55 + 0.75 * size * size)) return true;
            }
        }
        return false;
    }

    /** No layer goes deeper than this under the top. */
    public static final int MAX_LAYERS = 90;

    /** Material of the decided column r at height y below its top. Plain stone goes on for ever. */
    public static int below(Result r, int x, int z, int y) {
        int d = r.top - y;
        if (d < r.fillerDepth) return r.filler;
        if (d >= r.strataDepth) return STONE;
        return r.strata == BANDS ? band(x, z, y) : r.strata == ROCK ? rock(x, z, y, r.fold) : r.strata == WET_ROCK ? wetRock(x, z, y, r.fold) : SANDSTONE;
    }

    /** Level bands of coloured clay, the same over a whole badlands. */
    static int band(int x, int z, int y) {
        int layer = Math.floorMod(y + (int) (7 * blob(0xBA2D5L, x / 140.0, z / 140.0)), 64);
        double u = Hash.unit(Hash.cell(0xBA2D6L, layer, layer >> 2));
        return u < 0.40 ? TERRACOTTA : u < 0.62 ? ORANGE_TERRACOTTA : u < 0.71 ? YELLOW_TERRACOTTA
                : u < 0.79 ? BROWN_TERRACOTTA : u < 0.88 ? RED_TERRACOTTA : u < 0.95 ? WHITE_TERRACOTTA : GRAY_TERRACOTTA;
    }

    /**
     * Bare rock, layer by layer (see {@link Strata}). Which kinds of stone a mountain is made of depends on
     * the region; the harder layers are the lighter ones, so that ledges stand out in colour, too.
     */
    static int rock(int x, int z, int y, double fold) {
        int family = (int) Math.floor(fold / FAMILY + 0.5);
        if (family > 0) return canyonRock(x, z, y, fold, family);
        // (The faces of the layers are uneven, and there one rock mixes into the other for a block or two.)
        double at = y + 0.5 + fold + 3.2 * (blob(0x20C8L, x / 7.0, z / 7.0) - 0.5) + 1.7 * (Hash.unit(Hash.cell(0x20C9L + y, x, z)) - 0.5), hard = Strata.hard(at);
        long own = Hash.cell(0x20C5L, Strata.layer(at), 0);
        if (hard < 0.35) {
            // Some of the soft ones are dark slate, in the hollows between the ledges. They thin out, too.
            if (Hash.unit(Hash.mix(own + 3)) > 0.42) return worn(x, z, y, at);
            double dark = 4 * (blob(own + 2, x / 120.0, z / 120.0) + 0.35 * blob(own + 3, x / 27.0, z / 27.0) - 0.55) - 1 + Strata.inside(at);
            return dark < 0 ? worn(x, z, y, at) : dark < 0.8 + 0.6 * (blob(0x20D7L, (x + y) / 6.0, (z - y) / 6.0) - 0.5) ? TUFF : SLATE;
        }
        // (Every layer changes at a place of its own. All at one place they ended in an upright line down the wall.)
        double u = Hash.unit(own), region = blob(0x20C6L, x / 900.0, z / 900.0) + 0.12 * (Hash.unit(Hash.mix(own)) - 0.5);
        // No layer goes all through a massif: it thins out to both sides and ends as a wedge in plain stone.
        double much = 5 * (blob(own, x / 110.0, z / 110.0) + 0.3 * blob(own + 1, x / 31.0, z / 31.0) - 0.5);
        much = Math.min(much, 25 * Math.min(Math.abs(region - 0.38), Math.min(Math.abs(region - 0.49), Math.abs(region - 0.64))));
        if (1 - Strata.inside(at) > much) return worn(x, z, y, at);
        // (Mostly greys close to each other. Red and white ones are few, or the wall is a striped cloth.)
        // (And the white ones lie in pieces: whole, one ran along a cliff by the sea like a painted line.)
        // (Red or white is the layer itself, not the region: else one went on as the other at the same height.)
        int m = STONE;
        if (region < 0.38) m = hard > 0.7 ? ANDESITE : u < 0.4 ? TUFF : STONE;
        else if (region < 0.49) m = hard > 0.75 ? u < 0.25 ? GRANITE : ANDESITE : STONE;
        else if (region < 0.64) m = hard > 0.75 ? u < 0.25 ? STONE : u < 0.4 ? blob(own + 4, (x + 0.4 * y) / 11.0, z / 11.0) > 0.6 ? CALCITE : ANDESITE : u < 0.65 ? DIORITE : ANDESITE : hard > 0.5 && u < 0.5 ? ANDESITE : STONE;
        else m = hard > 0.88 && u > 0.6 ? DIORITE : hard > 0.55 ? ANDESITE : STONE;
        return m == STONE ? worn(x, z, y, at) : m;
    }

    /** So far apart lie the layers of one kind of canyon from those of the next (a multiple of what {@link Strata} repeats after). */
    private static final double FAMILY = 16384;

    /**
     * What to add to the fold of the layers at a place in a canyon, so that {@link #rock} gives the rock that suits its biome: sandstone in dry
     * country, dark slate in cold and wet woods, pale rock under high meadows and light woods, and else the grey of the mountains (0).
     * (Deserts and badlands have layers of their own.)
     */
    static double family(int biome) {
        return FAMILY * switch (biome) {
            case Biomes.SAVANNA, Biomes.SAVANNA_PLATEAU, Biomes.WINDSWEPT_SAVANNA, Biomes.SEMI_DESERT, Biomes.STEPPE, Biomes.DRY_RIVER -> 3;
            case Biomes.TAIGA, Biomes.OLD_SPRUCE, Biomes.OLD_PINE, Biomes.SNOWY_TAIGA, Biomes.DARK_FOREST, Biomes.SWAMP, Biomes.MANGROVE, Biomes.JUNGLE,
                 Biomes.SPARSE_JUNGLE, Biomes.BAMBOO, Biomes.TAIGA_RIVER, Biomes.DARK_RIVER, Biomes.JUNGLE_RIVER -> 1;
            case Biomes.ALPINE_MEADOW, Biomes.MEADOW_STEPPE, Biomes.WET_MEADOW, Biomes.CHERRY, Biomes.BIRCH_FOREST, Biomes.OLD_BIRCH, Biomes.FLOWER_FOREST -> 2;
            default -> 0;
        };
    }

    /** The rock of such a canyon: two or three tones close to each other, the harder layers the lighter ones. */
    private static int canyonRock(int x, int z, int y, double fold, int family) {
        double at = y + 0.5 + fold + 2.4 * (blob(0x20C8L, x / 7.0, z / 7.0) - 0.5) + 1.2 * (Hash.unit(Hash.cell(0x20C9L + y, x, z)) - 0.5), hard = Strata.hard(at);
        double u = Hash.unit(Hash.cell(0x60A3L, Strata.layer(at), family)), spot = blob(0x60A4L, (x + 0.5 * y) / 9.0, (z - 0.4 * y) / 9.0);
        if (family == 1) return hard > 0.5 ? spot > 0.7 ? STONE : TUFF : spot > 0.62 ? TUFF : SLATE;
        // (Nothing but sandstone: with red rock in it it was a cake.)
        if (family == 3) return SANDSTONE;
        // (White only in spots of a hard layer here and there.)
        return hard > 0.5 ? spot > 0.72 && u < 0.35 ? CALCITE : spot > 0.55 ? DIORITE : ANDESITE : spot > 0.6 ? ANDESITE : STONE;
    }

    /**
     * Plain rock as weather leaves it: lighter where a piece broke off not long ago, dark streaks where water runs
     * down, broken stone in cracks. Every layer has a tone of its own, in broad fields of greys close to each other.
     */
    private static int worn(int x, int z, int y, double at) {
        double broad = blob(0x20D1L, (x + 0.45 * y) / 47, (z - 0.35 * y) / 47), spot = 0.66 * blob(0x20D2L, (x + 0.5 * y) / 13, (z - 0.4 * y) / 13) + 0.34 * blob(0x20D3L, (x - 0.6 * y) / 3.4, (z + 0.7 * y) / 3.4);
        double fresh = 0.5 + 0.6 * (spot - 0.5) + 0.6 * (broad - 0.5) + 0.34 * (Hash.unit(Hash.cell(0x20D6L, Strata.layer(at), 0)) - 0.5);
        // (From afar a mountainside is a few great patches, some pale and some dark. Without them it was one grey.)
        double tone = blob(0x20D7L, (x + 0.6 * y) / 88, (z - 0.5 * y) / 88) + 0.16 * (spot - 0.5);
        if (fresh > (tone > 0.6 ? 0.42 : tone < 0.4 ? 0.74 : 0.6)) return ANDESITE;
        double streak = 0.6 * blob(0x20D4L, x / 3.1, z / 3.1) + 0.4 * blob(0x20D5L, (x + z) / 13.0, y / 21.0);
        if (streak > (tone < 0.4 ? 0.42 : tone > 0.6 ? 0.74 : 0.67)) return TUFF;
        return fresh < 0.17 ? COBBLE : STONE;
    }

    /** The cliff by a waterfall: the same layers, the soft ones darker with wet, and moss in their hollows. */
    private static int wetRock(int x, int z, int y, double fold) {
        int m = rock(x, z, y, fold);
        if (m != STONE && m != TUFF && m != COBBLE || Strata.hard(y + 0.5 + fold) > 0.45) return m;
        return blob(0xFA13L + y, x / 4.0, z / 4.0) > 0.62 ? MOSSY : TUFF;
    }

    /**
     * The rock beside a waterfall: a single column of the pool between the falling water and the cliff belongs to the cliff,
     * or the fall stands out of its wall like a box. Its height, or a very low number where there is no such place.
     */
    static int shoulder(double[] h, int[] water, int k, int stride) {
        for (int q = 0; q < 8; q++) {
            int back = (q & 1) == 0 ? 1 : stride, side = (q & 1) == 0 ? stride : 1;
            if ((q & 2) != 0) back = -back;
            if ((q & 4) != 0) side = -side;
            int up = water[k + side + back];
            // (Beside it water falls that comes from behind.)
            if (up < water[k] + 3 || up <= Math.floor(h[k + side + back]) || water[k + side] != water[k] || water[k + side] <= Math.floor(h[k + side])) continue;
            int wall = (int) Math.floor(Math.min(h[k + back], h[k - side]));
            if (water[k + back] <= Math.floor(h[k + back]) && water[k - side] <= Math.floor(h[k - side]) && wall >= water[k] + 2) return Math.min(wall, up);
        }
        return Integer.MIN_VALUE;
    }

    /**
     * Decides column k of the grid (stride = grid width) at world position (x, z). The grid
     * holds height, water top, how that water runs ({@link #running}, or null), kind, beach flag and biome (that of the country around, for water:
     * {@link TerrainEngine.Column#country}) of the sampled columns.
     */
    public static void decide(double[] h, int[] water, short[] slide, byte[] kind, boolean[] beach, byte[] biome, int k, int stride,
                              int x, int z, Result r) {
        int sea = EngineSettings.SEA_LEVEL;
        int top = (int) Math.floor(h[k]);
        double slope = Math.max(Math.abs(h[k + 1] - h[k - 1]), Math.abs(h[k + stride] - h[k - stride])) * 0.5;
        long rnd = Hash.cell(0x7E11A5L, x, z);
        // Patches of a few blocks, so beds and banks are not speckled.
        double v = patches(0x5ED1L, x, z);
        // The kind of loose ground changes along a river, not from block to block.
        double stretch = blob(0x5ED7L, x / 31.0, z / 31.0);
        // One style of shore for about a hundred blocks of it; the next one mixes in over a few blocks. And smooth patches for what lies on beds and bars.
        // (Two sizes in each: one alone has straight borders along the grid it is made on.)
        double middle = blob(0x5EDEL, x / 9.0 + 0.4, z / 9.0 + 0.7);
        double style = blob(0x5EDCL, x / 105.0, z / 105.0) + 0.18 * (middle - 0.5) + 0.01 * (Hash.unit(rnd) - 0.5), soft = 0.7 * blob(0x5EDDL, x / 21.0, z / 21.0) + 0.3 * middle;
        boolean high = (h[k] - sea) * r.belts >= 100;
        double power = slide == null ? 0.35 : (slide[k] >> 4 & 15) / 15.0, load = slide == null ? 0.35 : (slide[k] >> 8 & 15) / 15.0;
        int waterTop = water[k];
        if (byRiver(kind[k])) top = smoothed(h, water, k, stride, top, waterTop);
        // (Under snow a river comes down by whole blocks of ice: flowing water never freezes, and each slide lay as a dark band across the ice.)
        boolean wet = waterTop > top, ice = Biomes.snowy(biome[k]);

        // Water from the neighbours: a higher wet neighbour pours into this column (a fall, or a
        // one-block rapid); a lower dry neighbour would let it spill.
        int pour = Integer.MIN_VALUE, edge = 8, nextWet = Integer.MIN_VALUE, nearKind = 0;
        for (int q = 0; q < 4; q++) {
            int m = q == 0 ? k + 1 : q == 1 ? k - 1 : q == 2 ? k + stride : k - stride;
            if (water[m] <= (int) Math.floor(h[m])) continue;
            nextWet = Math.max(nextWet, water[m]);
            if (kind[m] != MARSH) nearKind = Math.max(nearKind, kind[m] == BROOK ? STREAM : kind[m]);
            // (Not where that water has come down to this one as a slide.)
            if (wet && water[m] > waterTop && (water[m] > waterTop + 1 || !ice && (slide == null || (slide[m] & 15) == 8))) {
                int full = slide == null ? 8 : slide[m] & 15;
                edge = water[m] > pour ? full : water[m] == pour ? Math.max(edge, full) : edge;
                pour = Math.max(pour, water[m]);
            }
        }
        // No puddle and no islet of a single block by a river, nor notches and spikes of one in its banks.
        byte own = kind[k];
        // (Salt only where it is hot and dry: a white crust by a lake in the jungle was wrong.)
        if (own == SALT && !Biomes.salty(biome[k])) own = LAND;
        int rock = wet && pour == Integer.MIN_VALUE ? shoulder(h, water, k, stride) : Integer.MIN_VALUE;
        if (rock > waterTop) {
            top = rock;
            wet = false;
            own = ROCKS;
            nextWet = Integer.MIN_VALUE;
        }
        if (nextWet != Integer.MIN_VALUE || wet) {
            boolean river = own == RIVER || own == STREAM || own == BROOK || own == MARSH;
            int level = wet ? waterTop : nextWet, same = 0, dry = 0, land = Integer.MAX_VALUE;
            boolean lip = false;
            for (int q = 0; q < 4; q++) {
                int m = q == 0 ? k + 1 : q == 1 ? k - 1 : q == 2 ? k + stride : k - stride, t = (int) Math.floor(h[m]);
                // (Water that goes on under a hill is no bank: see TellusChunkGenerator. Under a hole in the roof stood a single block of grass.)
                if (water[m] <= t && !(water[m] == level && t > level + 4)) {
                    land = Math.min(land, t);
                    dry++;
                } else if (water[m] == level) same++;
                else if (wet && water[m] < level) lip = true;
            }
            // (Not at the edge of a step: a brook one block wide broke off there. Only in a nook of the bank: where the water of a river comes down a step, it left blocks of grass and stone standing in it.)
            if (wet && river && !lip && same <= 1 && nextWet <= waterTop && (waterTop - top <= 2 || dry == 3) && land >= waterTop && dry > 1) {
                slope = Math.min(slope, 0.6); // (the bed beside it is no cliff)
                top = waterTop;
                wet = false;
                own = LAND;
            } else if (!wet && same >= 3 && nearKind != LAKE && nearKind != LAND && nearKind < DRY_BED && top <= level + 1 && land >= level) {
                top = level - 1;
                waterTop = level;
                wet = true;
                if (!river) own = (byte) nearKind;
            }
        }
        // Where the water goes down a step its bed lies under the lower water as well: with one block of water over it, strips of
        // gravel looked out between the steps of every slope.
        if (wet && (own == RIVER || own == STREAM || own == BROOK)) {
            for (int q = 0; q < 4; q++) {
                int m = q == 0 ? k + 1 : q == 1 ? k - 1 : q == 2 ? k + stride : k - stride;
                if (water[m] > Math.floor(h[m]) && water[m] < waterTop && water[m] >= waterTop - 3) top = Math.min(top, water[m] - 1);
            }
        }
        // A dry corner one or two blocks below the water next to it is raised to the water line,
        // so a stream turning on a slope does not spill over its bank.
        if (!wet && nextWet > top && nextWet - top <= 2 && (own == LAND || own >= DRY_BED) && top >= sea) top = nextWet;
        // By the lip of a fall a column at the side can end up on the fall face, below the river
        // above it: it becomes rock at the water line, the side of the lip.
        boolean lipRock = false;
        if (!wet && nextWet - top > 2 && nextWet - top <= 16 && (nearKind == STREAM || nearKind == RIVER)
                && own != LAKE && top >= sea) {
            // (By a small fall of the banks' own earth: a single grey block stuck out there.)
            lipRock = nextWet - top > 5;
            if (!lipRock) slope = Math.min(slope, 0.5);
            top = nextWet;
        }

        boolean sandy = power < 0.62 && blob(0x5ECDL, x / 160.0 + 0.3, z / 160.0) < 0.4;
        r.family = slide != null && slide[k] < 0 ? family(biome[k]) : 0;
        int topBlock, filler, fillerDepth = 3 + (int) (rnd & 1);
        int b = biome[k], soaked = wet || slope > 1.6 && own != ROCKS && own != CRAG && own != FACE && own != ASH ? -1 : own == ASH ? ash(b, slope, v, soft, x, z, top) : own == CRATER ? lavaLake(x, z) : own == CRUST ? cooled(x, z) : own == BAR ? slope > 1.2 ? riverside(b, style, high, STRIP) : bar(b, style, high, power, sandy) // (no sand stays on the steep bank of a torrent)
                : own == CUT ? cutSoil(b, high, soft) : own == ROCKS ? fallRock(b, x, z, top, slope, rnd, r.family) : own == FACE ? !face(h, water, k, stride, top) ? -1 : sandy(b) ? rock(x, z, top, Strata.fold(x, z) + r.family) : ground(b, Math.min(slope, 0.6), v, x, z, top, r) : own == CRAG && !sandy(b) ? ledge(b, x, z, top, slope, v, r) : own == SCAR ? scarSoil(b, soft)
                : own == SCREE ? scree(b, x, z, slope, top - sea, soft) : own == EDGE ? rim(b, style, high, power, kind, k, stride, x, z, sandy) : own == HIGH_EDGE || own == VERGE ? verge(b, style, high, x, z) : own == WASH && slope < 1.6 && !brink(h, water, k, stride, top) ? wash(b, high, x, z) : own == SOIL && slope < 1.6 && !brink(h, water, k, stride, top) ? soil(b, high, x, z) : own == OOZE && slope < 1.3 && !brink(h, water, k, stride, top) ? ooze(b, x, z) : own == DAMP && slope < 1.3 ? dampSoil(b, blob(0x5ED9L, x / 9.0, z / 9.0), style) : -1;
        boolean dryBed = own == DRY_BED || own == DRY_SIDE || own == DRY_BIG;
        int dry = -1;
        if (dryBed && !wet) {
            dry = dryBed(b, own, x, z, v, stretch, rnd, top >= sea + 70);
            // A puddle left in the bed of a big river, where the ground around holds it.
            if (dry == MUD) {
                if (own == DRY_BIG && h[k + 1] >= top && h[k - 1] >= top && h[k + stride] >= top && h[k - stride] >= top) {
                    waterTop = top--;
                    wet = true;
                } else {
                    dry = PACKED_MUD;
                }
            }
        }
        r.strata = PLAIN;
        r.strataDepth = 0;
        boolean running = wet && slide != null && (slide[k] & 15) < 8;
        if (wet) {
            int depth = waterTop - top;
            // (Along the steep side of a pool the sand on its floor ended as if cut with a knife.)
            double ragged = 3 * (middle - 0.5) + 2.6 * (v - 0.5);
            // (The edge of the deep is no contour line.)
            if (top < sea - 18 || top < sea - 14 && top < sea - 23 + 9 * islands(0x5EF0L, x, z, 34)) {
                topBlock = own == LAKE || dryBed ? GRAVEL : seaBed(b, sea - top, slope, v, x, z, top, r);
            } else if (dryBed) {
                topBlock = MUD;
            } else if (own == LAKE) {
                // Lake floors go down in belts: what lies on the shore, then the bed, then fine mud and clay.
                topBlock = lakeBed(b, style, top >= sea + 45, depth, x, z);
            } else if (own == RIVER || own == STREAM || own == BROOK) {
                // (At the lip of a fall the water has long swept the bed bare: sand and gravel stood there four blocks thick on top of the wall.)
                boolean lip = Math.min(Math.min(h[k + 1], h[k - 1]), Math.min(h[k + stride], h[k - stride])) < top - 3;
                if (lip) fillerDepth = 0;
                topBlock = lip ? rock(x, z, top, Strata.fold(x, z) + r.family) : pour > waterTop + 2 ? underFall(x, z, top, soft) : bed(b, top, depth, power, load, soft, own == BROOK ? 2.4 : own == STREAM ? 4 : 5, x, z);
            } else if (own == MARSH) {
                    // Flooded grassland: mud and drowned soil.
                // (Elsewhere the mud thins out into the ground of the country: it went on far into the next one.)
                topBlock = wetland(b) ? soft < 0.5 ? MUD : DIRT : middle < 0.34 ? MUD : soft < 0.36 ? COARSE : DIRT;
            } else if (own == DELTA) {
                // Delta channels: silt; the shallow bays mostly sand.
                topBlock = v < 0.22 ? CLAY : SAND;
            } else {
                topBlock = top >= sea && (rnd & 6) != 0 ? GRAVEL : seaBed(b, sea - top, slope, v, x, z, top, r);
            }
            filler = topBlock == STONE ? STONE : topBlock == CLAY || topBlock == MOSSY || topBlock == COBBLE || topBlock == COARSE ? GRAVEL : topBlock;
        } else if (own == STREAM && top <= nextWet + 1 || own == RIVER && (top <= nextWet + 1 || slope < 1.5 && top >= sea - 1)) {
            // A bar in the river: sand or gravel as far as it lies level with the water, and the ground of the country where it is higher.
            // (Patches of soil, sand and grass among each other looked like dirt.)
            topBlock = sandy(b) || top <= waterTop ? bar(b, style, high, power, sandy) : ground(b, Math.min(slope, 0.6), v, x, z, top, r);
            filler = topBlock == GRASS || topBlock == PODZOL || topBlock == COARSE || topBlock == MOSS ? DIRT : topBlock;
        } else if (dry >= 0) {
            // The bed of a stream that only runs after rain.
            topBlock = dry;
            filler = dry == COBBLE || dry == COARSE || dry == PACKED_MUD || dry == ANDESITE ? GRAVEL : dry == GRASS ? DIRT : dry;
        } else if (own == SALT && slope < 1.1) {
            // The bed of a lake that dried up, or the edge of one without a way out: one white crust
            // of salt. Sand blows over it in drifts and bare clay shows, each in places of its own
            // (sorted by one noise they would lie around each other in rings).
            boolean drift = 0.62 * blob(0x5A17CL, x / 44.0, z / 44.0) + 0.38 * v > 0.64;
            boolean clay = 0.55 * blob(0x5A17DL, x / 15.0, z / 15.0) + 0.45 * patches(0x5A17EL, x, z) < 0.36;
            topBlock = drift ? (b == Biomes.BADLANDS || b == Biomes.WOODED_BADLANDS ? RED_SAND : SAND) : clay ? CLAY : CALCITE;
            filler = topBlock == CALCITE ? CLAY : topBlock;
        } else if (own == SHORE && (slope > 1 || soft > 0.3 && blob(0x5EDFL, x / 58.0, z / 58.0) + 0.16 * (middle - 0.5) > 0.47) && beachStones(b)) {
            // Along a mountain lake: pebbles washed out by the waves, rock where it is steep, here
            // and there grass down to the water.
            topBlock = slope > 1 ? rock(x, z, top, Strata.fold(x, z) + r.family) : style < 0.35 && b != Biomes.DESERT ? COARSE : GRAVEL;
            filler = slope > 1 ? STONE : topBlock == COARSE ? DIRT : GRAVEL;
        } else if (own == DELTA) {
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
            if (own == ROCKS || own == CRAG || own == FACE) {
                // (By a small fall the turf goes to the very edge: bare tops stood about as posts.)
                // (The wall by a fall shows the same layers as the mountain around it. Soil lies only on top of its ledges.)
                r.strata = WET_ROCK;
                r.fold = Strata.fold(x, z) + r.family;
                r.strataDepth = 6 + (int) Math.min(60, 4 * slope);
                fillerDepth = 0;
            }
            filler = own == CRATER ? MAGMA : own == CRUST ? BASALT : own == ASH && soaked != COARSE ? soaked : soaked == CLAY || soaked == GRAVEL || soaked == ANDESITE || soaked == SAND || soaked == RED_SAND ? soaked : own == ROCKS || own == CRAG || own == FACE ? STONE : soaked == COBBLE || soaked == MOSSY ? GRAVEL : DIRT;
        } else if (nearKind == LAKE && (own == LAND || own == EARTH) && top <= nextWet
                // (In stretches; along more than half of a lake the green goes down to the water. A strip all around it was a ring.)
                && blob(0x5EDFL, x / 58.0, z / 58.0) + 0.16 * (middle - 0.5) > 0.53 && shore(b, style, high, MARGIN) >= 0
                // (Pebbles lie in wider strips: see SHORE. One block of them was a pale rim.)
                && shore(b, style, high, MARGIN) != GRAVEL && shore(b, style, high, MARGIN) != COBBLE) {
            // The wet edge of a lake, level with its water (a strip on top of a bank looked like a
            // kerb). Rivers have theirs from {@link Hydrology}; a brook has grass down to the water.
            topBlock = shore(b, style, high, MARGIN);
            filler = topBlock == SAND || topBlock == RED_SAND || topBlock == GRAVEL ? topBlock : DIRT;
        } else {
            // (The sides of a broad valley are of earth: the river cut them into its own old plains. Only hard layers stand bare.)
            boolean earth = own == SOFT || own == EDGE || own == HIGH_EDGE || own == VERGE || own == CUT || own == SCAR || own == DAMP || own == OOZE || own == WASH || own == SOIL
                    || own == EARTH && slope > 0.5 && (sandy(b) || Strata.hard(top + Strata.fold(x, z)) < 0.75);
            r.step = own == LAND ? step(h, k, stride) : 0;
            // (Dunes are loose sand to the crest, without rock in their steep side. Beside a small fall the bank stays earth as well.)
            topBlock = ground(b, own == DUNE ? Math.min(0.4, slope) : earth && slope < (nearKind != LAND ? 4.6 : 2.8) ? Math.min(nearKind != LAND ? 0.9 : 1.4, (sandy(b) ? 0.35 : 0.5) * slope) : slope, v, x, z, top, r);
            // (The bank of a river in the desert is the sand it cut into, not a kerb of sandstone.)
            if (topBlock == SANDSTONE && nearKind != LAND && top <= nextWet + 3) topBlock = v < 0.62 ? SAND : v < 0.8 ? PACKED_MUD : COARSE;
            // (Nor in a meadow or a wood a kerb of rock: only where the slope goes on behind it. The step down to the water is earth.)
            boolean bands = r.strata == BANDS && topBlock != RED_SAND && topBlock != GRASS && topBlock != COARSE;
            if ((bands || r.strata == ROCK) && nearKind != LAND && top <= nextWet + 3 && b != Biomes.STONY_PEAKS && !Biomes.snowy(b)
                    && Math.max(Math.max(h[k + 1], h[k - 1]), Math.max(h[k + stride], h[k - stride])) < h[k] + 1.6) {
                topBlock = bands ? RED_SAND : v < 0.35 ? COARSE : GRASS;
                if (!bands) {
                    r.strata = PLAIN;
                    r.strataDepth = 0; // (or it would be sandstone)
                }
            }
            filler = topBlock == GRASS || topBlock == PODZOL || topBlock == COARSE ? DIRT : topBlock;
            if (r.strata == ROCK || r.strata == BANDS && topBlock != RED_SAND && filler != DIRT) fillerDepth = 0;
        }
        // Water plants in patches on soft beds of rivers, lakes and deltas (the sea has its own).
        r.plant = NO_PLANT;
        r.slide = wet && !ice && waterTop == water[k] && slide != null ? slide[k] & 15 : 8;
        r.apron = wet && !ice && waterTop == water[k] && slide != null && pour <= waterTop ? slide[k] >> 12 & 7 : 0;
        // (Not where it would run out over a low bank.)
        for (int q = 0; r.apron > 0 && q < 4; q++) {
            int m = q == 0 ? k + 1 : q == 1 ? k - 1 : q == 2 ? k + stride : k - stride, t = (int) Math.floor(h[m]);
            if (water[m] <= t && t <= waterTop) r.apron = 0;
        }
        // (None in a strong current: weeds stood in the falling water of waterfalls.)
        boolean stream = own == RIVER || own == STREAM;
        if (wet && own != LAND && !stream && power < 0.58 && pour == Integer.MIN_VALUE && r.slide == 8 && waterTop - top >= 2 && top >= sea - 14
                && topBlock != COBBLE && topBlock != MOSSY && topBlock != STONE) {
            double g = own == LAKE ? 0.65 * blob(0x6EA55L, x / 17.0, z / 17.0) + 0.35 * blob(0x6EA56L, x / 6.0, z / 6.0) : blob(0x6EA55L, x / 10.0, z / 10.0);
            int roll = (int) ((rnd >>> 30) % 100);
            // (In lakes they stand in a belt along the shore, as deep as the light reaches, and thin out below. In rivers fewer where it runs.)
            double from = own == LAKE ? (bareOfPlants(b, top >= sea + 45) + 0.6 * MathUtil.smoothstep(top >= sea + 45 ? 4 : 6, top >= sea + 45 ? 8 : 11, waterTop - top)) : 0.58 + 0.4 * MathUtil.smoothstep(0.3, 0.58, power);
            // (In a river as little meadows: one by one they were dark specks in the water.)
            if (own == LAKE ? g > from && roll < (topBlock == GRAVEL || topBlock == COARSE ? 25 : 55) : g > from + 0.08 && roll < 78) {
                r.plant = waterTop - top >= 3 && roll < 15 ? TALL_SEAGRASS : SEAGRASS;
            }
        }
        if (wet && stream && !ice && pour == Integer.MIN_VALUE && r.slide == 8 && top >= sea - 14 && topBlock != COBBLE && topBlock != MOSSY && topBlock != STONE) {
            r.plant = weeds(b, power, waterTop - top, waterTop - sea, x, z, (int) ((rnd >>> 30) % 100));
        }
        if (wet && own == MARSH && pour == Integer.MIN_VALUE && b != Biomes.TAIGA && !Biomes.snowy(b)
                && blob(0x11E1L, x / 9.0, z / 9.0) > 0.5 && (rnd >>> 30) % 100 < 16) {
            r.plant = LILY_PAD;
        }
        // By the banks of a quiet river leaves float on the water: many in wet, warm country, a few in other green lowlands.
        if (wet && stream && (wetland(b) || lush(b) > 0.6 && power < 0.3 && top < sea + 40 && blob(0x11E3L, x / 37.0, z / 37.0) > 0.6) && power < 0.45 && r.slide == 8 && pour == Integer.MIN_VALUE && waterTop - top <= 2
                && blob(0x11E2L, x / 11.0, z / 11.0) > 0.52 && (rnd >>> 30) % 100 < 16) {
            r.plant = LILY_PAD;
        }
        r.top = top;
        r.waterTop = waterTop;
        r.pour = pour;
        r.edge = Math.max(1, edge - 1);
        r.topBlock = topBlock;
        r.filler = filler;
        r.fillerDepth = fillerDepth;
        // (Under soil on a ledge of a canyon as well, or its side is a grey stripe in the wall.)
        if (r.family != 0 && r.strata == PLAIN) {
            r.strata = ROCK;
            r.fold = Strata.fold(x, z) + r.family;
            r.strataDepth = 24;
        }
        // (All the way down where a wall falls away: at its foot plain stone began.)
        if (r.family != 0 && r.strata == ROCK) r.strataDepth = Math.max(r.strataDepth, Math.min(MAX_LAYERS, 4 + (int) (h[k] - Math.min(Math.min(h[k + 1], h[k - 1]), Math.min(h[k + stride], h[k - stride])))));
        r.rnd = rnd;
    }

    /**
     * The floor of the sea, by how warm the sea is and how deep: white sand in warm water, sand with lenses of gravel and clay in
     * mild water, gravel and bare rock in cold water; far down everywhere more and more mud and clay. All of it in broad
     * patches, each kind in places of its own: in patches of a few blocks the floor was checkered.
     */
    private static int seaBed(int b, int depth, double slope, double v, int x, int z, int top, Result r) {
        double ragged = 0.07 * (v - 0.5);
        if (depth > 8 && slope > 1.3 + 4 * ragged) return rock(x, z, top, Strata.fold(x, z) + r.family);
        boolean warm = b == Biomes.WARM_OCEAN || b == Biomes.LUKEWARM_OCEAN || b == Biomes.DEEP_LUKEWARM_OCEAN;
        boolean cold = b == Biomes.COLD_OCEAN || b == Biomes.DEEP_COLD_OCEAN || b == Biomes.FROZEN_OCEAN || b == Biomes.DEEP_FROZEN_OCEAN || b == Biomes.STONY_SHORE;
        double broad = islands(0x5EF1L, x, z, 62) + ragged, other = islands(0x5EF2L, x, z, 47) + ragged;
        // How much of the floor is that of the deep; its edge is no contour line.
        double deep = MathUtil.smoothstep(24, 74, depth + 26 * (broad - 0.5));
        if (other < 0.24 + 0.24 * deep) return deep > 0.45 && broad > 0.44 ? MUD : depth < 7 ? SAND : CLAY;
        // Rock looks out where the ground swells a little or the currents sweep it bare.
        double bare = islands(0x5EF3L, x, z, 30) + ragged;
        if (depth > 4 && bare > (warm ? 0.8 : cold ? 0.66 : 0.72) + 0.06 * deep) return v < 0.3 ? COBBLE : v < 0.5 ? ANDESITE : v > 0.86 ? GRAVEL : rock(x, z, top, Strata.fold(x, z) + r.family);
        if (cold) return broad < 0.6 - 0.1 * deep ? GRAVEL : SAND;
        return broad > (warm ? 0.76 : 0.64) - 0.12 * deep ? GRAVEL : SAND;
    }

    /** How well plants grow in the rivers of a country: 1 in the jungle, next to nothing in ice and snow. */
    private static double lush(int b) {
        return wetland(b) ? 1 : Biomes.snowy(b) ? 0.12 : sandy(b) ? 0.35 : switch (b) {
            case Biomes.TAIGA, Biomes.OLD_SPRUCE, Biomes.OLD_PINE, Biomes.MONTANE_FOREST, Biomes.ALPINE_MEADOW -> 0.55;
            case Biomes.SAVANNA, Biomes.SAVANNA_PLATEAU, Biomes.WINDSWEPT_SAVANNA, Biomes.STEPPE -> 0.6;
            case Biomes.STONY_PEAKS, Biomes.TUNDRA -> 0.25;
            default -> 0.8;
        };
    }

    /**
     * What grows on the bed of a river: whole meadows of weed where it runs quietly through warm green lowland, some tufts in the
     * hills, a few streaming strands in a strong current, nothing in white water. Most at two to four blocks of depth; in the deep the light does not reach.
     */
    private static int weeds(int b, double power, int deep, int up, int x, int z, int roll) {
        double grows = lush(b) * (1 - 0.65 * MathUtil.smoothstep(50, 170, up)) * (1 - 0.74 * MathUtil.smoothstep(0.4, 0.95, power)) * (deep < 2 ? 0.7 : 1 - 0.75 * MathUtil.smoothstep(5, 9, deep));
        if (grows < 0.08) return NO_PLANT;
        double patch = 0.62 * blob(0x6EA57L, x / 11.0, z / 11.0) + 0.38 * blob(0x6EA58L, x / 4.5, z / 4.5);
        // (In a river as little meadows: one by one they were dark specks in the water.)
        if (patch < 0.7 - 0.37 * grows || roll >= 86) return NO_PLANT;
        return deep >= 3 && roll < 12 + 34 * grows ? TALL_SEAGRASS : SEAGRASS;
    }

    /** How much of the belt of water plants in a lake stays bare: most in cold high ones, least in swamps. */
    private static double bareOfPlants(int b, boolean high) {
        return high ? 0.58 : wetland(b) ? 0.46 : sandy(b) ? 0.6 : 0.53;
    }

    /** Biomes where the shore of a mountain lake is pebbles (elsewhere it is snow, mud or coloured clay). */
    private static boolean beachStones(int b) {
        return b != Biomes.SWAMP && b != Biomes.MANGROVE && b != Biomes.PEAT_BOG && b != Biomes.BADLANDS && b != Biomes.WOODED_BADLANDS;
    }

    /** Biomes whose ground is loose sand. */
    private static boolean sandy(int b) {
        return b == Biomes.DESERT || b == Biomes.BADLANDS || b == Biomes.WOODED_BADLANDS;
    }

    /** Dark, wet country: no light sand there, but mud. */
    private static boolean wetland(int b) {
        return b == Biomes.SWAMP || b == Biomes.MANGROVE || b == Biomes.PEAT_BOG || b == Biomes.JUNGLE || b == Biomes.SPARSE_JUNGLE || b == Biomes.BAMBOO;
    }

    /** The belts of a shore, from the water outwards; and the bed and the bars. */
    private static final int MARGIN = 0, STRIP = 1, BED = 2, ON_BAR = 3;

    /**
     * What a belt of the shore is made of, by the country it lies in: one style (0..1) for a long
     * piece of it, styles next to each other being alike. -1 for the ground of the biome: in every
     * country some shores are green down to the water. Light sand only in light, warm country.
     */
    private static int shore(int b, double style, boolean high, int belt) {
        if (b == Biomes.DESERT) {
            // (The only green in a desert is a strip by the water.)
            return belt >= BED ? SAND : style < 0.6 ? GRASS : belt == MARGIN ? PACKED_MUD : -1;
        }
        // (The bed is of light sand here, too: a river in dry country runs from green banks to red ones and back every hundred blocks.)
        if (sandy(b)) return belt == BED ? SAND : belt == ON_BAR ? RED_SAND : belt == MARGIN && style > 0.5 ? COARSE : -1;
        if (high) return belt >= BED ? GRAVEL : style < 0.4 ? -1 : style < 0.66 ? (belt == MARGIN ? GRAVEL : COARSE) : belt == MARGIN ? COBBLE : GRAVEL;
        // (The bends of big rivers in the jungle have beaches of light sand; mud lies under water and in swamps.)
        if (belt == ON_BAR && (b == Biomes.JUNGLE || b == Biomes.SPARSE_JUNGLE || b == Biomes.BAMBOO)) return SAND;
        if (wetland(b)) return belt >= BED || belt == MARGIN ? MUD : style < 0.4 ? -1 : style < 0.62 ? ROOTED : MOSS;
        return switch (b) {
            case Biomes.SAVANNA, Biomes.SAVANNA_PLATEAU, Biomes.WINDSWEPT_SAVANNA, Biomes.SEMI_DESERT ->
                    belt >= BED ? SAND : belt == STRIP ? COARSE : style < 0.55 ? PACKED_MUD : SAND;
            case Biomes.PLAINS, Biomes.SUNFLOWER_PLAINS, Biomes.CHERRY, Biomes.STEPPE, Biomes.MEADOW_STEPPE ->
                    belt >= BED ? (style < 0.58 ? GRAVEL : SAND) : style < 0.36 ? -1 : belt == STRIP || style < 0.48 ? COARSE : style < 0.58 ? GRAVEL : SAND; // (no mud here: black slabs in the grass)
            case Biomes.TAIGA, Biomes.OLD_SPRUCE, Biomes.OLD_PINE, Biomes.MONTANE_FOREST ->
                    belt >= BED ? GRAVEL : style < 0.36 ? -1 : belt == STRIP ? (style < 0.55 ? PODZOL : COARSE) : style < 0.5 ? ROOTED : GRAVEL;
            case Biomes.FOREST, Biomes.FLOWER_FOREST, Biomes.BIRCH_FOREST, Biomes.OLD_BIRCH, Biomes.DARK_FOREST ->
                    belt >= BED ? GRAVEL : style < 0.36 ? -1 : belt == STRIP ? COARSE : style < 0.5 ? b == Biomes.DARK_FOREST ? MUD : ROOTED : GRAVEL;
            default -> belt >= BED ? GRAVEL : style < 0.42 ? -1 : belt == STRIP ? COARSE : GRAVEL;
        };
    }

    /** The same for the edge of a river outside of its bars: a rim of sand (pebbles in dark and cold woods) level with the water, and behind it grass. Strips of bare soil along it looked like dirt. */
    private static int riverside(int b, double style, boolean high, int belt) {
        if (b == Biomes.DESERT) return shore(b, style, high, belt);
        if (high) return belt == MARGIN && style > 0.5 ? GRAVEL : -1;
        if (wetland(b)) return belt == MARGIN ? style < 0.5 ? -1 : MUD : style < 0.62 ? -1 : MOSS;
        return belt != MARGIN || sandy(b) ? -1 : Biomes.snowy(b) || b == Biomes.TUNDRA || b == Biomes.TAIGA || b == Biomes.OLD_SPRUCE || b == Biomes.OLD_PINE || b == Biomes.MONTANE_FOREST || b == Biomes.DARK_FOREST ? GRAVEL : SAND;
    }

    /** The edge of a river level with its water: of what its bars are made there, and no single teeth of mud. */
    private static int rim(int b, double style, boolean high, double power, byte[] kind, int k, int stride, int x, int z, boolean sandy) {
        // (With turf between the pieces of it: unbroken it was a border drawn along the water.)
        if (islands(0x5ECAL, x, z, 10) > 0.52) return -1;
        if (b == Biomes.DARK_FOREST) return wash(b, high, x, z);
        int own = riverside(b, style, high, MARGIN);
        if (own == MUD && (kind[k + 1] == EDGE ? 1 : 0) + (kind[k - 1] == EDGE ? 1 : 0) + (kind[k + stride] == EDGE ? 1 : 0) + (kind[k - stride] == EDGE ? 1 : 0) < 2) return -1;
        return own == SAND ? bar(b, style, high, power, sandy) : own;
    }

    /** The strip behind the edge: what the shore has there, or in woods patches of moss. */
    private static int verge(int b, double style, boolean high, int x, int z) {
        int own = riverside(b, style, high, STRIP);
        return own >= 0 || high ? own : dampSoil(b, blob(0x5ED9L, x / 9.0, z / 9.0) + 0.08, 1);
    }

    /**
     * The floor of a lake in belts by its depth: what the waves leave by the shore, then sand or gravel, and in the quiet deep fine clay
     * and mud. The belts reach into each other in tongues, and in each lie a few broad lenses of the kind next to it.
     */
    private static int lakeBed(int b, double style, boolean high, int depth, int x, int z) {
        int margin = shore(b, style, high, MARGIN);
        if (depth <= 1 && margin >= 0 && margin != GRASS) return margin;
        double down = depth + 9 * (islands(0x5EEDL, x, z, 38) - 0.5);
        boolean lens = islands(0x5EEEL, x, z, 24) > 0.64;
        if (wetland(b)) return down < 4 ? (lens ? DIRT : MUD) : lens ? CLAY : MUD;
        if (high) return down < 15 ? (lens ? (depth < 5 ? ANDESITE : CLAY) : GRAVEL) : lens ? GRAVEL : CLAY;
        boolean dry = sandy(b) || b == Biomes.SEMI_DESERT || b == Biomes.SAVANNA || b == Biomes.SAVANNA_PLATEAU || b == Biomes.WINDSWEPT_SAVANNA;
        if (dry) return down < 11 ? (lens ? (depth < 4 && sandy(b) ? SANDSTONE : CLAY) : SAND) : lens ? SAND : CLAY;
        // (Light sand only in light country: see the shores.)
        int shallow = shore(b, style, false, BED);
        return down < 7 ? (lens ? (shallow == SAND ? GRAVEL : SAND) : shallow) : lens ? (down < 12 ? shallow : MUD) : CLAY;
    }

    /** What a bar in the bend of a river is made of: sand, but pebbles where the current is strong and in cold and high country. */
    private static int bar(int b, double style, boolean high, double power, boolean sandy) {
        int own = shore(b, style, high, ON_BAR);
        boolean mild = b == Biomes.PLAINS || b == Biomes.SUNFLOWER_PLAINS || b == Biomes.CHERRY || b == Biomes.STEPPE || b == Biomes.MEADOW_STEPPE || b == Biomes.FOREST || b == Biomes.FLOWER_FOREST || b == Biomes.BIRCH_FOREST || b == Biomes.OLD_BIRCH;
        // (One kind for a long stretch: by the current sand and gravel took turns every few blocks, and single pale ones lay in the grass.)
        return mild && own != RED_SAND ? sandy ? SAND : GRAVEL : own;
    }

    /** The foot of a bank the river cuts into: stones in the mountains, elsewhere bare soil, in places grown over. */
    private static int cutSoil(int b, boolean high, double soft) {
        return high ? (soft < 0.4 ? STONE : soft < 0.68 ? COBBLE : -1) : -1;
    }

    /** Where the water of a fall strikes the bed: bare rock, mossy in places, with gravel in its hollows. */
    private static int underFall(int x, int z, int top, double soft) {
        return soft < 0.34 ? MOSSY : soft > 0.66 ? GRAVEL : rock(x, z, top, Strata.fold(x, z));
    }

    /** Whether a column is the bed or the bank of running water. */
    private static boolean byRiver(byte own) {
        return own == STREAM || own == RIVER || own == BROOK || own == BAR || own == EDGE || own == HIGH_EDGE || own == VERGE || own == SOFT || own == SCAR || own == OOZE || own == FACE || own == WASH || own == SOIL;
    }

    /**
     * The height of a column in or by a river without the crumbs: a hump or a hole of one to three blocks goes level with what is around it.
     * (By all eight neighbours, so that long edges and broad bars stay as they are. Never lower than the water beside it.)
     */
    private static int smoothed(double[] h, int[] water, int k, int stride, int top, int waterTop) {
        boolean wet = waterTop > top;
        int least = Integer.MIN_VALUE, high = 0, low = 0, soaked = 0, up = 0, most = Integer.MIN_VALUE, under = Integer.MIN_VALUE, over = Integer.MAX_VALUE;
        for (int q = 0; q < 9; q++) {
            if (q == 4) continue;
            int m = k + (q / 3 - 1) * stride + q % 3 - 1, t = (int) Math.floor(h[m]);
            boolean there = water[m] > t;
            if (there) {
                if (water[m] == waterTop) {
                    soaked++;
                    if (t >= top) up++;
                    most = Math.max(most, t);
                }
                if (!wet) {
                    t = water[m];
                    least = Math.max(least, t);
                }
            }
            if (t >= top) high++; else under = Math.max(under, t);
            if (t <= top) low++; else over = Math.min(over, t);
        }
        // (In a brook of two or three blocks the banks around it are not to be counted.)
        if (wet && soaked >= 2 && up == 0) return most;
        if (high <= 3) return Math.max(Math.max(under, top - 3), least);
        if (low <= 3 && (wet ? soaked == 8 && over < waterTop : least == Integer.MIN_VALUE)) return Math.min(over, top + 2);
        return top;
    }

    /** Whether a column stands two blocks or more over the ground or the water beside it. (By the bed under the water every bank was one: a kerb of stone.) */
    private static boolean face(double[] h, int[] water, int k, int stride, int top) {
        for (int q = 0; q < 4; q++) {
            int m = q == 0 ? k + 1 : q == 1 ? k - 1 : q == 2 ? k + stride : k - stride;
            if (Math.max((int) Math.floor(h[m]), water[m]) <= top - 2) return true;
        }
        return false;
    }

    /** Wet rock right by a waterfall, mossy in places. */
    private static int fallRock(int b, int x, int z, int top, double slope, long rnd, double family) {
        // (In patches: moss where the spray keeps it wet, and else the rock of the layer that lies there. Mixed block by block it looked like noise.)
        double green = blob(0xFA11L, x / 5.5, z / 5.5) + 0.2 * (Hash.unit(Hash.mix(rnd + 9)) - 0.5);
        if (green > 0.5 && !Biomes.snowy(b) && !sandy(b)) return green > 0.6 && slope < 0.55 ? MOSS : MOSSY; // (on a wall a bright cube of moss stood by itself)
        return (rnd >>> 9 & 15) < 2 ? COBBLE : rock(x, z, top, Strata.fold(x, z) + family);
    }

    /** A ledge in the cliff beside a waterfall: grass and moss of the country on most of them, bare rock on the others. */
    private static int ledge(int b, int x, int z, int top, double slope, double v, Result r) {
        double green = blob(0xFA12L, x / 7.0, z / 7.0) + 0.3 * (v - 0.5);
        // (Soil keeps to true ledges. On every block of a steep wall it was brown specks.)
        // (Between the rock and the green of a ledge lies stony earth.)
        if (green >= 0.38 && green < 0.46 && slope <= 0.9 && !Biomes.snowy(b)) return blob(0xB40FL, x / 2.6, z / 2.6) > 0.5 ? COARSE : COBBLE;
        return green < 0.38 || slope > 0.9 && !Biomes.snowy(b) ? rock(x, z, top, Strata.fold(x, z) + r.family) : green > 0.68 && !Biomes.snowy(b) ? MOSS : ground(b, Math.min(slope, 0.6), v, x, z, top, r);
    }

    /** Soil laid bare on the slope over a river. (No plain dirt: grass would grow over it in a day.) */
    private static int scarSoil(int b, double soft) {
        return sandy(b) || b == Biomes.SWAMP || b == Biomes.MANGROVE ? -1 : soft < 0.66 ? COARSE : ROOTED;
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
        // One kind of ground for a long stretch of it, with a little of its like. (All kinds at once looked like a paved path.)
        double main = blob(0xD21A72L, x / 80.0, z / 80.0) + 0.06 * (v - 0.5);
        boolean gravel = !red && main > 0.5;
        // Stones: more in a big bed and in the mountains, fewer as they are buried.
        if (roll < (age < 0.62 && gravel ? (kind == DRY_BIG ? 45 : 22) : 5) + (high ? 60 : 0)) return high && (rnd >>> 41 & 1) == 0 ? ANDESITE : COBBLE;
        if (age < 0.4) {
            if (kind == DRY_BIG && blob(0xD21A70L, x / 5.0, z / 5.0) > 0.9 && blob(0xD21A71L, x / 60.0, z / 60.0) > 0.6) return MUD;
            if (side) return v < 0.55 ? (gravel ? GRAVEL : COARSE) : -1;
            return gravel ? GRAVEL : v < 0.24 ? COARSE : PACKED_MUD;
        }
        if (age < 0.62) {
            if (side) return v < 0.5 ? (gravel ? COARSE : sand) : -1;
            return gravel ? GRAVEL : v < 0.16 ? COARSE : sand;
        }
        if (side) return grassy || v > 0.4 ? -1 : COARSE;
        return grassy ? (v < 0.5 ? COARSE : -1) : v < 0.14 ? COARSE : sand;
    }

    /** Whether the side of this column shows: the ground beside it lies lower, or its water does by more than a block. (Of stones or bare earth it was a cube standing in the grass.) */
    private static boolean brink(double[] h, int[] water, int k, int stride, int top) {
        for (int q = 0; q < 4; q++) {
            int m = q == 0 ? k + 1 : q == 1 ? k - 1 : q == 2 ? k + stride : k - stride, floor = (int) Math.floor(h[m]);
            if (Math.max(floor, water[m] > floor ? water[m] + 1 : floor) < top) return true;
        }
        return false;
    }

    /** What the water leaves at its very edge, by the country: mud and clay in the lowlands, gravel and mossy stones in woods and mountains. */
    private static int wash(int b, boolean high, int x, int z) {
        // (One kind for a long stretch, a second one in patches. All of them side by side were a checkered kerb, and clay in dry banks stood out as pale cubes.)
        double u = islands(0x5EC1L, x, z, 13), m = blob(0x5EC3L, x / 47.0, z / 47.0);
        boolean stones = islands(0x5EC8L, x, z, 5) > 0.72 && blob(0x5ECCL, x / 2.4, z / 2.4) > 0.5;
        return switch (bedLand(b, high)) {
            case HIGH -> u > 0.64 ? COBBLE : u > 0.52 && m > 0.5 ? COARSE : GRAVEL;
            case NORTH -> stones ? MOSSY : u < 0.4 ? COARSE : m < 0.6 ? GRAVEL : -1;
            case WOODS -> stones ? MOSSY : b == Biomes.DARK_FOREST ? u < 0.42 ? MUD : u < 0.52 ? ROOTED : u > 0.62 ? MOSS : -1 : u < 0.36 ? -1 : m < 0.36 ? COARSE : m < 0.64 ? GRAVEL : ROOTED;
            case OPEN -> u > 0.62 ? COARSE : u < 0.36 ? -1 : m < 0.6 ? GRAVEL : COARSE;
            case WET -> stones ? MOSSY : u < 0.36 ? -1 : m < 0.64 ? MUD : ROOTED;
            case DRY -> u > 0.58 ? COARSE : u < 0.36 ? -1 : PACKED_MUD;
            default -> -1;
        };
    }

    /** The bare earth a little further from the water, before the grass begins. */
    private static int soil(int b, boolean high, int x, int z) {
        double u = islands(0x5EC5L, x, z, 14);
        return switch (bedLand(b, high)) {
            case HIGH -> u < 0.45 ? COARSE : u > 0.62 ? GRAVEL : -1;
            case NORTH -> u < 0.33 ? COARSE : u < 0.5 ? PODZOL : u > 0.7 ? MOSS : -1;
            case WOODS -> u < 0.42 ? ROOTED : u < 0.55 ? COARSE : u > 0.72 ? MOSS : -1;
            case OPEN -> u < 0.42 ? COARSE : u > 0.66 ? ROOTED : -1;
            case WET -> u < 0.42 ? ROOTED : u > 0.68 ? MOSS : -1;
            case DRY -> u < 0.5 ? COARSE : -1;
            default -> -1;
        };
    }

    /** The ground around the first water of a brook: a wet hollow of moss, mud and bare earth, with some mossy stones in it. */
    private static int ooze(int b, int x, int z) {
        double u = blob(0x5EDAL, x / 7.0, z / 7.0);
        if (sandy(b) || b == Biomes.SEMI_DESERT) return u < 0.7 ? GRASS : -1;
        if (Biomes.snowy(b)) return u > 0.62 ? GRAVEL : -1;
        // (Stones by twos and threes. In larger patches they were a pavement, and bare mud a black slab.)
        return islands(0x5EC7L, x, z, 5) > 0.72 && blob(0x5ECBL, x / 2.4, z / 2.4) > 0.56 ? MOSSY : u > 0.5 ? MOSS : u < 0.2 ? COARSE : u < 0.32 ? ROOTED : -1;
    }

    /**
     * What shows here and there in the damp soil by the water, by how wet the country is: mud, roots
     * and moss in forests, a little bare soil in open grassland; -1 where the ground stays as it is.
     */
    private static int dampSoil(int b, double u, double stretch) {
        return switch (b) {
            case Biomes.JUNGLE, Biomes.SPARSE_JUNGLE, Biomes.BAMBOO, Biomes.SWAMP ->
                    stretch < 0.5 ? (u < 0.36 ? MUD : -1) : u > 0.64 ? MOSS : -1;
            case Biomes.FOREST, Biomes.FLOWER_FOREST, Biomes.BIRCH_FOREST, Biomes.OLD_BIRCH, Biomes.DARK_FOREST, Biomes.CHERRY, Biomes.TAIGA,
                 Biomes.OLD_SPRUCE, Biomes.OLD_PINE, Biomes.MONTANE_FOREST ->
                    stretch > 0.6 && u > 0.7 ? MOSS : -1;
            // (Where a brook comes out of the sand it is green around it.)
            case Biomes.DESERT, Biomes.SEMI_DESERT, Biomes.BADLANDS, Biomes.WOODED_BADLANDS -> u < 0.6 ? GRASS : u > 0.72 ? COARSE : -1;
            default -> -1;
        };
    }

    /** Countries by what their rivers have on the bed. */
    private static final int HIGH = 0, NORTH = 1, WOODS = 2, OPEN = 3, WET = 4, DRY = 5, DUNES = 6, RED = 7;

    private static int bedLand(int b, boolean high) {
        if (b == Biomes.DESERT) return DUNES;
        if (b == Biomes.BADLANDS || b == Biomes.WOODED_BADLANDS) return RED;
        if (b == Biomes.SAVANNA || b == Biomes.SAVANNA_PLATEAU || b == Biomes.WINDSWEPT_SAVANNA || b == Biomes.STEPPE || b == Biomes.SEMI_DESERT) return DRY;
        if (wetland(b)) return WET;
        if (Biomes.snowy(b) || b == Biomes.TUNDRA || b == Biomes.STONY_PEAKS) return HIGH;
        if (b == Biomes.TAIGA || b == Biomes.OLD_SPRUCE || b == Biomes.OLD_PINE || b == Biomes.MONTANE_FOREST || high) return NORTH; // (no light sand up there)
        return b == Biomes.PLAINS || b == Biomes.SUNFLOWER_PLAINS || b == Biomes.CHERRY || b == Biomes.ALPINE_MEADOW || b == Biomes.MEADOW_STEPPE ? OPEN : WOODS;
    }

    /** The pebbles a river brings along: of the rock that stands in this region (see {@link #rock}), which goes on for hundreds of blocks upstream. */
    private static int pebbles(int x, int z, double soft) {
        double region = blob(0x20C6L, x / 900.0, z / 900.0);
        return region < 0.38 ? soft < 0.36 ? TUFF : ANDESITE : region < 0.49 ? GRANITE : region < 0.64 && soft > 0.5 ? DIORITE : ANDESITE;
    }

    /**
     * What lies on the bed of running water. How coarse it is comes from the current here, from what the river has carried
     * down from above ({@link Reaches#load}) and from the height of the place; of what kind, from the country and its rock. At
     * any place one kind with patches of a second one, and the finest of the country in the pools. (Nearly all gravel and stone, it was the same grey sheet
     * in a mountain wood and in a meadow by the sea.)
     */
    private static int bed(int b, int top, int depth, double power, double load, double soft, double pool, int x, int z) {
        int high = top - EngineSettings.SEA_LEVEL, land = bedLand(b, high > 100);
        double coarse = 0.45 * power + 0.35 * load + 0.2 * MathUtil.smoothstep(20, 140, high) + 0.3 * (soft - 0.5), lens = islands(0x5EE3L, x, z, 21);
        boolean steep = coarse > 0.62, calm = coarse < 0.36, patch = lens > 0.6, deep = depth + 1.8 * (soft - 0.5) > pool && coarse < 0.8;
        // (Stones only where the water is quick and shallow.)
        if (coarse > 0.74 && depth <= 2 && land < DRY && lens < 0.37 || steep && pool < 3 && depth == 1 && land < DRY && lens < 0.38) return COBBLE;
        // (Fewer of these than of the others: grey on grey they made the bed one sheet again.)
        int stone = load > 0.35 && lens > 0.68 ? pebbles(x, z, soft) : land == WOODS || land == NORTH ? lens > 0.68 ? COARSE : GRAVEL : GRAVEL;
        switch (land) {
            case HIGH:
                return deep && pool > 3 && calm ? CLAY : !patch || calm || deep ? GRAVEL : steep ? COBBLE : stone;
            case NORTH:
                return deep ? DIRT : steep ? patch ? MOSSY : GRAVEL : calm ? patch ? COARSE : DIRT : patch ? GRAVEL : COARSE;
            case WOODS:
                return deep ? b == Biomes.DARK_FOREST ? MUD : pool > 3 ? CLAY : DIRT : steep ? patch ? MOSSY : GRAVEL : calm ? patch ? MUD : DIRT : patch ? GRAVEL : lens < 0.42 ? ROOTED : COARSE;
            case OPEN:
                // (No light sand in a brook or a spring: under its water that was pale plates.)
                if (pool < 5) return deep || calm && !patch ? DIRT : patch != steep ? GRAVEL : steep && lens < 0.5 ? GRAVEL : COARSE;
                return deep ? pool > 3 ? CLAY : DIRT : steep ? patch ? COARSE : GRAVEL : calm ? patch ? DIRT : SAND : patch ? GRAVEL : SAND;
            case WET:
                return deep ? MUD : steep ? patch ? ROOTED : GRAVEL : patch ? calm && depth > 2 ? CLAY : ROOTED : MUD;
            case DRY:
                return patch && !deep && !calm ? GRAVEL : SAND;
            case DUNES:
                return steep != patch && !deep && !calm ? SANDSTONE : SAND;
            default:
                return patch && !deep && !calm ? TERRACOTTA : RED_SAND;
        }
    }

    /**
     * Rubble that came down a mountain. High up and on steep ground it is bare and coarse; further down
     * it gets finer and the grass takes it back, from the flat end of the fan upwards. The stones lie in patches: small ones
     * above, blocks that rolled further at the foot.
     */
    private static int scree(int b, int x, int z, double slope, int up, double soft) {
        if (b == Biomes.DESERT || b == Biomes.BADLANDS || b == Biomes.WOODED_BADLANDS || Biomes.snowy(b)) return -1;
        double bare = 0.42 * MathUtil.smoothstep(60, 170, up) + 0.75 * MathUtil.smoothstep(0.3, 1.1, slope);
        double cover = bare + 1.1 * (soft - 0.5), patch = islands(0x5C4EL, x, z, 13);
        if (cover < 0.35) return -1;
        if (cover < 0.5 && b != Biomes.STONY_PEAKS && up < 100) return COARSE;
        return patch < 0.6 ? GRAVEL : slope > 0.6 ? ANDESITE : COBBLE;
    }

    /** Bare top of a volcano: lava lies in layers where it is steep, ash and cinders between. */
    private static int ash(int b, double slope, double v, double soft, int x, int z, int y) {
        if (Biomes.snowy(b) && slope < 1) return -1;
        if (slope + 0.5 * (v - 0.5) > 0.9) {
            double u = Hash.unit(Hash.cell(0xF1AFL, Math.floorDiv(y + (int) (9 * blob(0xF1AEL, x / 70.0, z / 70.0)), 4), 0));
            return u < 0.4 ? SMOOTH_BASALT : u < 0.65 ? BASALT : u < 0.8 ? ANDESITE : TUFF;
        }
        return soft < 0.34 ? SMOOTH_BASALT : soft < 0.5 ? TUFF : soft < 0.72 ? GRAVEL : v < 0.5 ? COARSE : TUFF;
    }

    /** The lava lake of a crater: a dark crust forms on it and breaks into plates. */
    private static int lavaLake(int x, int z) {
        double crust = blob(0xC7A5L, x / 7.0, z / 7.0) + 0.4 * (blob(0xC7A6L, x / 3.0, z / 3.0) - 0.5);
        return crust > 0.75 ? SMOOTH_BASALT : crust > 0.66 ? MAGMA : LAVA;
    }

    /** A lake of lava that has grown cold: black plates, and between a few of them it still glows. */
    private static int cooled(int x, int z) {
        double plate = blob(0xC7A7L, x / 9.0, z / 9.0), crack = Math.abs(blob(0xC7A8L, x / 6.0, z / 6.0) - 0.5);
        return crack < 0.035 && plate > 0.55 ? MAGMA : crack < 0.07 ? BASALT : plate > 0.62 ? SLATE : SMOOTH_BASALT;
    }

    /** The highest step from this column to one of the four beside it. */
    private static double step(double[] h, int k, int stride) {
        double up = Math.max(Math.max(h[k + 1], h[k - 1]), Math.max(h[k + stride], h[k - stride])), low = Math.min(Math.min(h[k + 1], h[k - 1]), Math.min(h[k + stride], h[k - stride]));
        return Math.max(up - h[k], h[k] - low);
    }

    /**
     * The first of the bare rock beside soil: broken stone, in green country with moss on it, further in more and more of the rock itself.
     * (Rock and turf met in one sharp line.)
     */
    private static int broken(int b, double in, int x, int z, int top, double fold) {
        double lump = blob(0xB40CL, x / 3.2, z / 3.2);
        if (lump < 0.34 + 1.3 * in) return rock(x, z, top, fold);
        boolean high = Biomes.snowy(b) || top >= EngineSettings.SEA_LEVEL + 100;
        return !high && !sandy(b) && blob(0xB40DL, x / 7.0, z / 7.0) > 0.52 ? MOSSY : lump > 0.68 ? GRAVEL : COBBLE;
    }

    /**
     * The last of the soil before the rock, so far from it in steepness: first stony earth, then bare earth in patches, then
     * nothing of it (-1). High up it is rubble, and bare earth only on the flat beside a wall: couloirs are grey, not brown.
     */
    private static int thinSoil(int b, double away, boolean beside, int x, int z, int top) {
        double lump = blob(0xB40EL, x / 3.6, z / 3.6);
        boolean rubble = b == Biomes.STONY_PEAKS || Biomes.snowy(b) || b == Biomes.ALPINE_MEADOW || top >= EngineSettings.SEA_LEVEL + 100;
        // (On an even slope only in patches: whole mountainsides were brown.)
        if (lump < (beside ? 0.24 : 0.42) + 0.95 * away) return -1;
        if (rubble) return lump > (beside ? 0.42 : 0.68) ? COARSE : GRAVEL;
        return away < 0.2 ? lump > 0.62 ? GRAVEL : COARSE : lump > 0.72 ? ROOTED : COARSE;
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
        // (On bare heights rock, rubble and grass each lie in broad fields.)
        if (b == Biomes.STONY_PEAKS) {
            v = 0.8 * islands(0x5EF7L, x, z, 42) + 0.2 * v;
            steep = slope + 0.9 * (v - 0.5);
        }
        // (Snow holds on no steeper ground in its lower belt than higher up: on a wall it was a white patch with a sharp edge.)
        // (On a steep side soil keeps to broad fields: decided block by block it was brown specks all over the rock.)
        if (slope > 0.8 && !snow && b != Biomes.STONY_PEAKS) steep += 2.2 * (0.5 - islands(0x5EF9L, x, z, 40)) * MathUtil.smoothstep(0.8, 1.1, slope);
        double limit = b == Biomes.STONY_PEAKS ? 0.3 : b == Biomes.JAGGED_PEAKS ? 0.95 : b == Biomes.ALPINE_MEADOW || snow ? 1.05
                // (High up soil slides off sooner: grass with brown sides on every step left no wall of rock in one piece.)
                : MathUtil.lerp(MathUtil.smoothstep(55, 110, (top - EngineSettings.SEA_LEVEL) * r.belts), 1.45, 1.12);
        if (steep > limit) {
            r.strata = ROCK;
            r.fold = Strata.fold(x, z) + r.family;
            r.strataDepth = 6 + (int) Math.min(60, 3 * slope);
            // Loose stones on the gentler of the bare slopes.
            if (b == Biomes.STONY_PEAKS && steep < 0.8 && v > 0.62) return GRAVEL;
            return snow || steep > limit + 0.3 ? rock(x, z, top, r.fold) : broken(b, steep - limit, x, z, top, r.fold);
        }
        if (snow) return b == Biomes.FROZEN_PEAKS && slope < 0.6 && islands(0x1CE5L, x, z, 34) > 0.74 ? PACKED_ICE : SNOW; // (one field in a hollow, no spots on the steep)
        // Soil thins out before the bare rock.
        // (At the foot of a wall and on its brink as well, where the ground itself is flat already.)
        boolean beside = r.step > 1.3 && r.step - slope > 0.55;
        double away = limit - (beside ? Math.max(steep, 0.55 * r.step) : steep);
        int thin = away < (beside ? 0.6 : 0.4) ? thinSoil(b, Math.max(0, away), beside && slope < 0.9, x, z, top) : -1;
        if (thin >= 0) return thin;
        return switch (b) {
            case Biomes.STONY_PEAKS -> v < 0.4 ? GRAVEL : GRASS;
            case Biomes.ICE_SPIKES -> SNOW;
            case Biomes.OLD_SPRUCE, Biomes.OLD_PINE -> v < 0.5 ? PODZOL : v > 0.72 ? COARSE : GRASS;
            case Biomes.TAIGA, Biomes.MONTANE_FOREST -> v < 0.3 ? PODZOL : GRASS;
            case Biomes.BAMBOO -> v < 0.42 ? PODZOL : GRASS;
            case Biomes.SAVANNA, Biomes.SAVANNA_PLATEAU -> v < 0.27 ? COARSE : GRASS;
            case Biomes.WINDSWEPT_SAVANNA -> v < 0.3 ? STONE : v < 0.45 ? COARSE : GRASS;
            case Biomes.STEPPE -> stains(0x5EE1L, x, z, 24) < 0.25 ? COARSE : GRASS;
            case Biomes.MEADOW_STEPPE -> stains(0x5EE1L, x, z, 24) < 0.17 ? COARSE : GRASS;
            // Bare sandy ground with single tufts, here more of them, there less.
            // (Towards the grassland patches of soil and grass come together: the grass ended at the sand like a carpet.)
            case Biomes.SEMI_DESERT -> {
                double soil = 0.6 * blob(0x5EEAL, (0.8 * x + 0.6 * z) / 9, (0.8 * z - 0.6 * x) / 9) + 0.4 * blob(0x5EEBL, (0.36 * x - 0.93 * z) / 3.2, (0.93 * x + 0.36 * z) / 3.2) - MathUtil.lerp(r.green, 0.95, 0.42);
                if (soil > 0) yield soil < 0.07 ? COARSE : GRASS;
                yield tuft(0x5EE5L, x, z, 1.5 * (0.7 * blob(0x5EE6L, x / 73.0, z / 73.0) + 0.3 * blob(0x5EE7L, x / 21.0, z / 21.0)) - 0.25) ? GRASS : SAND;
            }
            // Frost lifts stones to the top; moss and grass between them.
            case Biomes.TUNDRA -> {
                double bare = stains(0x5EE9L, x, z, 21);
                yield bare < 0.24 ? GRAVEL : bare > 0.74 ? v < 0.5 ? COARSE : PODZOL : v < 0.27 ? MOSS : GRASS;
            }
            case Biomes.SWAMP -> v < 0.27 ? MUD : GRASS;
            case Biomes.WET_MEADOW -> v < 0.16 ? MUD : GRASS;
            // Carpets and cushions of moss, bare peat between them.
            case Biomes.PEAT_BOG -> {
                double moss = 0.65 * blob(0x9EA1L, x / 11.0, z / 11.0) + 0.35 * blob(0x9EA2L, x / 4.0, z / 4.0);
                double peat = 0.6 * blob(0x9EA3L, x / 19.0, z / 19.0) + 0.4 * blob(0x9EA4L, x / 6.0, z / 6.0);
                yield moss > 0.62 ? MOSS : peat > 0.7 ? PODZOL : peat < 0.27 ? COARSE : GRASS;
            }
            case Biomes.MANGROVE -> MUD;
            default -> GRASS;
        };
    }
}
