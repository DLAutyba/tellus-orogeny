package dev.tellus.engine;

import java.util.stream.LongStream;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SpawnTest {
    /** Up to 0.6.3 the first of these (world seed 611) began on the bed of a lake 34 blocks deep. */
    private static final long[] SEEDS = {7222010020430673002L, 8084459211682318131L, 5687426555557897696L, 776117895905959235L,
            307628122346354757L, 6780849113167864565L, 144290830013914054L, 502383406729115088L, 42, 12345};

    @Test
    void newWorldsBeginOnDryLand() {
        LongStream.of(SEEDS).parallel().forEach(seed -> {
            TerrainEngine engine = new TerrainEngine(seed, EngineSettings.defaults());
            int[] at = SpawnSearch.find(engine);
            assertNotNull(at, "no spawn for seed " + seed);
            TerrainEngine.Column c = new TerrainEngine.Column();
            engine.sample(at[0], at[2], c);
            assertEquals(at[1], (int) Math.floor(c.height) + 1, "spawn height of seed " + seed);
            // Players appear anywhere around the point, not only on it.
            int wet = 0;
            for (int x = -SpawnSearch.AROUND; x <= SpawnSearch.AROUND; x++) {
                for (int z = -SpawnSearch.AROUND; z <= SpawnSearch.AROUND; z++) {
                    engine.sample(at[0] + x, at[2] + z, c);
                    if (c.waterTop > Math.floor(c.height)) wet++;
                }
            }
            assertTrue(wet <= 10, "seed " + seed + ": " + wet + " columns of water around the spawn point");
        });
    }
}
