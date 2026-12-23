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
 */
public record EngineSettings(
        double plateSize,
        double landFraction,
        double beltWidth,
        double mountainHeight,
        double titanHeight,
        double hillHeight,
        double plateauHeight,
        double coastNoise) {

    public static final int MIN_Y = -144;
    public static final int MAX_Y = 703;
    public static final int SEA_LEVEL = 63;

    public static EngineSettings defaults() {
        return new EngineSettings(15000, 0.5, 2300, 390, 220, 60, 90, 0.55);
    }
}
