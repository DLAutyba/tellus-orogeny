package dev.tellus.engine;

/** Debug: a checksum of heights and water over an area, to prove two builds give the same world. */
public final class AreaHash {
    public static void main(String[] a) {
        TerrainEngine e = new TerrainEngine(Long.parseLong(a[0]), EngineSettings.defaults());
        int x0 = Integer.parseInt(a[1]), z0 = Integer.parseInt(a[2]), n = Integer.parseInt(a[3]), step = a.length > 4 ? Integer.parseInt(a[4]) : 1;
        TerrainEngine.Column c = new TerrainEngine.Column();
        long hash = 1469598103934665603L;
        for (int j = 0; j < n; j += step) for (int i = 0; i < n; i += step) {
            e.sample(x0 + i, z0 + j, c);
            hash = (hash ^ Double.doubleToLongBits(c.height)) * 1099511628211L;
            hash = (hash ^ c.waterTop) * 1099511628211L;
            hash = (hash ^ Double.doubleToLongBits(c.riverWidth)) * 1099511628211L;
        }
        System.out.printf("%016x%n", hash);
    }
}
