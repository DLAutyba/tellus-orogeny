package dev.tellus.engine;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

/** Debug: water surface steps between neighbouring wet columns along lines, by kind. */
public final class StepProbe {
    public static void main(String[] a) {
        TerrainEngine e = new TerrainEngine(Long.parseLong(a[0]), EngineSettings.defaults());
        int every = Integer.parseInt(a[1]);
        AtomicInteger lakeRiver = new AtomicInteger(), other = new AtomicInteger(), wet = new AtomicInteger(), places = new AtomicInteger();
        IntStream.rangeClosed(-40_000 / every, 40_000 / every).parallel().forEach(li -> {
            TerrainEngine.Column c = new TerrainEngine.Column();
            for (int axis = 0; axis < 2; axis++) {
                int pw = -1;
                boolean pl = false, pr = false;
                int lastShown = Integer.MIN_VALUE;
                for (int t = -40_000; t <= 40_000; t++) {
                    int x = axis == 0 ? t : li * every, z = axis == 0 ? li * every : t;
                    e.sample(x, z, c);
                    boolean isWet = c.waterTop > Math.floor(c.height);
                    int w = isWet ? c.waterTop : -1;
                    if (isWet) wet.incrementAndGet();
                    if (w > 0 && pw > 0 && Math.abs(w - pw) >= 2 && c.waterTop != EngineSettings.SEA_LEVEL - 1 && pw != EngineSettings.SEA_LEVEL - 1) {
                        boolean lr = (c.lake && pr) || (pl && c.riverWidth > 0);
                        (lr ? lakeRiver : other).incrementAndGet();
                        if (lr && t - lastShown > 300 && places.incrementAndGet() <= 8)
                            System.out.printf("  lake/river step %d -> %d at %d %d%n", pw, w, x, z);
                        if (lr) lastShown = t;
                    }
                    pw = w;
                    pl = c.lake;
                    pr = c.riverWidth > 0;
                }
            }
        });
        System.out.printf("wet %d, lake/river steps %d, other steps %d, lake/river places %d%n", wet.get(), lakeRiver.get(), other.get(), places.get());
    }
}
