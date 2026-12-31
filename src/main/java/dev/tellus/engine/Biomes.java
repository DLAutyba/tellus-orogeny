package dev.tellus.engine;

/**
 * Which biome grows on a column: from the temperature at its height, the humidity, the water and
 * the shape of the land. Pure Java; the game's biome source turns the numbers into biomes.
 *
 * <p>Up a mountain the belts follow each other as on real ones, because the air gets colder: leaf
 * forest, conifers, a ragged treeline, alpine meadow, bare rock, snow. A hot, dry foot gives other
 * lower belts than a cool, wet one, and in cold lands the treeline comes down to the plains.
 */
public final class Biomes {
    private Biomes() {}

    public static final int PLAINS = 0, SUNFLOWER_PLAINS = 1, FOREST = 2, FLOWER_FOREST = 3, BIRCH_FOREST = 4,
            OLD_BIRCH = 5, DARK_FOREST = 6, SWAMP = 7, MANGROVE = 8, TAIGA = 9, OLD_SPRUCE = 10, OLD_PINE = 11,
            SNOWY_PLAINS = 12, SNOWY_TAIGA = 13, ICE_SPIKES = 14, SAVANNA = 15, SAVANNA_PLATEAU = 16,
            WINDSWEPT_SAVANNA = 17, SPARSE_JUNGLE = 18, JUNGLE = 19, BAMBOO = 20, DESERT = 21, BADLANDS = 22,
            WOODED_BADLANDS = 23, CHERRY = 24, MONTANE_FOREST = 25, ALPINE_MEADOW = 26, STONY_PEAKS = 27,
            SNOWY_SLOPES = 28, FROZEN_PEAKS = 29, JAGGED_PEAKS = 30, GROVE = 31, STEPPE = 32, SEMI_DESERT = 33, TUNDRA = 34,
            RIVER = 35, FROZEN_RIVER = 36, BEACH = 37, SNOWY_BEACH = 38, STONY_SHORE = 39, OCEAN = 40, DEEP_OCEAN = 41,
            COLD_OCEAN = 42, DEEP_COLD_OCEAN = 43, FROZEN_OCEAN = 44, DEEP_FROZEN_OCEAN = 45, LUKEWARM_OCEAN = 46,
            DEEP_LUKEWARM_OCEAN = 47, WARM_OCEAN = 48,
            JUNGLE_RIVER = 49, DARK_RIVER = 50, MOUNTAIN_RIVER = 51, DRY_RIVER = 52, TAIGA_RIVER = 53, CLEAR_RIVER = 54,
            MEADOW_STEPPE = 55, FOOTHILL_RIVER = 56, WET_MEADOW = 57,
            PEAT_BOG = 58;

    private static final String[] NAMES = {
            "plains", "sunflower_plains", "forest", "flower_forest", "birch_forest", "old_growth_birch_forest",
            "dark_forest", "swamp", "mangrove_swamp", "taiga", "old_growth_spruce_taiga", "old_growth_pine_taiga",
            "snowy_plains", "snowy_taiga", "ice_spikes", "savanna", "savanna_plateau", "windswept_savanna",
            "sparse_jungle", "jungle", "bamboo_jungle", "desert", "badlands", "wooded_badlands", "cherry_grove",
            "tellus_orogeny:montane_forest", "tellus_orogeny:alpine_meadow", "stony_peaks", "snowy_slopes", "frozen_peaks",
            "jagged_peaks", "grove", "tellus_orogeny:steppe", "tellus_orogeny:semi_desert", "tellus_orogeny:tundra", "river", "frozen_river", "beach", "snowy_beach", "stony_shore", "ocean",
            "deep_ocean", "cold_ocean", "deep_cold_ocean", "frozen_ocean", "deep_frozen_ocean", "lukewarm_ocean",
            "deep_lukewarm_ocean", "warm_ocean", "tellus_orogeny:jungle_river", "tellus_orogeny:dark_river", "tellus_orogeny:mountain_river",
            "tellus_orogeny:dry_river", "tellus_orogeny:taiga_river", "tellus_orogeny:clear_river",
            "tellus_orogeny:meadow_steppe", "tellus_orogeny:foothill_river", "tellus_orogeny:wet_meadow",
            "tellus_orogeny:peat_bog"};

