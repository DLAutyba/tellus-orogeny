package dev.tellus.engine;

/** Debug: water next to dry ground 3+ blocks lower, in a square around a point. */
public final class SpillProbe {
    public static void main(String[] a) {
        TerrainEngine e = new TerrainEngine(Long.parseLong(a[0]), EngineSettings.defaults());
        int n = Integer.parseInt(a[3]), x0 = Integer.parseInt(a[1]) - n / 2, z0 = Integer.parseInt(a[2]) - n / 2;
        int[] g = new int[n * n], w = new int[n * n];
        TerrainEngine.Column c = new TerrainEngine.Column();
        for (int j = 0; j < n; j++) for (int i = 0; i < n; i++) {
            e.sample(x0 + i, z0 + j, c);
            g[j * n + i] = (int) Math.floor(c.height);
            w[j * n + i] = c.waterTop;
        }
        int count = 0;
        for (int j = 1; j < n - 1; j++) for (int i = 1; i < n - 1; i++) {
            int k = j * n + i;
            if (w[k] <= g[k]) continue;
            for (int m : new int[]{k + 1, k - 1, k + n, k - n}) {
                if (w[m] <= g[m] && w[k] - g[m] >= 3) {
                    if (count++ < 5) System.out.println("water " + w[k] + " next to ground " + g[m] + " at " + (x0 + i) + "," + (z0 + j));
                }
            }
        }
        System.out.println("spills " + count);
    }
}
