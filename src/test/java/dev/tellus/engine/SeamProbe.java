package dev.tellus.engine;

/** Debug helper: prints every engine layer for two neighbouring columns. */
final class SeamProbe {
    public static void main(String[] args) {
        int x = Integer.parseInt(args[0]), z = Integer.parseInt(args[1]);
        TerrainEngine e = new TerrainEngine(42, EngineSettings.defaults());
        TerrainEngine.Column c = new TerrainEngine.Column();
        for (int dx = -2; dx <= 1; dx++) {
            e.sample(x + dx, z, c);
            e.plateInfo(x + dx, z, c);
            System.out.printf("x=%d h=%.1f cont=%.3f uplift=%.3f plateau=%.3f rift=%.3f plate=%x edge=%.0f conv=%.2f titan=%.3f%n",
                    x + dx, c.height, c.continent, c.uplift, c.plateau, c.rift, c.plateId, c.boundaryDistance,
                    c.convergence, c.plates.titanZone);
        }
    }
}