    public static int count() {
        return NAMES.length;
    }

    /** Biome id for the game, like minecraft:plains. */
    public static String name(int biome) {
        String n = NAMES[biome];
        return n.indexOf(':') < 0 ? "minecraft:" + n : n;
    }

    /** Water at least this wide has the river biome: a brook has the colour of the river it runs into. */
    private static final double BROOK_WIDTH = 1.4;

    /** Whether this is one of the rivers without ice. */
    public static boolean isRiver(int b) {
        return b == RIVER || b >= JUNGLE_RIVER && b <= CLEAR_RIVER || b == FOOTHILL_RIVER;
    }

    /**
     * What a river or a lake is like in this climate: murky green in the jungle, brown as tea in wet dark woods, pale green
     * with silt in dry country, dark blue in the taiga, turquoise with the dust of rock below glaciers and high mountains, and
     * between all of them clear. (The game's own bright blue is none of these: next to it each of the others began at a line.)
     * (By the climate alone and not by the biome beside it, which may be another every hundred blocks. And by the rain, for by
     * the water itself even the desert is moist.)
     */
    private static int water(TerrainEngine.Column c, double t0, double t) {
        double rain = c.rain;
        if (t < CONIFERS) return t0 > 8.5 || t0 > 5 && t < TREELINE ? MOUNTAIN_RIVER : TAIGA_RIVER;
        // (Between turquoise and clear lies a belt of the colour in between: a fall often ends in the other one.)
        if (t < CONIFERS + 2.5 && t0 > 8.5) return FOOTHILL_RIVER;
        // (The hotter, the less rain it takes, as for the jungle itself: in thin jungle the rivers stayed blue.)
        if (t > 17.5 && rain > Math.max(0.41, 0.62 - 0.06 * (t - 17.5))) return JUNGLE_RIVER;
        if (t > 13.5 && rain < (t > 17 ? 0.4 : 0.24)) return DRY_RIVER;
        return rain > 0.64 ? DARK_RIVER : CLEAR_RIVER;
    }

    /** Colder than this no forest grows: the treeline. */
    static final double TREELINE = 1.5;
    /** Colder than this only conifers grow. */
    static final double CONIFERS = 6.5;

    /** The biome of a sampled column (climate included). */
    static int pick(Climate climate, TerrainEngine.Column c, double x, double z) {
        int sea = EngineSettings.SEA_LEVEL;
        double y = c.height;
        double wobble = climate.wobble(x, z);
        // Ragged borders of the belts on mountains.
        double t0 = c.temperature + climate.ragged(wobble, y);
        double t = climate.at(t0, y);
        double h = c.humidity + 0.02 * wobble;

        // (A bar that stands out of the water has the grass of the country around it.)
        boolean river = c.riverWidth >= BROOK_WIDTH && !c.offshore && c.waterTop > Math.floor(c.height);
        int water = river || c.lake ? water(c, t0, climate.at(t0, Math.max(y, c.waterTop))) : RIVER;
        if (river || c.lake) {
            // Fish live here, and nothing is built on it. Frozen exactly where the land around it
            // lies under snow, or a river in a snowy plain would be ice and open water by turns.
            y = Math.max(y, c.waterTop);
            int land = c.country = land(climate, c, x, z, wobble, t0, climate.at(t0, y), h, y);
            if (river && !snowy(land)) {
                int colour = water;
                c.country = mingled(climate, c, x, z, climate.at(t0, y), y, land);
                return colour;
            }
            // (The middle of a deep lake stays open, unless the country is very cold.)
            if (snowy(land)) return c.rush || c.lake && c.waterTop - c.height > iceOver(climate.at(t0, y), climate.variety(x, z)) ? water : FROZEN_RIVER;
            return !river && (land == SWAMP || land == MANGROVE) ? land : water;
        }
        if (c.volcano.bare() && c.height >= EngineSettings.SEA_LEVEL) return c.country = STONY_PEAKS;
        // (By a waterfall the water is too fast for ice, and its spray melts the snow.)
        if (c.rush && y >= sea - 1 && snowy(c.country = land(climate, c, x, z, wobble, t0, t, h, y))) return RIVER;
        // (Low ground far from the coast is a pond, not a piece of ocean.)
        if (!c.flood && y < sea - 1 && c.continent > 0.05) return snowy(c.country = land(climate, c, x, z, wobble, t0, climate.at(t0, sea), h, sea)) ? FROZEN_RIVER : RIVER;
        if (!c.flood && y < sea - 1) return ocean(t0, y < sea - 28);
        if (Surface.isBeach(c)) {
            // (Snow lies on the beach exactly where it lies on the land behind it.)
            return snowy(land(climate, c, x, z, wobble, t0, t, h, y)) ? SNOWY_BEACH : c.hillSize > Surface.ROCKY_COAST ? STONY_SHORE : BEACH;
        }
        int land = onFloor(c, x, z, land(climate, c, x, z, wobble, t0, t, h, y));
        // The game knows one biome for four by four blocks and colours the water by it: the strip along a river with water of its own
        // belongs to the river, or its edges would be blue.
        // (And so does still water: an old bend beside the river it was cut from.)
        if ((c.beside < 2.9 || !c.offshore && c.waterTop > Math.floor(c.height)) && !c.dryBed && !(c.salt && salty(land)) && land != SWAMP && land != MANGROVE && !snowy(land)) {
            // (The ground by the water mingles at a border like the rest of it: there the soil of a swamp ended at a line, or went on alone along the river.)
            int colour = water(c, t0, t);
            c.country = mingled(climate, c, x, z, t, y, land);
            return colour;
        }
        return mingled(climate, c, x, z, t, y, land);
    }

