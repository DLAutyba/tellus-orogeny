package dev.tellus.engine;

import java.util.Arrays;

/**
 * Where and when it rains. A place has its share of rainy time: much where the air is wet, more on high land and on
 * slopes that the wind climbs, little behind a range, next to none in a desert. The rain itself comes in fronts a
 * thousand blocks or two across, which drift over the world with its wind and change on their way.
 *
 * <p>All of it follows from the seed, the place and the time: nothing has to be saved.
 */
public final class Rains {
    /** How big a front is (blocks), and how far it drifts in a tick. */
    private static final double FRONT = 1700, DRIFT = 0.07;
    /** The share of time with rain at humidity 0, 0.1, 0.2 ... 1. (In the game itself it is about 0.16 everywhere.) */
    private static final double[] SHARE = {0, 0.01, 0.035, 0.07, 0.11, 0.15, 0.19, 0.24, 0.29, 0.34, 0.38};
    private static final double MOST = 0.5;

    private final TerrainEngine engine;
    private final Noise sky, storms;
    private final double goX, goZ;
    /** The values of the two noises, from the lowest to the highest: what part of the time each is exceeded. */
    private final double[] skyRank, stormRank;

    /** What never changes at a place: the share of time with rain, and the share of the rain that is a thunderstorm. */
    public record Place(double rain, double thunder) {}

    public Rains(long seed, TerrainEngine engine) {
        this.engine = engine;
        sky = new Noise(Hash.derive(seed, 560));
        storms = new Noise(Hash.derive(seed, 561));
        double to = engine.climate().trade();
        goX = DRIFT * StrictMath.cos(to);
        goZ = DRIFT * StrictMath.sin(to);
        skyRank = new double[4096];
        stormRank = new double[4096];
        for (int i = 0; i < skyRank.length; i++) {
            double x = FRONT * 1.37 * (i & 63), z = FRONT * 1.37 * (i >> 6);
            skyRank[i] = front(x, z, 0);
            stormRank[i] = storm(x, z, 0);
        }
        Arrays.sort(skyRank);
        Arrays.sort(stormRank);
    }

    /** May take a while in country never looked at before. */
    public Place place(double x, double z) {
        Climate climate = engine.climate();
        TerrainEngine.Column c = new TerrainEngine.Column();
        climate.sample(x, z, c);
        double h = MathUtil.clamp(c.humidity, 0, 1) * (SHARE.length - 1);
        int i = Math.min(SHARE.length - 2, (int) h);
        double share = MathUtil.lerp(h - i, SHARE[i], SHARE[i + 1]);
        double wind = climate.wind(x, z), dx = 450 * StrictMath.cos(wind), dz = 450 * StrictMath.sin(wind);
        double here = climate.relief(x, z), climb = (climate.relief(x + dx, z + dz) - climate.relief(x - dx, z - dz)) / 60;
        double high = MathUtil.smoothstep(20, 130, here - EngineSettings.SEA_LEVEL);
        share *= (1 + 0.45 * high) * (1 + (climb > 0 ? 0.5 : 0.4) * MathUtil.clamp(climb, -1, 1));
        double warm = MathUtil.smoothstep(4, 24, climate.at(c.temperature, here));
        return new Place(Math.min(MOST, share), 0.03 + 0.24 * warm + 0.06 * high);
    }

    private double front(double x, double z, double time) {
        // (Two layers that go at a different pace: so a front grows and fades on its way.)
        return sky.sample((x - goX * time) / FRONT, (z - goZ * time) / FRONT)
                + 0.6 * sky.sample((x - 0.5 * goX * time + 0.35 * goZ * time) / (0.62 * FRONT) + 71.3, (z - 0.5 * goZ * time - 0.35 * goX * time) / (0.62 * FRONT) - 38.9);
    }

    private double storm(double x, double z, double time) {
        return storms.sample((x - 1.3 * goX * time) / 1500, (z - 1.3 * goZ * time) / 1500);
    }

    private static double rank(double[] sorted, double v) {
        int at = Arrays.binarySearch(sorted, v);
        return (at < 0 ? -at - 1 : at) / (double) sorted.length;
    }

    /** How hard it rains at a place, 0..1; {@code often}: 1 as usual, 2 twice as much of the time. */
    public double rain(Place p, double x, double z, long time, double often) {
        double share = Math.min(0.9, p.rain * often);
        if (share < 0.002) return 0;
        double in = rank(skyRank, front(x, z, time)) - (1 - share);
        return in <= 0 ? 0 : MathUtil.smoothstep(0, Math.min(0.05, 0.4 * share), in);
    }

    /** Whether that rain is a thunderstorm. */
    public boolean thunder(Place p, double x, double z, long time) {
        return rank(stormRank, storm(x, z, time)) > 1 - p.thunder;
    }
}
