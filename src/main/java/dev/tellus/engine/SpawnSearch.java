package dev.tellus.engine;

/**
 * Finds where a new world starts: dry, fairly flat land near the origin. Pure Java, uses only the
 * engine, no chunks.
 */
public final class SpawnSearch {
    private static final int STEP = 64;
    public static final int MAX_RADIUS = 40_000;
    /** Players appear at random within this many blocks of the spawn point (game rule spawnRadius). */
    static final int AROUND = 10;

    private SpawnSearch() {}

    /** Nearest good place to (0, 0) on a square spiral: x, first block above the ground, z; or null. */
    public static int[] find(TerrainEngine engine) {
        TerrainEngine.Column c = new TerrainEngine.Column();
        int x = 0, z = 0, dx = STEP, dz = 0, legLength = 1, legStep = 0, legsDone = 0;
        while (Math.abs(x) <= MAX_RADIUS && Math.abs(z) <= MAX_RADIUS) {
            if (good(engine, c, x, z)) return new int[]{x, (int) Math.floor(c.height) + 1, z};
            x += dx;
            z += dz;
            if (++legStep == legLength) {
                legStep = 0;
                int t = dx;
                dx = -dz;
                dz = t;
                if (++legsDone % 2 == 0) legLength++;
            }
        }
        return null;
    }

    /** Leaves the middle column in {@code c}. */
    private static boolean good(TerrainEngine engine, TerrainEngine.Column c, int x, int z) {
        // (The open sea, told by the land alone: no need to work out its rivers.)
        if (engine.rough(x, z, c) < EngineSettings.SEA_LEVEL - 12) return false;
        engine.sample(x, z, c);
        if (!dry(c) || c.height >= 140) return false; // not in water, not on a mountain
        double min = c.height, max = c.height;
        for (int dx = -AROUND; dx <= AROUND; dx += AROUND / 2) {
            for (int dz = -AROUND; dz <= AROUND; dz += AROUND / 2) {
                engine.sample(x + dx, z + dz, c);
                // The bed of a lake is flat ground above sea level too: look at the water.
                if (!dry(c)) return false;
                min = Math.min(min, c.height);
                max = Math.max(max, c.height);
            }
        }
        if (max - min >= 7) return false; // gentle ground
        engine.sample(x, z, c);
        return true;
    }

    private static boolean dry(TerrainEngine.Column c) {
        return c.height > EngineSettings.SEA_LEVEL + 2 && c.waterTop <= (int) Math.floor(c.height);
    }
}
