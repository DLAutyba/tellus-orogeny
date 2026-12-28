package dev.tellus.engine;

import java.util.ArrayList;
import java.util.List;

/**
 * Tells why the land at a place looks as it does: which plates met there, where its river goes, from where the wind
 * brings rain; and gives every range, river, lake, sea and country a name of its own. Nothing is made up for it: it only
 * reads what the engine worked out to build the land. Knows nothing of the game: texts are keys, names are numbers.
 */
public final class PlaceStory {
    /** What a place is called after. */
    public enum Kind { VOLCANO, LAKE, RIVER, BROOK, SEA, RANGE, HILLS, PLATEAU, RIFT, DESERT, STEPPE, SAVANNA, JUNGLE, SWAMP, TAIGA, TUNDRA, FOREST, PLAIN }

    /** A name; the same number is always the same name. */
    public record Name(long id) {
        public static final int FIRST = 28, MIDDLE = 10, LAST = 20;

        public int first() {
            return (int) Math.floorMod(id, (long) FIRST);
        }

        public int middle() {
            return (int) Math.floorMod(id >> 16, (long) MIDDLE);
        }

        public int last() {
            return (int) Math.floorMod(id >> 32, (long) LAST);
        }
    }

    /** One sentence: the key of its text and what goes into it (numbers and names). */
    public record Line(String key, Object... with) {}

    /** The place, what is to be told of it, and a cut through the land from west to east. */
    public record Story(Kind kind, Name name, List<Line> lines, short[] ground, short[] water, int step) {}

    /** How many columns the cut has and how far apart they are. */
    public static final int CUT = 160, STEP = 8;
    /** Further down than this many nodes no river is followed: the answer would take too long. */
    private static final int FAR = 400;

    private PlaceStory() {}

    private static Name name(long seed, long salt, long what) {
        return new Name(Hash.mix(Hash.derive(seed, 0x4A3E + salt) ^ Hash.mix(what)));
    }

    /** The country around a place: wide cells with crooked borders, so that a range or a plain keeps its name as far as one sees. */
    private static long country(long seed, double x, double z, double size) {
        double wx = x + 0.16 * size * Math.sin(z / (0.31 * size)), wz = z + 0.16 * size * Math.sin(x / (0.27 * size));
        int i = (int) Math.floor(wx / size), j = (int) Math.floor(wz / size);
        long best = 0;
        double least = Double.MAX_VALUE;
        for (int a = i - 1; a <= i + 1; a++) for (int b = j - 1; b <= j + 1; b++) {
            long h = Hash.cell(seed ^ 0xC0A5L, a, b);
            double dx = (a + 0.15 + 0.7 * Hash.unit(h)) * size - wx, dz = (b + 0.15 + 0.7 * Hash.unit(Hash.mix(h))) * size - wz, d = dx * dx + dz * dz;
            if (d < least) {
                least = d;
                best = h;
            }
        }
        return best;
    }

    /** What the place is, without its story. */
    public static Story place(TerrainEngine e, long seed, int x, int z) {
        TerrainEngine.Column c = new TerrainEngine.Column();
        e.sample(x, z, c);
        Kind k = kind(e, x, z, c);
        return new Story(k, name(e, seed, k, x, z, c), List.of(), null, null, 0);
    }

    /** The whole story. May take a while where the land was never looked at: not for the thread of the game. */
    public static Story tell(TerrainEngine e, long seed, int x, int z) {
        TerrainEngine.Column c = new TerrainEngine.Column();
        e.sample(x, z, c);
        Kind k = kind(e, x, z, c);
        Name name = name(e, seed, k, x, z, c);
        e.plateInfo(x, z, c);
        int biome = e.biome(x, z, c), sea = EngineSettings.SEA_LEVEL;
        List<Line> lines = new ArrayList<>();
        Name plate = name(seed, 1, c.plateId);
        long edge = Math.round(c.boundaryDistance / 100) * 100;
        lines.add(origin(k, c, plate, edge));
        water(e, seed, k, x, z, c, lines);
        double warm = e.temperatureAt(c);
        lines.add(new Line("wind." + e.wind(x, z).toLowerCase(java.util.Locale.ROOT)));
        lines.add(new Line(c.humidity < 0.3 ? "rain.dry" : c.humidity < 0.6 ? "rain.some" : "rain.much", Math.round(warm)));
        if (Biomes.snowy(biome) && k == Kind.RANGE) lines.add(new Line("snow"));
        lines.add(new Line(c.height >= sea ? "height.over" : "height.under", Math.round(Math.abs(c.height - sea))));
        short[] ground = new short[CUT], water = new short[CUT];
        for (int i = 0; i < CUT; i++) {
            e.sample(x + (i - CUT / 2) * STEP, z, c);
            ground[i] = (short) Math.floor(c.height);
            water[i] = (short) Math.max(c.waterTop, ground[i]);
        }
        return new Story(k, name, lines, ground, water, STEP);
    }