    /** Where a lake without a way out leaves a crust of salt. */
    static boolean salty(int b) {
        return b == DESERT || b == BADLANDS || b == WOODED_BADLANDS;
    }

    /**
     * Two kinds of country reach into each other for some twenty-five blocks on both sides of their border, on mountains a little more: a column
     * takes the kind of a place a little way off, mostly a very short one, so the deeper in, the rarer. A small patch among another
     * kind mixes less, or there would be nothing left of it. (Snow has its own ragged edge: see {@link Climate#snow}.)
     */
    private static int mingled(Climate climate, TerrainEngine.Column c, double x, double z, double t, double y, int own) {
        if (own == SWAMP && c.flood || own == MANGROVE || c.volcano.bare()) return own;
        double steep = Math.max(MathUtil.smoothstep(0.15, 0.5, c.rugged), MathUtil.smoothstep(EngineSettings.SEA_LEVEL + 50, EngineSettings.SEA_LEVEL + 120, y));
        double reach = MathUtil.lerp(steep, 26, 34);
        double dx = aside(0x3A1L, x, z), dz = aside(0x3A5L, x, z), up = aside(0x3A9L, x, z) * MathUtil.lerp(steep, 0.5, 6);
        double temperature = c.temperature, humidity = c.humidity, rain = c.rain, green = c.green;
        int other = there(climate, c, x + reach * dx, z + reach * dz, y + up, humidity - rain);
        double greenThere = c.green;
        // (Between grass and sand there is always semi-desert, in their patches too.)
        if (other == DESERT && own != DESERT && own != SEMI_DESERT && !red(own) || own == DESERT && other != DESERT && other != SEMI_DESERT && !red(other)) other = SEMI_DESERT;
        if (other != own && snowy(other) == snowy(own) && other != MANGROVE) {
            // How much of the country around is of the rarer kind?
            int mine = 0, its = 0;
            for (int q = 0; q < 8; q++) {
                c.temperature = temperature;
                int b = there(climate, c, x + 60 * StrictMath.cos(q * Math.PI / 4), z + 60 * StrictMath.sin(q * Math.PI / 4), y, humidity - rain);
                if (b == own) mine++;
                else if (b == other) its++;
            }
            double far = Math.sqrt(dx * dx + dz * dz), room = Math.min(mine, its) / 3.0;
            if (far > Math.min(1, room)) other = own;
        } else {
            other = own;
        }
        c.temperature = temperature;
        c.humidity = humidity;
        c.rain = rain;
        c.green = other == own ? green : greenThere;
        return other;
    }

