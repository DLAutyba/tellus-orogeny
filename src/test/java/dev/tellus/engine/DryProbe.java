package dev.tellus.engine;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

/** Debug: river columns without water (a river that runs dry somewhere), near the sea or anywhere. */
public final class DryProbe {
    public static void main(String[] a) {
        TerrainEngine e = new TerrainEngine(Long.parseLong(a[0]), EngineSettings.defaults());
        int cx = Integer.parseInt(a[1]), cz = Integer.parseInt(a[2]), n = Integer.parseInt(a[3]);
        int sea = EngineSettings.SEA_LEVEL;
        AtomicInteger dry = new AtomicInteger(), dryCoast = new AtomicInteger(), river = new AtomicInteger();
        IntStream.range(0, n).parallel().forEach(j -> {
            TerrainEngine.Column c = new TerrainEngine.Column();
            for (int i = 0; i < n; i++) {
                int x = cx - n / 2 + i, z = cz - n / 2 + j;
                e.sample(x, z, c);
                if (c.riverWidth < 3 || c.lake) continue;
                river.incrementAndGet();
                if (c.waterTop > (int) Math.floor(c.height)) continue;
                // Only the middle of the channel matters: banks may be dry.
                TerrainEngine.Column d = new TerrainEngine.Column();
                int wetAround = 0;
                for (int q = 0; q < 4; q++) {
                    e.sample(x + (q == 0 ? 1 : q == 1 ? -1 : 0), z + (q == 2 ? 1 : q == 3 ? -1 : 0), d);
                    if (d.riverWidth > 0 && d.waterTop > (int) Math.floor(d.height)) wetAround++;
                }
                if (wetAround < 2) continue;
                dry.incrementAndGet();
                if (c.baseHeight < sea + 6) {
                    if (dryCoast.incrementAndGet() <= 12) System.out.printf("dry by the coast at %d %d h %.2f water %d width %.1f%n", x, z, c.height, c.waterTop, c.riverWidth);
                }
            }
        });
        System.out.printf("%d river columns, %d dry in mid-channel, %d of them by the coast%n", river.get(), dry.get(), dryCoast.get());
    }
}
