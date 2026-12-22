package dev.tellus.engine;

/** Debug: the columns along z at one x, with their flags. */
public final class ColProbe {
    public static void main(String[] a) {
        TerrainEngine e = new TerrainEngine(Long.parseLong(a[0]), EngineSettings.defaults());
        int x = Integer.parseInt(a[1]), z = Integer.parseInt(a[2]), n = Integer.parseInt(a[3]);
        TerrainEngine.Column c = new TerrainEngine.Column();
        for (int dz = -n; dz <= n; dz++) {
            e.sample(x, z + dz, c);
            System.out.printf("%d,%d base %.2f height %.2f water %d river %.1f lake %s delta %s offshore %s%n",
                    x, z + dz, c.baseHeight, c.height, c.waterTop, c.riverWidth, c.lake, c.delta, c.offshore);
        }
    }
}
