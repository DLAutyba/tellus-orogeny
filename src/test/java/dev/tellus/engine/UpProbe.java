package dev.tellus.engine;

/** Debug: walks up the main stem from a node. */
public final class UpProbe {
    public static void main(String[] args) {
        TerrainEngine e = new TerrainEngine(Long.parseLong(args[0]), EngineSettings.defaults());
        Hydrology h = e.hydrology();
        long n = Hydrology.id(Integer.parseInt(args[1]), Integer.parseInt(args[2]));
        for (int k = 0; k < 12; k++) {
            System.out.printf("(%d,%d) h %.1f sed %.1f ground %.1f surf %.1f acc %.1f%n", Hydrology.ni(n), Hydrology.nj(n),
                    h.h(n), h.sediment(n), h.ground(n), h.surf(n), h.acc(n));
            long best = Hydrology.NONE;
            double bs = Double.MAX_VALUE;
            for (int a = -1; a <= 1; a++) for (int b = -1; b <= 1; b++) {
                long m = Hydrology.id(Hydrology.ni(n) + a, Hydrology.nj(n) + b);
                if (m != n && !h.ocean(m) && h.next(m) == n && h.surf(m) < bs) { bs = h.surf(m); best = m; }
            }
            if (best == Hydrology.NONE) break;
            n = best;
        }
    }
}
