package dev.tellus.engine;

import java.util.Arrays;
import java.util.stream.IntStream;

/**
 * Debug: how flat a world is. Splits the land around the origin into windows and reports the local
 * relief (highest minus lowest ground), heights and slopes. Usage: ReliefStats seed [radius] [window]
 */
public final class ReliefStats {
    public static void main(String[] a) {
        long seed = Long.parseLong(a[0]);
        int r = a.length > 1 ? Integer.parseInt(a[1]) : 16000, win = a.length > 2 ? Integer.parseInt(a[2]) : 512;
        TerrainEngine e = new TerrainEngine(seed, EngineSettings.defaults());
        int step = 2048, n = 2 * r / step;
        double[] relief = new double[n * n], mean = new double[n * n], slope = new double[n * n];
        IntStream.range(0, n * n).parallel().forEach(k -> {
            TerrainEngine.Column c = new TerrainEngine.Column();
            int x0 = -r + (k % n) * step, z0 = -r + (k / n) * step, m = 17, land = 0;
            double lo = 1e9, hi = -1e9, sum = 0, sl = 0;
            for (int i = 0; i < m * m; i++) {
                int x = x0 + (i % m) * win / (m - 1), z = z0 + (i / m) * win / (m - 1);
                e.sample(x, z, c);
                double h = c.height;
                if (h >= EngineSettings.SEA_LEVEL) land++;
                lo = Math.min(lo, h);
                hi = Math.max(hi, h);
                sum += h;
                e.sample(x + 8, z, c);
                sl += Math.abs(c.height - h) / 8;
            }
            boolean ok = land > m * m * 0.9;
            relief[k] = ok ? hi - lo : Double.NaN;
            mean[k] = ok ? sum / (m * m) : Double.NaN;
            slope[k] = ok ? sl / (m * m) : Double.NaN;
        });
        double[] rs = Arrays.stream(relief).filter(v -> !Double.isNaN(v)).sorted().toArray();
        double[] hs = Arrays.stream(mean).filter(v -> !Double.isNaN(v)).sorted().toArray();
        double[] ss = Arrays.stream(slope).filter(v -> !Double.isNaN(v)).sorted().toArray();
        System.out.printf("seed %d: land windows %d of %d (window %d)%n", seed, rs.length, n * n, win);
        System.out.printf("relief p10 %.0f p25 %.0f p50 %.0f p75 %.0f p90 %.0f max %.0f%n", q(rs, .1), q(rs, .25), q(rs, .5), q(rs, .75), q(rs, .9), q(rs, 1));
        int[] h = new int[6];
        for (double v : rs) h[v < 12 ? 0 : v < 25 ? 1 : v < 50 ? 2 : v < 100 ? 3 : v < 200 ? 4 : 5]++;
        System.out.printf("flat <12: %d%%, gentle 12-25: %d%%, rolling 25-50: %d%%, hills 50-100: %d%%, high hills 100-200: %d%%, mountains 200+: %d%%%n",
                p(h[0], rs), p(h[1], rs), p(h[2], rs), p(h[3], rs), p(h[4], rs), p(h[5], rs));
        System.out.printf("mean height p10 %.0f p50 %.0f p90 %.0f max %.0f; slope p50 %.2f p90 %.2f%n", q(hs, .1), q(hs, .5), q(hs, .9), q(hs, 1), q(ss, .5), q(ss, .9));
    }

    private static double q(double[] v, double f) {
        return v.length == 0 ? Double.NaN : v[(int) Math.min(v.length - 1, f * v.length)];
    }

    private static int p(int c, double[] all) {
        return Math.round(100f * c / Math.max(1, all.length));
    }
}
