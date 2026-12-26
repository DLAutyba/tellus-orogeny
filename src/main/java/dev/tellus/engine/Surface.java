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
            BAR = 11, EDGE = 12, DRY_SIDE = 13, DRY_BIG = 14, HIGH_EDGE = 15, CUT = 16, SCAR = 17, ROCKS = 18, SOFT = 19, VERGE = 20, SCREE = 21, ASH = 22, CRATER = 23, EARTH = 24, DUNE = 25, CRAG = 26;

    /** River width from which a river counts as big (sandy bed, sandy banks). */
    public static final double BIG_RIVER = 14;

    /** Narrower water is a brook, with a bed made of what lies around it. */
    static final double BROOK_WIDTH = 4;

    public static byte kind(TerrainEngine.Column c) {
        return c.lake ? LAKE : c.flood ? MARSH : c.offshore ? LAND : c.delta ? DELTA : c.dryBed ? c.bank != 0 ? c.bank : DRY_BED : c.salt && c.riverWidth <= 0 ? SALT : c.shore ? SHORE
                : c.bank == ROCKS && c.waterTop <= Math.floor(c.height) ? c.bank : c.riverWidth >= BIG_RIVER ? RIVER : c.riverWidth >= BROOK_WIDTH ? STREAM : c.riverWidth > 0 ? BROOK : c.bank != 0 && c.bank != EARTH ? c.bank : c.damp ? DAMP : c.lava ? CRATER : c.ash ? ASH : c.scree ? SCREE : c.dune ? DUNE : c.bank;
    }

    /** How full the running water of a column is (the lower four bits, see {@link TerrainEngine.Column#slide}) and how strong its current (the upper four). */
    public static byte running(TerrainEngine.Column c) {
        return (byte) (c.slide | (int) MathUtil.clamp(c.power * 16, 0, 15) << 4);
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
        public int topBlock, filler, fillerDepth;
        /** Layers under the filler (see {@link Surface#below}) and how deep they go under the top. */
        int strata, strataDepth;
        /** To be set before: see {@link TerrainEngine.Column#green}. */
        public double green;

        /** Whether this is the cliff by a waterfall: see {@link Surface#groove}. */
        public boolean cliff() {
            return strata == WET_ROCK;
        }

        /** How the layers of rock lie here (see {@link Strata#fold}); only where there is rock. */
        double fold;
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
        // (Red or white is the layer itself, not the region: else one went on as the other at the same height.)
        int m = STONE;
        if (region < 0.38) m = hard > 0.7 ? ANDESITE : u < 0.4 ? TUFF : STONE;
        else if (region < 0.49) m = hard > 0.75 ? u < 0.25 ? GRANITE : ANDESITE : STONE;
        else if (region < 0.64) m = hard > 0.75 ? u < 0.25 ? STONE : u < 0.4 ? CALCITE : u < 0.65 ? DIORITE : ANDESITE : hard > 0.5 && u < 0.5 ? ANDESITE : STONE;
        else m = hard > 0.88 && u > 0.6 ? DIORITE : hard > 0.55 ? ANDESITE : STONE;
        return m == STONE ? worn(x, z, y, at) : m;
    }

    /**
     * Plain rock as weather leaves it: lighter where a piece broke off not long ago, dark streaks where water runs
     * down, broken stone in cracks. Every layer has a tone of its own, in broad fields of greys close to each other.
     */
    private static int worn(int x, int z, int y, double at) {
        double broad = blob(0x20D1L, (x + 0.45 * y) / 47, (z - 0.35 * y) / 47), spot = 0.66 * blob(0x20D2L, (x + 0.5 * y) / 13, (z - 0.4 * y) / 13) + 0.34 * blob(0x20D3L, (x - 0.6 * y) / 3.4, (z + 0.7 * y) / 3.4);
        double fresh = 0.5 + 0.6 * (spot - 0.5) + 0.6 * (broad - 0.5) + 0.34 * (Hash.unit(Hash.cell(0x20D6L, Strata.layer(at), 0)) - 0.5);
        if (fresh > 0.6) return ANDESITE;
        double streak = 0.6 * blob(0x20D4L, x / 3.1, z / 3.1) + 0.4 * blob(0x20D5L, (x + z) / 13.0, y / 21.0);
        if (streak > 0.67) return TUFF;
        return fresh < 0.22 ? COBBLE : STONE;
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
    public static void decide(double[] h, int[] water, byte[] slide, byte[] kind, boolean[] beach, byte[] biome, int k, int stride,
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
        boolean high = h[k] >= sea + 100;
        double power = slide == null ? 0.35 : (slide[k] >> 4 & 15) / 15.0;
        int waterTop = water[k];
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
            for (int q = 0; q < 4; q++) {
                int m = q == 0 ? k + 1 : q == 1 ? k - 1 : q == 2 ? k + stride : k - stride, t = (int) Math.floor(h[m]);
                // (Water that goes on under a hill is no bank: see TellusChunkGenerator. Under a hole in the roof stood a single block of grass.)
                if (water[m] <= t && !(water[m] == level && t > level + 4)) {
                    land = Math.min(land, t);
                    dry++;
                } else if (water[m] == level) same++;
            }
            // (Only in a nook of the bank: where the water of a river comes down a step, it left blocks of grass and stone standing in it.)
            if (wet && river && same <= 1 && nextWet <= waterTop && waterTop - top <= 2 && land >= waterTop && dry > 1) {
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

        int topBlock, filler, fillerDepth = 3 + (int) (rnd & 1);
        int b = biome[k], soaked = wet || slope > 1.6 && own != ROCKS && own != CRAG && own != ASH ? -1 : own == ASH ? ash(b, slope, v, soft, x, z, top) : own == CRATER ? lavaLake(x, z) : own == BAR ? slope > 1.2 ? riverside(b, style, high, STRIP) : bar(b, style, high, power) // (no sand stays on the steep bank of a torrent)
                : own == CUT ? cutSoil(b, high, soft) : own == ROCKS ? fallRock(b, x, z, top, rnd) : own == CRAG && !sandy(b) ? ledge(b, x, z, top, slope, v, r) : own == SCAR ? scarSoil(b, soft)
                : own == SCREE ? scree(b, x, z, slope, top - sea, soft) : own == EDGE ? riverside(b, style, high, MARGIN) : own == HIGH_EDGE || own == VERGE ? riverside(b, style, high, STRIP) : own == DAMP && slope < 1.3 ? dampSoil(b, blob(0x5ED9L, x / 9.0, z / 9.0), style) : -1;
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
                topBlock = GRAVEL;
            } else if (dryBed) {
                topBlock = MUD;
            } else if (own == LAKE) {
                // Lake floors go down in belts: what lies on the shore, then the bed, then fine mud and clay.
                topBlock = lakeBed(b, style, top >= sea + 45, depth, x, z);
            } else if (own == RIVER) {
                topBlock = pour > waterTop + 2 ? underFall(x, z, top, soft) : mixed(washed(b, riverBed(b, style, soft, high, depth), power, soft, depth, ragged), b, power, x, z);
                // (Fast water leaves no mud on its bed.)
                if (running && (topBlock == MUD || topBlock == CLAY)) topBlock = GRAVEL;
            } else if (own == MARSH) {
                    // Flooded grassland: mud and drowned soil.
                topBlock = soft < 0.5 ? MUD : DIRT;
            } else if (own == DELTA) {
                // Delta channels: silt; the shallow bays mostly sand.
                topBlock = v < 0.22 ? CLAY : SAND;
            } else if (own == STREAM) {
                topBlock = pour > waterTop + 2 ? underFall(x, z, top, soft) : mixed(washed(b, riverBed(b, style, soft, high, depth), power, soft, depth, ragged), b, power, x, z);
            } else if (own == BROOK) {
                topBlock = pour > waterTop + 2 ? underFall(x, z, top, soft) : mixed(brookBed(b, middle, style, top >= sea + 80 || slope > 0.7), b, power, x, z);
            } else {
                boolean cold = b == Biomes.COLD_OCEAN || b == Biomes.FROZEN_OCEAN || b == Biomes.STONY_SHORE;
                // (Broad lenses of the other kind: in patches of a few blocks the floor of cold seas was checkered.)
                double lens = islands(0x5EF1L, x, z, 40);
                topBlock = top >= sea && (rnd & 6) != 0 || (cold ? lens < 0.62 : lens > 0.7) ? GRAVEL : SAND;
            }
            if ((own == STREAM || own == RIVER || own == BROOK && topBlock != MUD) && pour == Integer.MIN_VALUE && topBlock != MOSSY && !sandy(b)) {
                // Loose stones on the bed, and now and then a boulder standing on it. (None in the sand of a desert.)
                int roll = (int) ((rnd >>> 20) % 1000);
                // (Few: many of them made the bed look like noise.)
                // (And only where the current is strong enough to bring them.)
                int chance = power < 0.3 ? 0 : own == RIVER ? 3 : top > sea + 80 ? 35 : 10;
                if (roll < chance) {
                    if (depth >= 3 && roll < chance / 3) top++;
                    topBlock = ((rnd >>> 40) & 1) == 0 ? COBBLE : MOSSY;
                }
            }
            filler = topBlock == STONE ? STONE : topBlock == CLAY || topBlock == MOSSY || topBlock == COBBLE || topBlock == COARSE ? GRAVEL : topBlock;
        } else if (own == STREAM && top <= nextWet + 1 || own == RIVER && (top <= nextWet + 1 || slope < 1.5 && top >= sea - 1)) {
            // A bar in the river: sand or gravel as far as it lies level with the water, and the ground of the country where it is higher.
            // (Patches of soil, sand and grass among each other looked like dirt.)
            topBlock = sandy(b) || top <= waterTop ? bar(b, style, high, power) : ground(b, Math.min(slope, 0.6), v, x, z, top, r);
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
            topBlock = slope > 1 ? rock(x, z, top, Strata.fold(x, z)) : style < 0.35 && b != Biomes.DESERT ? COARSE : GRAVEL;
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
            if (own == ROCKS || own == CRAG) {
                // (The wall by a fall shows the same layers as the mountain around it. Soil lies only on top of its ledges.)
                r.strata = WET_ROCK;
                r.fold = Strata.fold(x, z);
                r.strataDepth = 6 + (int) Math.min(60, 4 * slope);
                fillerDepth = 0;
            }
            filler = own == CRATER ? MAGMA : own == ASH && soaked != COARSE ? soaked : soaked == CLAY || soaked == GRAVEL || soaked == ANDESITE || soaked == SAND || soaked == RED_SAND ? soaked : own == ROCKS || own == CRAG ? STONE : soaked == COBBLE || soaked == MOSSY ? GRAVEL : DIRT;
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
            boolean earth = own == SOFT || own == EDGE || own == HIGH_EDGE || own == VERGE || own == CUT || own == SCAR || own == DAMP
                    || own == EARTH && slope > 0.5 && (sandy(b) || Strata.hard(top + Strata.fold(x, z)) < 0.75);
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
        // (None in a strong current: weeds stood in the falling water of waterfalls.)
        if (wet && own != LAND && power < 0.58 && pour == Integer.MIN_VALUE && r.slide == 8 && waterTop - top >= 2 && top >= sea - 14
                && topBlock != COBBLE && topBlock != MOSSY && topBlock != STONE) {
            double g = own == LAKE ? 0.65 * blob(0x6EA55L, x / 17.0, z / 17.0) + 0.35 * blob(0x6EA56L, x / 6.0, z / 6.0) : blob(0x6EA55L, x / 10.0, z / 10.0);
            int roll = (int) ((rnd >>> 30) % 100);
            // (In lakes they stand in a belt along the shore, as deep as the light reaches, and thin out below. In rivers fewer where it runs.)
            double from = own == LAKE ? (bareOfPlants(b, top >= sea + 45) + 0.6 * MathUtil.smoothstep(top >= sea + 45 ? 4 : 6, top >= sea + 45 ? 8 : 11, waterTop - top)) : 0.58 + 0.4 * MathUtil.smoothstep(0.3, 0.58, power);
            if (g > from && roll < (topBlock == GRAVEL || topBlock == COARSE ? 25 : 55)) {
                r.plant = waterTop - top >= 3 && roll < 15 ? TALL_SEAGRASS : SEAGRASS;
            }
        }
        if (wet && own == MARSH && pour == Integer.MIN_VALUE && b != Biomes.TAIGA && !Biomes.snowy(b)
                && blob(0x11E1L, x / 9.0, z / 9.0) > 0.5 && (rnd >>> 30) % 100 < 16) {
            r.plant = LILY_PAD;
        }
        // By the banks of a quiet river in wet, warm country leaves float on the water.
        if (wet && (own == RIVER || own == STREAM) && wetland(b) && power < 0.45 && r.slide == 8 && pour == Integer.MIN_VALUE && waterTop - top <= 2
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
        r.rnd = rnd;
    }

    /** How much of the belt of water plants in a lake stays bare: most in cold high ones, least in swamps. */
    private static double bareOfPlants(int b, boolean high) {
        return high ? 0.58 : wetland(b) ? 0.46 : sandy(b) ? 0.6 : 0.53;
    }

    /** Biomes where the shore of a mountain lake is pebbles (elsewhere it is snow, mud or coloured clay). */
    private static boolean beachStones(int b) {
        return b != Biomes.SWAMP && b != Biomes.MANGROVE && b != Biomes.BADLANDS && b != Biomes.WOODED_BADLANDS;
    }

    /** Biomes whose ground is loose sand. */
    private static boolean sandy(int b) {
        return b == Biomes.DESERT || b == Biomes.BADLANDS || b == Biomes.WOODED_BADLANDS;
    }

    /** Dark, wet country: no light sand there, but mud. */
    private static boolean wetland(int b) {
        return b == Biomes.SWAMP || b == Biomes.MANGROVE || b == Biomes.DARK_FOREST || b == Biomes.JUNGLE || b == Biomes.SPARSE_JUNGLE || b == Biomes.BAMBOO;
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
                    belt >= BED ? (style < 0.58 ? GRAVEL : SAND) : style < 0.36 ? -1 : belt == STRIP ? COARSE : style < 0.48 ? MUD : style < 0.58 ? GRAVEL : SAND;
            case Biomes.TAIGA, Biomes.OLD_SPRUCE, Biomes.OLD_PINE, Biomes.MONTANE_FOREST ->
                    belt >= BED ? GRAVEL : style < 0.36 ? -1 : belt == STRIP ? (style < 0.55 ? PODZOL : COARSE) : style < 0.5 ? MUD : GRAVEL;
            case Biomes.FOREST, Biomes.FLOWER_FOREST, Biomes.BIRCH_FOREST, Biomes.OLD_BIRCH ->
                    belt >= BED ? GRAVEL : style < 0.36 ? -1 : belt == STRIP ? COARSE : style < 0.5 ? MUD : GRAVEL;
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

    /** The bed of a river: one kind, and another in the deep. */
    private static int riverBed(int b, double style, double soft, boolean high, int depth) {
        // (One kind for a long stretch. In patches, the pale ones lay there like slabs of ice.)
        if (!sandy(b) && depth + 3 * (soft - 0.5) > 5) return wetland(b) ? CLAY : high ? GRAVEL : style < 0.5 ? CLAY : shore(b, style, high, BED);
        return shore(b, style, high, BED);
    }

    /**
     * What the current makes of the bed the country would give the river: mud and clay stay where it hardly moves, it
     * takes them away where it runs, and in a torrent only gravel and stones are left. A boundary between two of them
     * lies far from the next, for the current changes little by little.
     */
    private static int washed(int b, int bed, double power, double soft, int depth, double ragged) {
        double p = power + 0.12 * (soft - 0.5);
        if (sandy(b)) return p > 0.8 ? GRAVEL : bed;
        // (In the deep pool under a fall the fine stuff settles; the stones lie where it gets shallow again.)
        if (p > 0.74) return depth > 3 ? (soft < 0.42 && depth + ragged > 4.4 ? SAND : GRAVEL) : soft < 0.33 ? COBBLE : GRAVEL;
        if (p > 0.5) return GRAVEL;
        if (p > 0.26) return bed == MUD || bed == CLAY && depth < 5 ? SAND : bed;
        return wetland(b) ? MUD : depth > 3 ? (soft < 0.5 ? CLAY : MUD) : SAND;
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

    /**
     * What lies among the main ground of a bed: lenses some blocks wide of a kind that goes with it in colour and that a current
     * of this strength leaves there. (One kind alone for a hundred blocks looked empty; block by block it would be noise.)
     */
    private static int mixed(int bed, int b, double power, int x, int z) {
        double n = islands(0x5EE3L, x, z, 13);
        if (n < 0.63) return bed;
        // (One other kind at a place, close in colour. With two, and brown earth among them, the bed was spotted like camouflage.)
        return switch (bed) {
            case GRAVEL -> power > 0.6 ? STONE : power > 0.3 ? ANDESITE : wetland(b) ? MUD : SAND;
            case SAND -> sandy(b) ? SANDSTONE : power > 0.35 ? GRAVEL : CLAY;
            case RED_SAND -> TERRACOTTA;
            case CLAY -> SAND;
            case MUD -> wetland(b) ? DIRT : CLAY;
            case DIRT -> COARSE;
            default -> bed;
        };
    }

    /** What a bar in the bend of a river is made of: sand, but pebbles where the current is strong and in cold and high country. */
    private static int bar(int b, double style, boolean high, double power) {
        int own = shore(b, style, high, ON_BAR);
        boolean mild = b == Biomes.PLAINS || b == Biomes.SUNFLOWER_PLAINS || b == Biomes.CHERRY || b == Biomes.STEPPE || b == Biomes.MEADOW_STEPPE || b == Biomes.FOREST || b == Biomes.FLOWER_FOREST || b == Biomes.BIRCH_FOREST || b == Biomes.OLD_BIRCH;
        return own == GRAVEL && mild && power < 0.62 ? SAND : own;
    }

    /** The foot of a bank the river cuts into: stones in the mountains, elsewhere bare soil, in places grown over. */
    private static int cutSoil(int b, boolean high, double soft) {
        return high ? (soft < 0.4 ? STONE : soft < 0.68 ? COBBLE : -1) : -1;
    }

    /** Where the water of a fall strikes the bed: bare rock, mossy in places, with gravel in its hollows. */
    private static int underFall(int x, int z, int top, double soft) {
        return soft < 0.34 ? MOSSY : soft > 0.66 ? GRAVEL : rock(x, z, top, Strata.fold(x, z));
    }

    /** Wet rock right by a waterfall, mossy in places. */
    private static int fallRock(int b, int x, int z, int top, long rnd) {
        // (In patches: moss where the spray keeps it wet, and else the rock of the layer that lies there. Mixed block by block it looked like noise.)
        double green = blob(0xFA11L, x / 5.5, z / 5.5) + 0.2 * (Hash.unit(Hash.mix(rnd + 9)) - 0.5);
        if (green > 0.5 && !Biomes.snowy(b) && !sandy(b)) return green > 0.6 ? MOSS : MOSSY;
        return (rnd >>> 9 & 15) < 2 ? COBBLE : rock(x, z, top, Strata.fold(x, z));
    }

    /** A ledge in the cliff beside a waterfall: grass and moss of the country on most of them, bare rock on the others. */
    private static int ledge(int b, int x, int z, int top, double slope, double v, Result r) {
        double green = blob(0xFA12L, x / 7.0, z / 7.0) + 0.3 * (v - 0.5);
        // (Soil keeps to true ledges. On every block of a steep wall it was brown specks.)
        return green < 0.38 || slope > 1.1 && !Biomes.snowy(b) ? rock(x, z, top, Strata.fold(x, z)) : green > 0.68 && !Biomes.snowy(b) ? MOSS : ground(b, Math.min(slope, 0.6), v, x, z, top, r);
    }

    /**
     * Whether block y in the side of a cliff by a waterfall is gone: right under a hard layer the soft one has crumbled
     * away, one block deep all along the cliff. (h, water, k and stride as for {@link #decide}, with its result.)
     */
    public static boolean groove(double[] h, int[] water, int k, int stride, int x, int z, int y, Result r) {
        double at = y + 0.5 + r.fold;
        if (Strata.hard(at) >= 0.5 || Strata.hard(at + 1) < 0.5 && (Strata.hard(at + 2) < 0.5 || blob(0xFA14L, x / 6.0, z / 6.0) < 0.5)) return false;
        boolean open = false;
        int held = 0;
        for (int q = 0; q < 4; q++) {
            int m = q == 0 ? k + 1 : q == 1 ? k - 1 : q == 2 ? k + stride : k - stride, top = (int) Math.floor(h[m]);
            if (top < y && water[m] >= y) return false; // it holds this water
            open |= Math.max(top, water[m]) < y;
            if (top >= r.top - 1) held++;
        }
        return open && held > 1; // (or what is over it would hang in the air)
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

    /**
     * What shows here and there in the damp soil by the water, by how wet the country is: mud, roots
     * and moss in forests, a little bare soil in open grassland; -1 where the ground stays as it is.
     */
    private static int dampSoil(int b, double u, double stretch) {
        return switch (b) {
            case Biomes.JUNGLE, Biomes.SPARSE_JUNGLE, Biomes.BAMBOO, Biomes.DARK_FOREST, Biomes.SWAMP ->
                    stretch < 0.5 ? (u < 0.36 ? MUD : -1) : u > 0.64 ? MOSS : -1;
            case Biomes.FOREST, Biomes.FLOWER_FOREST, Biomes.BIRCH_FOREST, Biomes.OLD_BIRCH, Biomes.CHERRY, Biomes.TAIGA,
                 Biomes.OLD_SPRUCE, Biomes.OLD_PINE, Biomes.MONTANE_FOREST ->
                    stretch > 0.6 && u > 0.7 ? MOSS : -1;
            // (Where a brook comes out of the sand it is green around it.)
            case Biomes.DESERT, Biomes.SEMI_DESERT, Biomes.BADLANDS, Biomes.WOODED_BADLANDS -> u < 0.6 ? GRASS : u > 0.72 ? COARSE : -1;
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
            case Biomes.DESERT, Biomes.SEMI_DESERT, Biomes.SAVANNA, Biomes.SAVANNA_PLATEAU -> {
                return v < 0.64 ? SAND : GRAVEL;
            }
            default -> {
                if (rocky) return v < 0.4 ? STONE : stretch < 0.6 || v > 0.62 ? GRAVEL : COBBLE;
                return stretch < 0.45 && v < 0.55 ? DIRT : GRAVEL;
            }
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
        double limit = b == Biomes.STONY_PEAKS ? 0.3 : b == Biomes.JAGGED_PEAKS ? 0.95 : b == Biomes.ALPINE_MEADOW || snow ? 1.05 : 1.45;
        if (steep > limit) {
            r.strata = ROCK;
            r.fold = Strata.fold(x, z);
            r.strataDepth = 6 + (int) Math.min(60, 3 * slope);
            // Loose stones on the gentler of the bare slopes.
            return b == Biomes.STONY_PEAKS && steep < 0.8 && v > 0.62 ? GRAVEL : rock(x, z, top, r.fold);
        }
        if (snow) return b == Biomes.FROZEN_PEAKS && slope < 0.6 && islands(0x1CE5L, x, z, 34) > 0.74 ? PACKED_ICE : SNOW; // (one field in a hollow, no spots on the steep)
        // Soil thins out before the bare rock. (High up it is rubble: couloirs are grey, not brown.)
        if (steep > limit - 0.18 && v < 0.5) return b == Biomes.STONY_PEAKS || Biomes.snowy(b) || b == Biomes.ALPINE_MEADOW || top >= EngineSettings.SEA_LEVEL + 100 ? GRAVEL : COARSE;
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
            case Biomes.MANGROVE -> MUD;
            default -> GRASS;
        };
    }
}
