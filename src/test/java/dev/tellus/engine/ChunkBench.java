package dev.tellus.engine;

/** Debug: engine time per chunk (18x18 columns, as the chunk generator samples), one thread. */
public final class ChunkBench {
    public static void main(String[] args) {
        long seed = Long.parseLong(args[0]);
        int cx = Integer.parseInt(args[1]), cz = Integer.parseInt(args[2]), n = Integer.parseInt(args[3]);
        TerrainEngine e = new TerrainEngine(seed, EngineSettings.defaults());
        TerrainEngine.Column c = new TerrainEngine.Column();
        for (int round = 0; round < 2; round++) {
            long t0 = System.nanoTime();
            for (int i = 0; i < n; i++) {
                for (int j = 0; j < n; j++) {
                    int bx = cx + i * 16 + round * 4096, bz = cz + j * 16;
                    for (int dz = -1; dz <= 16; dz++) for (int dx = -1; dx <= 16; dx++) e.sample(bx + dx, bz + dz, c);
                }
            }
            double ms = (System.nanoTime() - t0) / 1e6 / (n * n);
            System.out.printf("round %d: %.2f ms per chunk%n", round, ms);
        }
    }
}
