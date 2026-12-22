package dev.tellus.engine;

/** Debug: water next to dry ground lower than the water (it would spill in the game). */
public final class LeakProbe {
    public static void main(String[] args) {
        TerrainEngine e = new TerrainEngine(Long.parseLong(args[0]), EngineSettings.defaults());
        int cx = Integer.parseInt(args[1]), cz = Integer.parseInt(args[2]), n = Integer.parseInt(args[3]);
        int x0 = cx - n / 2, z0 = cz - n / 2;
        int[] g = new int[n * n], w = new int[n * n];
        boolean[] lake = new boolean[n * n];
        double[] rw = new double[n * n];
        java.util.stream.IntStream.range(0, n).parallel().forEach(j -> {
            TerrainEngine.Column c = new TerrainEngine.Column();
            for (int i = 0; i < n; i++) {
                e.sample(x0 + i, z0 + j, c);
                g[j * n + i] = (int) Math.floor(c.height);
                w[j * n + i] = c.waterTop;
                lake[j * n + i] = c.lake;
                rw[j * n + i] = c.riverWidth;
            }
        });
        int leaks = 0, worst = 0, shown = 0, wetCols = 0;
        int[] byDepth = new int[4];
        for (int j = 1; j < n - 1; j++) {
            for (int i = 1; i < n - 1; i++) {
                int k = j * n + i;
                if (w[k] <= g[k]) continue;
                wetCols++;
                int[] nb = {k + 1, k - 1, k + n, k - n};
                for (int m : nb) {
                    if (w[m] > g[m]) continue; // wet neighbour
                    int gap = w[k] - g[m];
                    if (gap <= 0) continue;
                    leaks++;
                    byDepth[Math.min(3, gap - 1)]++;
                    if (gap > worst) worst = gap;
                    if (shown < 12 && gap >= Integer.getInteger("minGap", 2)) {
                        shown++;
                        System.out.printf("  leak %d at %d %d (water %d, %s, river %.0f; neighbour ground %d)%n", gap,
                                x0 + i, z0 + j, w[k], lake[k] ? "lake" : "river", rw[k], g[m]);
                    }
                }
            }
        }
        System.out.printf("%d wet columns, %d leaks (gap 1/2/3/4+: %s), worst %d%n", wetCols, leaks,
                java.util.Arrays.toString(byDepth), worst);
    }
}