    private static boolean red(int b) {
        return b == BADLANDS || b == WOODED_BADLANDS;
    }

    /** What would grow at another place on ground as high as here. Changes the climate of the column. */
    private static int there(Climate climate, TerrainEngine.Column c, double x, double z, double y, double more) {
        climate.sample(x, z, c);
        c.humidity = c.rain + more;
        double wobble = climate.wobble(x, z), t0 = c.temperature + climate.ragged(wobble, y);
        return onFloor(c, x, z, land(climate, c, x, z, wobble, t0, climate.at(t0, y), c.humidity + 0.02 * wobble, y));
    }

    /** How far to the side a column looks, -1..1, mostly near 0: patches a dozen blocks wide by the border, with small ones around them. */
    private static double aside(long salt, double x, double z) {
        double n = 0.5 * Surface.blob(salt, (0.8 * x + 0.6 * z) / 13, (0.8 * z - 0.6 * x) / 13) + 0.3 * Surface.blob(salt + 1, (0.36 * x - 0.93 * z) / 5, (0.93 * x + 0.36 * z) / 5)
                + 0.2 * Surface.blob(salt + 2, (0.95 * x + 0.31 * z) / 2.2, (0.95 * z - 0.31 * x) / 2.2);
        n = MathUtil.clamp(4 * (n - 0.5), -1, 1);
        return n * (0.5 + 0.5 * Math.abs(n));
    }

    /** On the floor of a broad river valley woods open up into meadows: high water stands there in spring. */
    private static int onFloor(TerrainEngine.Column c, double x, double z, int b) {
        boolean wood = b == FOREST || b == BIRCH_FOREST || b == OLD_BIRCH || b == DARK_FOREST || b == TAIGA || b == OLD_SPRUCE || b == OLD_PINE || b == MONTANE_FOREST || b == SNOWY_TAIGA;
        if (!wood || c.floor < 0.4) return b;
        if (Surface.islands(0xF100DL, x, z, 95) < 0.45 + 0.3 * (1 - c.floor)) return b;
        return b == SNOWY_TAIGA ? SNOWY_PLAINS : b == MONTANE_FOREST ? ALPINE_MEADOW : PLAINS;
    }

    /** The depth up to which a lake is frozen over: shallow water by the shore first, in hard cold all of it. */
    private static double iceOver(double t, double variety) {
        double cold = (TREELINE - t) / 9 + 0.35 * variety;
        return 2.5 + 5 * MathUtil.clamp(cold, 0, 1) + 60 * MathUtil.smoothstep(0.55, 0.9, cold);
    }

