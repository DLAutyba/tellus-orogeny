package dev.tellus.engine;

/**
 * The sand seas of deserts: ridges that the wind heaps up across its way, long and gentle on the side it comes from,
 * short and steep on the other. They wander, fork and end, and here and there a bare flat lies between them.
 *
 * <p>The wind turns slowly from country to country (see {@link Climate#wind}). One pattern laid along a direction that
 * turns would be torn apart far from the middle of the world. So there are a dozen, each with a direction of its own,
 * and a place has the one nearest to its wind; where the wind has turned further, that one fades into the next.
 */
final class Dunes {
    private static final int WAYS = 12;
    /** From crest to crest, and how high a crest stands (blocks); how much of the way is the steep side. */
    private static final double APART = 78, TALL = 8, LEE = 0.21;
    private static final double[] COS = new double[WAYS], SIN = new double[WAYS];

    static {
        for (int i = 0; i < WAYS; i++) {
            COS[i] = StrictMath.cos(2 * Math.PI * i / WAYS);
            SIN[i] = StrictMath.sin(2 * Math.PI * i / WAYS);
        }
    }

    private final Noise noise;

    Dunes(long seed) {
        noise = new Noise(seed);
    }

    /** Whether a desert has a sand sea here, 0..1: they cover about half of it, the rest is flat stony ground. */
    double sea(double x, double z) {
        return MathUtil.smoothstep(-0.12, 0.2, noise.sample(x / 1700 + 11.6, z / 1700 - 3.8) + 0.25 * noise.sample(x / 420 - 7.7, z / 420 + 21.4));
    }

    /** How high the sand stands (blocks) where the wind blows that way (an angle, 0 is east, a quarter turn south). */
    double at(double x, double z, double wind) {
        double way = wind / (2 * Math.PI) * WAYS;
        way -= Math.floor(way / WAYS) * WAYS;
        int i = Math.min(WAYS - 1, (int) way);
        double next = MathUtil.smoothstep(0.3, 0.7, way - i);
        return (next < 1 ? (1 - next) * ridges(i, x, z) : 0) + (next > 0 ? next * ridges((i + 1) % WAYS, x, z) : 0);
    }

    private double ridges(int way, double x, double z) {
        // Along the wind and across it.
        double u = x * COS[way] + z * SIN[way], v = z * COS[way] - x * SIN[way], own = 31.7 * way;
        double place = u / APART + 0.75 * noise.sample(u / 330 + own, v / 210 - 4.2) + 0.25 * noise.sample(u / 95 - own, v / 74 + 9.1);
        double q = place - Math.floor(place), up;
        if (q < 1 - LEE) {
            double s = q / (1 - LEE);
            up = s * (0.55 + 0.45 * s * s * (3 - 2 * s));
        } else {
            double s = (1 - q) / LEE;
            up = s * (0.7 + 0.3 * s);
        }
        double tall = MathUtil.clamp(0.72 + 1.05 * noise.sample(u / 260 + 5.3, v / 125 + own) + 0.25 * noise.sample(u / 70 + own, v / 48 - 2.6), 0, 1.45);
        return TALL * tall * up;
    }
}
