package dev.tellus.engine;

/** Debug: why pieces near a point meander or not. */
public final class MeanderProbe {
    public static void main(String[] args) {
        Hydrology h = new TerrainEngine(Long.parseLong(args[0]), EngineSettings.defaults()).hydrology();
        int x = Integer.parseInt(args[1]), z = Integer.parseInt(args[2]), r = Integer.parseInt(args[3]);
        h.forEachRiver(x - r, z - r, x + r, z + r, p -> {
            if (p.maxX < x - r || p.minX > x + r || p.maxZ < z - r || p.minZ > z + r) return;
            Hydrology.Profile l = p.pb;
            System.out.printf("segs %d w %.1f steep %.2f slope %.4f falls %d len %.0f -> omega %.2f%n", p.segs, p.w[p.segs / 2],
                    p.steep, l.drop / l.len, l.at.length, l.len,
                    Hydrology.meander(l, p.steep, p.w[p.segs / 2], l.len / 2, 7));
        });
    }
}