    /** What grows on dry land with temperature t (t0 at sea level) and humidity h, at height y. */
    private static int land(Climate climate, TerrainEngine.Column c, double x, double z, double wobble, double t0, double t, double h, double y) {
        int sea = EngineSettings.SEA_LEVEL;
        double variety = climate.variety(x, z);
        h = byWater(c, t, h);
        if (t > 16 && c.alone > 4 && h < 0.6) h -= 0.14 * MathUtil.smoothstep(4, 18, c.alone); // (bare rock holds no water)
        if (t < TREELINE) return cold(c, t0, t, h, climate.usual(y), variety);
        if (c.flood && t > 8) return t > 19 ? MANGROVE : SWAMP; // (land under water by a river: see Hydrology#boggy)
        // (And the banks that a river in wet low country floods from time to time.)
        if (t > 8 && h > 0.62 && c.roots > 0.3 && c.hillSize < 26 && y + 2.5 * wobble < sea + 9) return t > 19 ? MANGROVE : SWAMP;
        if (t < PEAT_WARMEST && peat(climate, c, x, z, wobble, t, y)) return PEAT_BOG;
        int bog = bog(climate, c, x, z, wobble, t, y);
        if (bog == 2) return t > 19 && y + 2 * wobble < sea + 6 ? MANGROVE : SWAMP;
        if (bog == 1) return WET_MEADOW;
        // A border at one height alone is a contour line: straight and smooth on an even slope.
        boolean valley = climate.usual(y) + 14 * wobble < sea + 120;
        if (t < CONIFERS) {
            if (t0 > 8.5) {
                // The conifer belt on mountains, opening up towards the treeline.
                // (Dry mountains are open country, with woods only here and there.)
                double open = 0.55 - 1.5 * MathUtil.smoothstep(0.36, 0.2, h);
                return variety > open || t < TREELINE + 1.6 && variety > 0.1 ? ALPINE_MEADOW : MONTANE_FOREST;
            }
            // (The last woods stand in islands in the tundra.)
            if (t < TREELINE + 1.7 && variety > 0.75 - 0.9 * (TREELINE + 1.7 - t)) return TUNDRA;
            // (Between yellow steppe and dark conifers there is always a strip of green grass.)
            if (h < 0.265 && t > 4.2) return h < 0.225 && t0 < 8 ? STEPPE : MEADOW_STEPPE;
            if (h < 0.3 && t > 3.2) return PLAINS;
            if (h > 0.68) return variety > 0 ? OLD_SPRUCE : OLD_PINE;
            return TAIGA;
        }
        if (t < 15.5) {
            // (On the cold side of a desert too the steppe never begins right at the sand.)
            if (t > 13 && h < 0.2) return h < 0.11 && t > 13.8 ? DESERT : SEMI_DESERT;
            // (The colour of the grass goes over from yellow to green by way of meadow steppe: between two kinds alone it was a line.)
            if (h < 0.285) return h < 0.24 && t > CONIFERS + 1.1 ? STEPPE : MEADOW_STEPPE;
            if (h < 0.33) return variety > 0.5 ? SUNFLOWER_PLAINS : PLAINS;
            // Meadows on the lower mountain slopes, now and then with cherry trees.
            // (Around the cherry trees lies a glade: their grass is much lighter than that of the woods.)
            if (t0 - t > 5.1 && t < 10.45 && variety > 0.38) {
                boolean inside = t0 - t > 5.5 && t < 10 && variety > 0.42;
                if (h > 0.4 && h < 0.72) return inside ? CHERRY : PLAINS;
                if (inside) return ALPINE_MEADOW;
            }
            if (h < 0.43) return variety > -0.05 ? FOREST : PLAINS;
            if (variety < -0.62) return PLAINS; // clearings
            // (High up in the game's own taiga it snows, however mild the country: white trees stood among green ones.)
            if (t < 9.5) return variety > 0.2 ? BIRCH_FOREST : h > 0.66 ? OLD_BIRCH : variety < -0.25 ? y + 10 * wobble > 135 ? MONTANE_FOREST : TAIGA : FOREST;
            // (Dark forests, with their giant mushrooms, belong in valleys, not on ridges.)
            if (h > 0.7) return valley ? DARK_FOREST : variety > 0 ? OLD_BIRCH : FOREST;
            return variety > 0.6 ? FLOWER_FOREST : variety < -0.42 ? BIRCH_FOREST : FOREST;
        }
        if (t < 21) {
            if (h < 0.27) return t > 19.8 && orange(c, x, z, t, wobble, variety) ? BADLANDS : h < 0.18 ? DESERT : SEMI_DESERT;
            if (h < 0.4) return t < 17.2 - 2 * c.roots ? h < 0.305 ? STEPPE : h < 0.35 ? MEADOW_STEPPE : PLAINS : h < 0.385 ? SAVANNA : MEADOW_STEPPE;
            if (h < 0.425) return MEADOW_STEPPE;
            if (h < 0.5) return h > 0.44 && variety > 0 ? FOREST : PLAINS;
            // (Between grassland and jungle there is always a strip of the kind in between.)
            if (h < 0.72) return variety < -0.6 && h < 0.65 ? PLAINS : FOREST;
            return t > 18 ? SPARSE_JUNGLE : valley ? DARK_FOREST : FOREST;
        }
        if (h < 0.4) {
            // Deserts: sand on the low ground, bare layered rock on tables and in dry mountains.
            if (orange(c, x, z, t, wobble, variety)) return h > 0.2 && y > 190 ? WOODED_BADLANDS : BADLANDS;
            return h < 0.3 ? DESERT : SEMI_DESERT;
        }
        if (h < 0.55) return c.plateau > 0.5 ? SAVANNA_PLATEAU : c.rugged > 0.45 ? WINDSWEPT_SAVANNA : SAVANNA;
        if (h < 0.7) return variety < -0.5 && h < 0.63 ? SAVANNA : SPARSE_JUNGLE;
        return variety > 0.5 ? BAMBOO : JUNGLE;
    }

