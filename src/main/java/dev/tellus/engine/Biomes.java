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
            DEEP_LUKEWARM_OCEAN = 47, WARM_OCEAN = 48;

    private static final String[] NAMES = {
            "plains", "sunflower_plains", "forest", "flower_forest", "birch_forest", "old_growth_birch_forest",
            "dark_forest", "swamp", "mangrove_swamp", "taiga", "old_growth_spruce_taiga", "old_growth_pine_taiga",
            "snowy_plains", "snowy_taiga", "ice_spikes", "savanna", "savanna_plateau", "windswept_savanna",
            "sparse_jungle", "jungle", "bamboo_jungle", "desert", "badlands", "wooded_badlands", "cherry_grove",
            "tellus_orogeny:montane_forest", "tellus_orogeny:alpine_meadow", "stony_peaks", "snowy_slopes", "frozen_peaks",
            "jagged_peaks", "grove", "tellus_orogeny:steppe", "tellus_orogeny:semi_desert", "tellus_orogeny:tundra", "river", "frozen_river", "beach", "snowy_beach", "stony_shore", "ocean",
            "deep_ocean", "cold_ocean", "deep_cold_ocean", "frozen_ocean", "deep_frozen_ocean", "lukewarm_ocean",
            "deep_lukewarm_ocean", "warm_ocean"};

    public static int count() {
        return NAMES.length;
    }

    /** Biome id for the game, like minecraft:plains. */
    public static String name(int biome) {
        String n = NAMES[biome];
        return n.indexOf(':') < 0 ? "minecraft:" + n : n;
    }

    /** Rivers at least this wide get the river biome; streams stay part of the land around them. */
    private static final double RIVER_WIDTH = 6;

    /** Colder than this no forest grows: the treeline. */
    static final double TREELINE = 1.5;
    /** Colder than this only conifers grow. */
    static final double CONIFERS = 6.5;

    /** The biome of a sampled column (climate included). */
    static int pick(Climate climate, TerrainEngine.Column c, double x, double z) {
        int sea = EngineSettings.SEA_LEVEL;
        double y = c.height;
        double wobble = climate.wobble(x, z);
        // Ragged borders: the climate at a border shifts by a degree or two from place to place.
        double t0 = c.temperature + 1.5 * wobble;
        double t = Climate.at(t0, y);
        double h = c.humidity + 0.07 * wobble;

        boolean river = c.riverWidth >= RIVER_WIDTH && !c.offshore;
        // At its mouth the colour of the sea runs into the river in tongues. (They met in a straight line from bank to bank.)
        if (river && c.waterTop == sea - 1 && c.continent < 0.03 && c.continent < 0.01 + 0.013 * climate.fray(x - 3_000, z + 8_000)) river = false;
        if (river || c.lake) {
            // Fish live here, and nothing is built on it. Frozen exactly where the land around it
            // lies under snow, or a river in a snowy plain would be ice and open water by turns.
            y = Math.max(y, c.waterTop);
            int land = c.country = land(climate, c, x, z, t0, Climate.at(t0, y), h, y);
            // (The middle of a deep lake stays open, unless the country is very cold.)
            if (snowy(land)) return c.rush || c.lake && c.waterTop - c.height > iceOver(Climate.at(t0, y), climate.variety(x, z)) ? RIVER : FROZEN_RIVER;
            return !river && (land == SWAMP || land == MANGROVE) ? land : RIVER;
        }
        if (c.volcano.hot()) return c.country = STONY_PEAKS;
        // (By a waterfall the water is too fast for ice, and its spray melts the snow.)
        if (c.rush && y >= sea - 1 && snowy(c.country = land(climate, c, x, z, t0, t, h, y))) return RIVER;
        // (Low ground far from the coast is a pond, not a piece of ocean.)
        if (!c.flood && y < sea - 1 && c.continent > 0.05) return snowy(c.country = land(climate, c, x, z, t0, Climate.at(t0, sea), h, sea)) ? FROZEN_RIVER : RIVER;
        if (!c.flood && y < sea - 1) return ocean(t0, y < sea - 28);
        if (Surface.isBeach(c)) {
            // (Snow lies on the beach exactly where it lies on the land behind it.)
            return snowy(land(climate, c, x, z, t0, t, h, y)) ? SNOWY_BEACH : c.hillSize > Surface.ROCKY_COAST ? STONY_SHORE : BEACH;
        }
        return onFloor(c, x, z, land(climate, c, x, z, t0, t, h, y));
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
    private static int land(Climate climate, TerrainEngine.Column c, double x, double z, double t0, double t, double h, double y) {
        int sea = EngineSettings.SEA_LEVEL;
        double variety = climate.variety(x, z);
        if (t < TREELINE) return cold(c, t0, t, h, y, variety);
        // A border at one height alone is a contour line: straight and smooth on an even slope.
        double wobble = (t0 - c.temperature) / 1.5;
        boolean lowland = y + 2.5 * wobble < sea + 9 && c.hillSize < 26, valley = y + 14 * wobble < sea + 120;
        if (t < CONIFERS) {
            if (t0 > 8.5) {
                // The conifer belt on mountains, opening up towards the treeline.
                return variety > 0.55 || t < TREELINE + 1.6 && variety > 0.1 ? ALPINE_MEADOW : MONTANE_FOREST;
            }
            // (The last woods stand in islands in the tundra.)
            if (t < TREELINE + 1.7 && variety > 0.75 - 0.9 * (TREELINE + 1.7 - t)) return TUNDRA;
            if (h < 0.24 && t > 3.5) return STEPPE;
            if (h > 0.68) return variety > 0 ? OLD_SPRUCE : OLD_PINE;
            return TAIGA;
        }
        if (t < 15.5) {
            if (lowland && h > 0.6 && t > 8) return SWAMP;
            // (On the cold side of a desert too the steppe never begins right at the sand.)
            if (t > 13 && h < 0.2) return h < 0.11 && t > 13.8 ? DESERT : SEMI_DESERT;
            if (h < 0.255) return STEPPE;
            if (h < 0.33) return variety > 0.5 ? SUNFLOWER_PLAINS : PLAINS;
            // Meadows on the lower mountain slopes, now and then with cherry trees.
            if (t0 - t > 5.5 && t < 10 && variety > 0.42) return h > 0.4 && h < 0.72 ? CHERRY : ALPINE_MEADOW;
            if (h < 0.43) return variety > -0.05 ? FOREST : PLAINS;
            if (variety < -0.62) return PLAINS; // clearings
            // (High up in the game's own taiga it snows, however mild the country: white trees stood among green ones.)
            if (t < 9.5) return variety > 0.2 ? BIRCH_FOREST : h > 0.66 ? OLD_BIRCH : variety < -0.25 ? y + 10 * wobble > 135 ? MONTANE_FOREST : TAIGA : FOREST;
            // (Dark forests, with their giant mushrooms, belong in valleys, not on ridges.)
            if (h > 0.7) return valley ? DARK_FOREST : variety > 0 ? OLD_BIRCH : FOREST;
            return variety > 0.6 ? FLOWER_FOREST : variety < -0.42 ? BIRCH_FOREST : FOREST;
        }
        if (t < 21) {
            if (lowland && h > 0.62) return t > 19 ? MANGROVE : SWAMP;
            if (h < 0.27) return h < 0.18 ? DESERT : SEMI_DESERT;
            if (h < 0.42) return t < 18 && variety < 0 ? h < 0.31 ? STEPPE : PLAINS : SAVANNA;
            if (h < 0.5) return variety > 0 ? FOREST : PLAINS;
            // (Between grassland and jungle there is always a strip of the kind in between.)
            if (h < 0.72) return variety < -0.6 && h < 0.65 ? PLAINS : FOREST;
            return t > 18 ? SPARSE_JUNGLE : valley ? DARK_FOREST : FOREST;
        }
        if (lowland && h > 0.6 && y + 2 * wobble < sea + 6) return MANGROVE;
        if (h < 0.4) {
            // Deserts: sand on the low ground, bare layered rock on tables and in dry mountains.
            // (With a ragged border: the mountains' own field is so smooth that it drew an ellipse.)
            double edge = 0.12 * wobble + 0.1 * variety;
            if (c.plateau > 0.35 + edge || c.rugged > 0.3 + edge || c.hillSize > 80 * (1 + edge)) {
                return h > 0.2 && y > 190 ? WOODED_BADLANDS : BADLANDS;
            }
            return h < 0.3 ? DESERT : SEMI_DESERT;
        }
        if (h < 0.55) return c.plateau > 0.5 ? SAVANNA_PLATEAU : c.rugged > 0.45 ? WINDSWEPT_SAVANNA : SAVANNA;
        if (h < 0.7) return variety < -0.5 && h < 0.63 ? SAVANNA : SPARSE_JUNGLE;
        return variety > 0.5 ? BAMBOO : JUNGLE;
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