    private static Kind kind(TerrainEngine e, int x, int z, TerrainEngine.Column c) {
        double sea = EngineSettings.SEA_LEVEL;
        if (c.volcano.volcano != null && c.volcano.part > 0.35) return Kind.VOLCANO;
        if (c.lake) return Kind.LAKE;
        if (c.riverWidth > 0 && c.waterTop > c.height) return c.riverWidth >= 6 ? Kind.RIVER : Kind.BROOK;
        if (c.continent < 0 && c.height < sea - 1) return Kind.SEA;
        double up = c.height - sea;
        if (c.uplift > 0.3 && up > 90) return Kind.RANGE;
        if (c.rift > 0.45) return Kind.RIFT;
        if (c.plateau > 0.5 && up > 50) return Kind.PLATEAU;
        if (c.hills > 25 && up > 40) return Kind.HILLS;
        return switch (e.biome(x, z, c)) {
            case Biomes.DESERT, Biomes.BADLANDS, Biomes.WOODED_BADLANDS, Biomes.SEMI_DESERT -> Kind.DESERT;
            case Biomes.STEPPE, Biomes.MEADOW_STEPPE -> Kind.STEPPE;
            case Biomes.SAVANNA, Biomes.SAVANNA_PLATEAU, Biomes.WINDSWEPT_SAVANNA -> Kind.SAVANNA;
            case Biomes.JUNGLE, Biomes.SPARSE_JUNGLE, Biomes.BAMBOO -> Kind.JUNGLE;
            case Biomes.SWAMP, Biomes.MANGROVE, Biomes.WET_MEADOW, Biomes.PEAT_BOG -> Kind.SWAMP;
            case Biomes.TAIGA, Biomes.OLD_SPRUCE, Biomes.OLD_PINE, Biomes.SNOWY_TAIGA, Biomes.MONTANE_FOREST -> Kind.TAIGA;
            case Biomes.TUNDRA, Biomes.SNOWY_PLAINS, Biomes.ICE_SPIKES -> Kind.TUNDRA;
            case Biomes.FOREST, Biomes.FLOWER_FOREST, Biomes.BIRCH_FOREST, Biomes.OLD_BIRCH, Biomes.DARK_FOREST, Biomes.CHERRY -> Kind.FOREST;
            default -> Kind.PLAIN;
        };
    }

    private static Name name(TerrainEngine e, long seed, Kind k, int x, int z, TerrainEngine.Column c) {
        return switch (k) {
            case VOLCANO -> name(seed, 2, Hash.cell(7, c.volcano.volcano.i(), c.volcano.volcano.j()));
            case RIVER, BROOK, LAKE -> {
                Hydrology h = e.hydrology();
                yield name(seed, 3, k == Kind.LAKE ? h.lakeAt(x, z) : h.riverOf(h.nearestNode(x, z), FAR));
            }
            case SEA -> name(seed, 4, country(seed, x, z, 9000));
            case RANGE -> name(seed, 5, country(seed, x, z, 3600));
            default -> name(seed, 6 + k.ordinal(), country(seed, x, z, 2800));
        };
    }

    private static Line origin(Kind k, TerrainEngine.Column c, Name plate, long edge) {
        if (k == Kind.VOLCANO) return new Line(c.volcano.volcano.lava() ? "volcano.awake" : "volcano.asleep");
        if (k == Kind.SEA) return new Line(c.height < EngineSettings.SEA_LEVEL - 28 ? "sea.deep" : "sea.shelf", plate);
        if (k == Kind.RIFT || c.rift > 0.45) return new Line("rift", plate, edge);
        if (c.uplift > 0.3) return new Line(c.convergence > 0 ? "collision" : "uplift", plate, edge);
        if (k == Kind.PLATEAU) return new Line("plateau", plate);
        if (k == Kind.HILLS) return new Line("hills", plate);
        return new Line("calm", plate, edge);
    }

    private static void water(TerrainEngine e, long seed, Kind k, int x, int z, TerrainEngine.Column c, List<Line> lines) {
        Hydrology h = e.hydrology();
        if (k == Kind.LAKE) {
            lines.add(new Line(h.lakeEnds(x, z) ? "lake.closed" : "lake.open"));
        } else if (k == Kind.RIVER || k == Kind.BROOK) {
            long end = h.riverOf(h.nearestNode(x, z), FAR), into = h.drainage.next(end);
            // (It ends in a greater river, in the sea, or in a lake without a way out; or too far away to tell.)
            if (into != RiverNodes.NONE && h.riverOf(into, FAR) != end) lines.add(new Line("river.joins", name(seed, 3, h.riverOf(into, FAR)), Math.max(1, Math.round(c.riverWidth))));
            else lines.add(new Line(into != RiverNodes.NONE ? "river.far" : h.drainage.ocean(end) ? "river.sea" : "river.lost", Math.max(1, Math.round(c.riverWidth))));
        }
    }
}
