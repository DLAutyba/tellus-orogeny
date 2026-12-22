package dev.tellus.engine;

/** Debug: channel columns without water on the HydrologyTest grid (z step via -Dstep). */
public final class DryChannelProbe {
    public static void main(String[] a) {
        TerrainEngine e = new TerrainEngine(Long.parseLong(a[0]), EngineSettings.defaults());
        TerrainEngine.Column c = new TerrainEngine.Column();
        int river = 0, dry = 0;
        for (int x = -6000; x < 6000; x += 7) {
            for (int z = -2000; z < 2000; z += Integer.getInteger("step", 97)) {
                e.sample(x, z, c);
                if (c.riverWidth <= 0) continue;
                river++;
                if (c.waterTop <= Math.floor(c.height)) {
                    dry++;
                    if (Boolean.getBoolean("list")) System.out.printf("  dry %d,%d h %.2f water %d width %.1f lake %b delta %b%n", x, z, c.height, c.waterTop, c.riverWidth, c.lake, c.delta);
                }
            }
        }
        System.out.printf("channel columns %d, dry %d (%.1f%%)%n", river, dry, 100.0 * dry / river);
    }
}
