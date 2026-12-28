package dev.tellus.engine;

/**
 * All numbers that shape a world. A preset is one of these. Distances are in blocks, heights in Y.
 *
 * @param plateSize      average distance between tectonic plate centers
 * @param landFraction   share of plates that are continental (0..1)
 * @param beltWidth      half-width of a mountain belt at a plate collision
 * @param mountainHeight height of mountains above the lowland
 * @param titanHeight    extra height of the rare giant peaks
 * @param hillHeight     height of hills inside plates
 * @param plateauHeight  height of plateaus above the lowland
 * @param coastNoise     how much noise bends coastlines and makes inland seas and islands
 * @param room           how deep and how high the world reaches
 * @param country        how plates join into continents, and how much of the plateaus is canyon country
 */
public record EngineSettings(
        double plateSize,
        double landFraction,
        double beltWidth,
        double mountainHeight,
        double titanHeight,
        double hillHeight,
        double plateauHeight,
        double coastNoise,
        Room room,
        Rivers rivers,
        Country country) {

    /** (A save or a data pack may hold any number. Far beyond what the settings screen gives, the land became no number at all or was never done.) */
    public EngineSettings {
        plateSize = within(plateSize, 3000, 60000, 15000);
        landFraction = within(landFraction, 0, 1, 0.5);
        beltWidth = within(beltWidth, 300, 12000, 2300);
        mountainHeight = within(mountainHeight, 0, 1700, 390);
        titanHeight = within(titanHeight, 0, 1000, 220);
        hillHeight = within(hillHeight, 0, 500, 60);
        plateauHeight = within(plateauHeight, 0, 600, 90);
        coastNoise = within(coastNoise, 0, 2, 0.55);
    }

    private static double within(double v, double low, double high, double usual) {
        return Double.isNaN(v) ? usual : Math.max(low, Math.min(high, v));
    }

    /** Rivers against the usual ones, 1 each: how broad they are, how many brooks begin, how often there are waterfalls and how high those are. */
    public record Rivers(double width, double brooks, double falls, double fallHeight) {
        public static final Rivers USUAL = new Rivers(1, 1, 1, 1);

        public Rivers {
            width = within(width, 0.25, 4, 1);
            brooks = within(brooks, 0, 5, 1);
            falls = within(falls, 0, 5, 1);
            fallHeight = within(fallHeight, 0.25, 5, 1);
        }
    }

    /**
     * @param merge   0: every plate is land or sea by itself .. 1: whole groups of plates are, which makes few and big continents
     * @param canyons how often and how deep rivers cut canyons into plateaus, against the usual: 0 never
     * @param scale   size of the plates and of the mountains between them, against what the other numbers say
     * @param fjords  how many of the cold mountainous coasts that suit have a fjord: 0 none, 1 the usual, 2 even where the heights beside it are low
     */
    public record Country(double merge, double canyons, double scale, double fjords) {
        public static final Country USUAL = new Country(0, 1, 1, 1);
        /** What a save without a word about it means: never to be changed, see {@link #unwritten}. */
        public static final Country UNWRITTEN = new Country(0, 1, 1, 0);

        public Country {
            merge = within(merge, 0, 1, 0);
            canyons = within(canyons, 0, 4, 1);
            scale = within(scale, 0.25, 4, 1);
            fjords = within(fjords, 0, 4, 1);
        }

        public Country(double merge, double canyons) {
            this(merge, canyons, 1, 1);
        }
    }

    /** From the lowest to the highest block of a world. Each has a dimension type of the same name. */
    public enum Room {
        STANDARD(-144, 703),
        /** (The game itself has no blocks above 2031.) */
        TALL(-512, 2031);

        public final int bottom, top;

        Room(int bottom, int top) {
            this.bottom = bottom;
            this.top = top;
        }

        public String id() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }

        /** The one of that name, or the standard one. */
        public static Room of(String id) {
            for (Room r : values()) if (r.id().equals(id)) return r;
            return STANDARD;
        }
    }

    public EngineSettings(double plateSize, double landFraction, double beltWidth, double mountainHeight, double titanHeight,
                          double hillHeight, double plateauHeight, double coastNoise) {
        this(plateSize, landFraction, beltWidth, mountainHeight, titanHeight, hillHeight, plateauHeight, coastNoise, Room.STANDARD);
    }

    public EngineSettings(double plateSize, double landFraction, double beltWidth, double mountainHeight, double titanHeight,
                          double hillHeight, double plateauHeight, double coastNoise, Room room) {
        this(plateSize, landFraction, beltWidth, mountainHeight, titanHeight, hillHeight, plateauHeight, coastNoise, room, Rivers.USUAL, Country.USUAL);
    }

    public static final int SEA_LEVEL = 63;

    public static EngineSettings defaults() {
        return new EngineSettings(16200, 0.5, 2300, 390, 220, 60, 90, 0.55);
    }

    /**
     * What a number means that is not written in the save of a world. NEVER change these: only what differs from them is written,
     * and every world made before would become another one. (Up to 0.8.18 they were the defaults as well.)
     */
    public static EngineSettings unwritten() {
        return new EngineSettings(15000, 0.5, 2300, 390, 220, 60, 90, 0.55, Room.STANDARD, Rivers.USUAL, Country.UNWRITTEN);
    }

    /** Few and big continents with wide oceans between them. */
    public static EngineSettings continents() {
        return new EngineSettings(17000, 0.5, 2500, 400, 230, 60, 95, 0.55, Room.STANDARD, Rivers.USUAL, new Country(0.85, 1));
    }

    /** Mountains as high as the game allows, on belts broad enough to carry them. */
    public static EngineSettings tall() {
        return new EngineSettings(18000, 0.55, 3600, 1050, 520, 80, 140, 0.5, Room.TALL);
    }

    /** A country of mountains in a world of the usual height: broad belts close to each other, high plains between them, and canyons. */
    public static EngineSettings highlands() {
        return new EngineSettings(10500, 0.62, 4000, 500, 340, 120, 180, 0.55, Room.STANDARD, Rivers.USUAL, new Country(0, 1.6));
    }
}
