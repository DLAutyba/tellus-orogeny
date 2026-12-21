package dev.tellus.engine;

/** Debug: prints columns along one axis around a point. */
public final class ColumnProbe {
    public static void main(String[] args) {
        TerrainEngine e = new TerrainEngine(Long.parseLong(args[0]), EngineSettings.defaults());
        int x = Integer.parseInt(args[1]), z = Integer.parseInt(args[2]);
        boolean alongZ = args.length > 3 && args[3].equals("z");
        TerrainEngine.Column c = new TerrainEngine.Column();
        for (int d = -6; d <= 6; d++) {
            int px = alongZ ? x : x + d, pz = alongZ ? z + d : z;
            e.sample(px, pz, c);
            System.out.printf("%d,%d ground %.2f base %.2f water %d river %.1f%s%n", px, pz, c.height, c.baseHeight,
                    c.waterTop, c.riverWidth, c.lake ? " lake" : "");
        }
    }
}
