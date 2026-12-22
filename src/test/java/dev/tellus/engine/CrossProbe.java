package dev.tellus.engine;

/** Debug: a profile of the columns along a line from (x0, z0) to (x1, z1). */
public final class CrossProbe {
    public static void main(String[] a) {
        TerrainEngine e = new TerrainEngine(Long.parseLong(a[0]), EngineSettings.defaults());
        double x0 = Double.parseDouble(a[1]), z0 = Double.parseDouble(a[2]), x1 = Double.parseDouble(a[3]), z1 = Double.parseDouble(a[4]);
        int n = (int) Math.ceil(Math.hypot(x1 - x0, z1 - z0));
        int step = a.length > 5 ? Integer.parseInt(a[5]) : 1;
        TerrainEngine.Column c = new TerrainEngine.Column();
        for (int i = 0; i <= n; i += step) {
            int x = (int) Math.round(x0 + (x1 - x0) * i / n), z = (int) Math.round(z0 + (z1 - z0) * i / n);
            e.sample(x, z, c);
            System.out.printf("%4d %d,%d c %.3f base %.1f h %.1f water %s river %.1f %s%s%n", i, x, z, c.continent, c.baseHeight, c.height,
                    c.waterTop == Integer.MIN_VALUE ? "-" : String.valueOf(c.waterTop), c.riverWidth, c.delta ? "D" : "", c.offshore ? "O" : "");
        }
    }
}
