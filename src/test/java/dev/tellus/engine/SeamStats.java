package dev.tellus.engine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;

/** Debug: the seam test's scan, with seams grouped by what the two columns are. */
public final class SeamStats {
    public static void main(String[] args) {
        long seed = args.length > 0 ? Long.parseLong(args[0]) : 42;
        TerrainEngine e = new TerrainEngine(seed, EngineSettings.defaults());
        Map<String, Integer> kinds = new ConcurrentHashMap<>();
        List<String> examples = Collections.synchronizedList(new ArrayList<>());
        List<double[]> falls = new ArrayList<>();
        e.hydrology().falls.forEachFall(-41000, -41000, 41000, 41000, (fx, fz, fh, t, w) -> falls.add(new double[]{fx, fz}));
        IntStream.range(0, 2 * 380).parallel().forEach(li -> {
            int axis = li / 380, line = -40_000 + (li % 380) * 211;
            TerrainEngine.Column c = new TerrainEngine.Column();
            double h0 = Double.NaN, h1 = Double.NaN, h2 = Double.NaN;
            String k1 = null, k2 = null;
            for (int t = -40_000; t <= 40_000; t++) {
                int x = axis == 0 ? t : line, z = axis == 0 ? line : t;
                e.sample(x, z, c);
                double h3 = c.height;
                boolean water = c.waterTop > Math.floor(c.height);
                String k3 = (c.lake ? "L" : c.riverWidth > 0 ? "R" : water ? "S" : "-")
                        + (Math.abs(c.height - c.baseHeight) > 0.01 ? (c.height > c.baseHeight ? "+" : "v") : "=");
                if (!Double.isNaN(h0)) {
                    double a = Math.abs(h1 - h0), mid = Math.abs(h2 - h1), b = Math.abs(h3 - h2);
                    if (mid > 4 && mid > 3 * Math.max(a, b) + 1) {
                        int sx = axis == 0 ? t - 2 : line, sz = axis == 0 ? line : t - 2;
                        boolean nearFall = false;
                        for (double[] f : falls) if (Math.abs(f[0] - sx) < 150 && Math.abs(f[1] - sz) < 150) nearFall = true;
                        String key = (nearFall ? "F " : "") + k1 + ">" + k2;
                        if (kinds.merge(key, 1, Integer::sum) <= (nearFall ? 1 : 6)) {
                            examples.add(String.format("%s %.2f->%.2f at %d,%d", key, h1, h2,
                                    axis == 0 ? t - 2 : line, axis == 0 ? line : t - 2));
                        }
                    }
                }
                h0 = h1;
                h1 = h2;
                h2 = h3;
                k1 = k2;
                k2 = k3;
            }
        });
        new TreeMap<>(kinds).forEach((key, n) -> System.out.println(key + " " + n));
        examples.stream().sorted().forEach(s -> System.out.println("  " + s));
    }
}
