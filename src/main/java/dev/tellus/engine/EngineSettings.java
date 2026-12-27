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
        Rivers rivers) {

    /** Rivers against the usual ones, 1 each: how broad they are, how many brooks begin, how often there are waterfalls and how high those are. */
    public record Rivers(double width, double brooks, double falls, double fallHeight) {
        public static final Rivers USUAL = new Rivers(1, 1, 1, 1);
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
        this(plateSize, landFraction, beltWidth, mountainHeight, titanHeight, hillHeight, plateauHeight, coastNoise, room, Rivers.USUAL);
    }

    public static final int SEA_LEVEL = 63;

    public static EngineSettings defaults() {
        return new EngineSettings(15000, 0.5, 2300, 390, 220, 60, 90, 0.55);
    }

    /** Mountains as high as the game allows, on belts broad enough to carry them. */
    public static EngineSettings tall() {
        return new EngineSettings(18000, 0.55, 3600, 1050, 520, 80, 140, 0.5, Room.TALL);
    }

    /** A country of mountains in a world of the usual height. */
    public static EngineSettings highlands() {
        return new EngineSettings(12000, 0.55, 3000, 480, 330, 90, 150, 0.55);
    }
}
