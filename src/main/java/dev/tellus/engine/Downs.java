package dev.tellus.engine;

/**
 * Gentle mountains, which stand where there is neither a range nor a lone mountain ({@link Massifs}): long ridges with
 * summits, saddles and side spurs. At the top they are a wide V upside down, with 45 to 59 degrees between the middle and
 * either side (the steep mountains have about 30); further down the side grows gentler and runs out into a long foot.
 *
 * <p>In nature they are what is left of old chains (Urals, Appalachians), or the outer edge of high ones (Beskids): never
 * one alone, but many side by side that run the same way. So there are whole countries of them, and none elsewhere.
 */
final class Downs {
    /** Width of the countries, between two ridges, and between two spurs of a ridge, in blocks. */
    private static final double COUNTRY = 5200, RIDGES = 980, SPURS = 430;
    /** Share of the noise above which there is a country: the chance of these mountains. */
    private static final double FROM = 0.02, FULL = 0.3;
    /** How high the land under them stands over the land around. */
    private static final double RISE = 22;

    private final Noise noise;
    private final double ux, uz;

    Downs(long seed) {
        this.noise = new Noise(Hash.derive(seed, 1));
        double turn = 2 * Math.PI * Hash.unit(Hash.derive(seed, 2));
        this.ux = Math.cos(turn);
        this.uz = Math.sin(turn);
    }

    /** How much of a country of gentle mountains there is at (x, z), 0..1: by chance, and {@code likely} (0 or so) from what the land is. */
    double country(double x, double z, double likely) {
        return MathUtil.smoothstep(FROM, FULL, noise.fbm(x + 3100, z - 8700, 1 / COUNTRY, 2) + likely);
    }

    /** Position across the ridges, in blocks, without their small bends. */
    private double broad(double x, double z) {
        return x * ux + z * uz + 1000 * noise.sample(x / 5600 + 7.7, z / 5600 - 3.1);
    }

    /** How much higher the land is at (x, z), in blocks; {@code open}: how much room for them there is, 0..1. */
    double at(double x, double z, double open, double likely) {
        if (open <= 0) return 0;
        open *= country(x, z, likely);
        if (open <= 0) return 0;
        // (They bend, part and meet.)
        double across = broad(x, z), ax = broad(x + 40, z) - across, az = broad(x, z + 40) - across;
        double a = (across + 130 * noise.sample(x / 1400 - 21.3, z / 1400 + 5.9) + 11 * noise.sample(x / 260 + 2.9, z / 260 + 44.1)) / RIDGES;
        double b = (z * ux - x * uz + 110 * noise.sample(x / 1000 + 61.2, z / 1000 - 17.4) + 10 * noise.sample(x / 230 - 35.5, z / 230 + 9.1)) / SPURS;
        // (Blocks to a ridge, not shares: else the sides were steep where ridges come close to one another.)
        double wide = RIDGES * 40 / Math.max(20, Math.sqrt(ax * ax + az * az));
        double fall = 0.96 / Math.tan(Math.toRadians(51 + 7 * noise.sample(x / 4100 - 80.3, z / 4100 + 12.6))), high = 175 + 110 * noise.sample(x / 2900 + 90.9, z / 2900 - 40.2);
        int ridge = (int) Math.floor(a), spur = (int) Math.floor(b);
        double most = 0;
        // (A gully on one side pushes the crest over to the other: where they take turns it goes in a zigzag, where two meet is a saddle.)
        double crest = Math.rint(a), low = gully(b, crest, 0.15, true), up = gully(b, crest, 0.15, false), by = 17 * (low - up) * MathUtil.smoothstep(0.45, 0.08, Math.abs(a - crest));
        for (int i = ridge; i <= ridge + 1; i++) {
            long own = Hash.mix(0x5bd1e995L * i + 77);
            double way = (a - i) * wide - (i == crest ? by : 0), off = Math.abs(way);
            // Summits and saddles, of every ridge its own.
            double top = high * (0.78 + 0.42 * noise.sample(b * SPURS / 520, 13.7 * i + 0.5)) * (0.72 + 0.4 * Hash.unit(own));
            if (i == crest) top *= 1 - 0.14 * low * up * MathUtil.smoothstep(0.45, 0.08, Math.abs(a - crest));
            top = Math.max(1, open * top);
            double least = fall * worn(off);
            // Spurs, which fall away from the ridge to both sides.
            int side = way < 0 ? 1 : 0;
            for (int j = spur; j <= spur + 1; j++) {
                long one = Hash.cell(own, j, side);
                double at = Math.abs(b - j - 0.5 * (Hash.unit(one) - 0.5)) * SPURS;
                least = Math.min(least, top * (0.1 + 0.16 * Hash.unit(Hash.mix(one + 1))) + 0.42 * fall * off + 0.9 * fall * worn(at));
            }
            // (Steep at the top, less and less so down to a long foot.)
            most = Math.max(most, top * Math.exp(-least / top));
        }
        // (Gullies run straight down from the crest, as water does, and end on the floor of the valley: without them the sides were
        // smooth like wax, and where they wandered the land was a maze.)
        double from = Math.abs(a - crest);
        double deep = 12 * gully(b, crest, from, a < crest) * MathUtil.smoothstep(0.02, 0.12, from) * MathUtil.smoothstep(0.48, 0.3, from);
        if (most > 0) most -= Math.min(0.5 * most, deep * MathUtil.smoothstep(high, 0.72 * high, most));
        return RISE * open + most;
    }

    /** How much of a gully there is on one side of a ridge, so far from its crest (in shares of the way between two). */
    private double gully(double b, double ridge, double from, boolean low) {
        return 1 - MathUtil.smoothstep(0, 0.3, Math.abs(noise.sample(2.3 * b + 0.25 * from, 9.7 * ridge + (low ? 4.3 : 0) - 50.5)));
    }

    /** The edge a little worn. */
    private static double worn(double d) {
        return Math.sqrt(d * d + 64) - 8;
    }
}
