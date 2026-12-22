package dev.tellus.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

/** Debug: the highest mountains around the origin, with their climate. Usage: PeakProbe seed [radius] */
public final class PeakProbe {
    public static void main(String[] a) {
        TerrainEngine e = new TerrainEngine(Long.parseLong(a[0]), EngineSettings.defaults());
        int r = a.length > 1 ? Integer.parseInt(a[1]) : 30000, step = 96, n = 2 * r / step;
        double[][] rows = new double[n][];
        IntStream.range(0, n).parallel().forEach(j -> {
            TerrainEngine.Column c = new TerrainEngine.Column();
            double[] best = {-1, 0, 0, 0, 0};
            for (int i = 0; i < n; i++) {
                int x = -r + i * step, z = -r + j * step;
                e.sampleMap(x, z, c);
                if (c.height > best[0]) {
                    double h = c.height;
                    e.biome(x, z, c);
                    best = new double[]{h, x, z, c.temperature, c.humidity};
                }
            }
            rows[j] = best;
        });
        List<double[]> peaks = new ArrayList<>(List.of(rows));
        peaks.sort((p, q) -> Double.compare(q[0], p[0]));
        List<double[]> shown = new ArrayList<>();
        for (double[] p : peaks) {
            if (shown.stream().anyMatch(q -> Math.hypot(q[1] - p[1], q[2] - p[2]) < 3000)) continue;
            shown.add(p);
            System.out.printf("%.0f at %.0f %.0f: %.0f C at sea level, humidity %.2f%n", p[0], p[1], p[2], p[3], p[4]);
            if (shown.size() == 14) break;
        }
    }
}