    /** Warmer than this moss rots as fast as it grows: no peat. */
    private static final double PEAT_WARMEST = 9.6;

    /**
     * Peat bogs: open moss country where it is cold, wet and level. Sphagnum piles up there faster than it rots, so no wood
     * grows but a few dwarfs. More of them the more it rains; along their edges the woods stand around them.
     */
    private static boolean peat(Climate climate, TerrainEngine.Column c, double x, double z, double wobble, double t, double y) {
        double rain = c.rain + 0.02 * wobble;
        if (rain < 0.42) return false;
        double level = (1 - MathUtil.smoothstep(12, 30, c.hillSize)) * (1 - MathUtil.smoothstep(0.08, 0.25, c.rugged)) * (1 - MathUtil.smoothstep(90, 140, y - EngineSettings.SEA_LEVEL));
        double much = level * MathUtil.smoothstep(0.42, 0.7, rain) * MathUtil.smoothstep(TREELINE, TREELINE + 1.2, t) * (1 - MathUtil.smoothstep(PEAT_WARMEST - 1.6, PEAT_WARMEST, t + 0.5 * wobble));
        if (much < 0.05) return false;
        double at = Surface.islands(0x9EA7L, x, z, 330);
        if (at < MathUtil.lerp(much, 0.84, 0.42)) return false;
        much *= 1 - MathUtil.smoothstep(4, 9, climate.unevenness(x, z, c.map));
        return much >= 0.05 && at > MathUtil.lerp(much, 0.84, 0.42);
    }

    /**
     * Bogs: 2 a swamp, 1 the wet meadow around it, 0 none. They come from the rain and lie where it cannot run off, on
     * level ground at any height, not only by the sea: the more rain, the more of the country they take. (By the rain alone,
     * without the moisture of the water nearby, or every swamp would lie at a shore.)
     */
    private static int bog(Climate climate, TerrainEngine.Column c, double x, double z, double wobble, double t, double y) {
        double rain = c.rain + 0.02 * wobble;
        if (rain < 0.5 || t < 8 || t > 25) return 0;
        double level = (1 - MathUtil.smoothstep(12, 30, c.hillSize)) * (1 - MathUtil.smoothstep(0.08, 0.25, c.rugged)) * (1 - MathUtil.smoothstep(90, 140, y - EngineSettings.SEA_LEVEL));
        double much = level * MathUtil.smoothstep(0.5, 0.78, rain) * MathUtil.smoothstep(8, 9.5, t) * (1 - MathUtil.smoothstep(23, 25, t));
        if (much < 0.05) return 0;
        double at = Surface.islands(0xB0661L, x, z, 260);
        if (at < MathUtil.lerp(much, 0.86, 0.46) - 0.12) return 0;
        // (Water runs off a slope.)
        much *= 1 - MathUtil.smoothstep(4, 9, climate.unevenness(x, z, c.map));
        if (much < 0.05) return 0;
        double from = MathUtil.lerp(much, 0.86, 0.46);
        return at > from ? 2 : at > from - 0.12 ? 1 : 0;
    }

