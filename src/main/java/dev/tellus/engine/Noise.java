package dev.tellus.engine;

/**
 * Seeded 2D simplex noise with fractal helpers. Output of {@link #sample} is roughly in [-1, 1].
 * Immutable after construction, so one instance is shared by all threads.
 */
public final class Noise {
    private static final double F2 = 0.5 * (Math.sqrt(3.0) - 1.0);
    private static final double G2 = (3.0 - Math.sqrt(3.0)) / 6.0;
    /** The twelve directions, x and z apart: side by side in memory they are read much faster. */
    private static final double[] GRAD_X = {1, -1, 1, -1, 1, -1, 0, 0, 1, -1, 1, -1}, GRAD_Z = {1, 1, -1, -1, 0, 0, 1, -1, 1, 1, -1, -1};

    private final short[] perm = new short[512];
    /** The direction that belongs to each entry of perm. */
    private final byte[] turn = new byte[512];
    private final double offX;
    private final double offZ;

    public Noise(long seed) {
        short[] p = new short[256];
        for (short i = 0; i < 256; i++) p[i] = i;
        long h = seed;
        for (int i = 255; i > 0; i--) {
            h = Hash.mix(h + i);
            int j = (int) Long.remainderUnsigned(h, i + 1);
            short t = p[i];
            p[i] = p[j];
            p[j] = t;
        }
        for (int i = 0; i < 512; i++) {
            perm[i] = p[i & 255];
            turn[i] = (byte) (perm[i] % 12);
        }
        // Random offset hides the lattice origin and makes octaves independent.
        offX = Hash.unit(Hash.mix(seed ^ 0x51ED27L)) * 4096.0;
        offZ = Hash.unit(Hash.mix(seed ^ 0xA2F1C3L)) * 4096.0;
    }

    /** Simplex noise at (x, z), roughly in [-1, 1]. */
    public double sample(double x, double z) {
        x += offX;
        z += offZ;
        double s = (x + z) * F2;
        int i = floor(x + s);
        int j = floor(z + s);
        double t = (i + j) * G2;
        double x0 = x - (i - t);
        double z0 = z - (j - t);
        int i1 = x0 > z0 ? 1 : 0;
        int j1 = 1 - i1;
        double x1 = x0 - i1 + G2;
        double z1 = z0 - j1 + G2;
        double x2 = x0 - 1.0 + 2.0 * G2;
        double z2 = z0 - 1.0 + 2.0 * G2;
        int ii = i & 255;
        int jj = j & 255;
        double n = 0.0 + corner(turn[ii + perm[jj]], x0, z0)
                + corner(turn[ii + i1 + perm[jj + j1]], x1, z1)
                + corner(turn[ii + 1 + perm[jj + 1]], x2, z2);
        return 70.0 * n;
    }

    private static double corner(int g, double x, double z) {
        double t = 0.5 - x * x - z * z;
        t = Math.max(0.0, t);
        t *= t;
        return t * t * (GRAD_X[g] * x + GRAD_Z[g] * z);
    }

    /** Fractal sum, normalized to roughly [-1, 1]. */
    public double fbm(double x, double z, double frequency, int octaves) {
        double sum = 0, amp = 1, norm = 0, f = frequency;
        for (int o = 0; o < octaves; o++) {
            sum += amp * sample(x * f + o * 31.7, z * f - o * 17.3);
            norm += amp;
            amp *= 0.5;
            f *= 2.03;
        }
        return sum / norm;
    }

    /**
     * Ridged multifractal in [0, 1]: sharp crests, smooth valleys. Each octave is weighted by the
     * previous one, so detail gathers on ridges, like in real eroded mountains.
     */
    public double ridged(double x, double z, double frequency, int octaves) {
        double sum = 0, amp = 1, norm = 0, f = frequency, weight = 1;
        for (int o = 0; o < octaves; o++) {
            double r = 1.0 - Math.abs(sample(x * f + o * 47.1, z * f + o * 13.9));
            r *= r;
            r *= weight;
            weight = Math.min(1.0, r * 1.6);
            sum += amp * r;
            norm += amp;
            amp *= 0.5;
            f *= 2.07;
        }
        return sum / norm;
    }

    /**
     * Hills between a connected net of valleys, in [0, 1]: 0 on the valley floors, 1 on the tops.
     * The valleys follow the zero lines of the noise, so they all lie at one level and join each
     * other, as in land cut up by streams; the crests are rounded, not sharp. Small side valleys
     * gather on the slopes and leave the valley floors alone.
     */
    public double dissected(double x, double z, double frequency, int octaves) {
        double sum = 0, amp = 1, norm = 0, f = frequency, weight = 1;
        for (int o = 0; o < octaves; o++) {
            double n = sample(x * f + o * 23.9, z * f - o * 41.3);
            // |n| with a slightly rounded bottom, steep by the valley and flattening to the crest.
            double v = Math.min(1, Math.sqrt(n * n + 0.0025) - 0.05);
            v = v * (2 - v);
            sum += amp * weight * v;
            norm += amp;
            weight *= v;
            amp *= 0.45;
            f *= 2.17;
        }
        return sum / norm;
    }

    private static int floor(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }
}
