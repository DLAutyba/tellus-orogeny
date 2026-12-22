package dev.tellus.engine;

/** Debug: the columns along x at one z, with their flags. */
public final class RowProbe {
    public static void main(String[] a) {
        TerrainEngine e = new TerrainEngine(Long.parseLong(a[0]), EngineSettings.defaults());
        int x = Integer.parseInt(a[1]), z = Integer.parseInt(a[2]), n = Integer.parseInt(a[3]);
        TerrainEngine.Column c = new TerrainEngine.Column();
        for (int dx = -n; dx <= n; dx++) {
            e.sample(x + dx, z, c);
            System.out.printf("%d,%d base %.2f height %.2f water %d river %.1f lake %s delta %s offshore %s%n",
                    x + dx, z, c.baseHeight, c.height, c.waterTop, c.riverWidth, c.lake, c.delta, c.offshore);
        }
    }
}