    /**
     * The water of rivers and lakes turns dry country into open grassland with single acacias, not into green meadows and
     * woods: the air stays dry. So between the bank and the sand there is always savanna and then semi-desert.
     */
    private static double byWater(TerrainEngine.Column c, double t, double h) {
        c.green = 0;
        if (t < 13) return h;
        double sand = t < 15.5 ? 0.11 : t < 21 ? 0.18 : 0.3, most = t < 15.5 ? 0.245 : t < 17.2 - 2 * c.roots ? 0.31 : t < 21 ? 0.385 : 0.5;
        double grass = t < 15.5 ? 0.2 : t < 21 ? 0.27 : 0.4, near = c.roots * (1 - MathUtil.smoothstep(4, 18, c.alone)); // (Nor does it climb a lone rock: grey stone stood in the middle of red towers.)
        h = Math.max(h, near < 0.12 ? sand * near / 0.12 : near < 0.62 ? MathUtil.lerp((near - 0.12) / 0.5, sand, grass) : MathUtil.lerp((near - 0.62) / 0.38, grass, most));
        c.green = MathUtil.clamp((h - sand) / (grass - sand), 0, 1);
        return Math.min(h, MathUtil.lerp(MathUtil.smoothstep(sand, sand + 0.12, c.rain), most, 1));
    }

    /**
     * Whether dry hot country here has the orange ground of badlands. With a ragged border: the mountains' own field is so smooth
     * that it drew an ellipse, and one height alone a contour line. So the border has bays, and patches of each lie in the other.
     */
    private static boolean orange(TerrainEngine.Column c, double x, double z, double t, double wobble, double variety) {
        double bays = Surface.islands(0xBAD1L, x, z, 120) - 0.5, patches = Surface.islands(0xBAD5L, x, z, 28) - 0.5;
        if (t + 4.5 * bays + 2 * patches < 21 - 4 * MathUtil.smoothstep(4, 18, c.alone)) return false;
        double edge = 0.12 * wobble + 0.1 * variety - 0.35 * bays - 0.16 * patches;
        return c.plateau > 0.35 + edge || c.rugged > 0.3 + edge || c.hillSize > 80 * (1 + edge);
    }

    /** Where the snow of cold lowlands begins, beyond a belt of tundra. */
    private static final double LASTING_SNOW = -1.6;

    /**
     * Colder than this (at the place itself) snow lies all year. In cold countries it comes soon after the last
     * trees; the milder the country, the more bare belts of meadow and rock lie between. On mountains that catch the
     * rain it lies some twenty blocks lower, for more of it falls than melts, and on those behind them as much higher.
     */
    static double snowLine(double t0, double rain) {
        return MathUtil.lerp(MathUtil.smoothstep(3.5, 7.5, t0), LASTING_SNOW, -3.4 + 3.4 * MathUtil.clamp(rain - 0.4, -0.4, 0.4));
    }

    /** Beyond the treeline: tundra in cold lowlands, the alpine belts on mountains. */
    private static int cold(TerrainEngine.Column c, double t0, double t, double h, double y, double variety) {
        boolean low = t0 < 5 && y < EngineSettings.SEA_LEVEL + 110;
        if (t >= snowLine(t0, c.rain)) return low ? TUNDRA : t > -1 ? ALPINE_MEADOW : STONY_PEAKS;
        if (low) {
            if (t > -4.3 && h > 0.34 && variety > -0.5) return SNOWY_TAIGA;
            return t < -3.5 && h > 0.62 && variety > 0.62 ? ICE_SPIKES : SNOWY_PLAINS;
        }
        if (t > -6.5) return SNOWY_SLOPES;
        return variety > 0 ? JAGGED_PEAKS : FROZEN_PEAKS;
    }

    private static int ocean(double t0, boolean deep) {
        if (t0 < -1) return deep ? DEEP_FROZEN_OCEAN : FROZEN_OCEAN;
        if (t0 < 6) return deep ? DEEP_COLD_OCEAN : COLD_OCEAN;
        if (t0 < 15) return deep ? DEEP_OCEAN : OCEAN;
        if (t0 < 22) return deep ? DEEP_LUKEWARM_OCEAN : LUKEWARM_OCEAN;
        return deep ? DEEP_LUKEWARM_OCEAN : WARM_OCEAN;
    }

    /** True where snow lies on the ground. */
    public static boolean snowy(int b) {
        return switch (b) {
            case SNOWY_PLAINS, SNOWY_TAIGA, ICE_SPIKES, SNOWY_SLOPES, FROZEN_PEAKS, JAGGED_PEAKS, GROVE, FROZEN_RIVER, SNOWY_BEACH -> true;
            default -> false;
        };
    }
}
