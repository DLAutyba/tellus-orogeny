package dev.tellus.engine;

/** Debug: walks up the main stem from a node. */
public final class UpProbe {
    public static void main(String[] args) {
        TerrainEngine e = new TerrainEngine(Long.parseLong(args[0]), EngineSettings.defaults());
        Hydrology h = e.hydrology();
        long n = RiverNodes.id(Integer.parseInt(args[1]), Integer.parseInt(args[2]));
        for (int k = 0; k < 12; k++) {
            System.out.printf("(%d,%d) h %.1f sed %.1f ground %.1f surf %.1f acc %.1f%n", RiverNodes.ni(n), RiverNodes.nj(n),
                    h.nodes.h(n), h.drainage.sediment(n), h.drainage.ground(n), h.levels.surf(n), h.levels.acc(n));
            long best = RiverNodes.NONE;
            double bs = Double.MAX_VALUE;
            for (int a = -1; a <= 1; a++) for (int b = -1; b <= 1; b++) {
                long m = RiverNodes.id(RiverNodes.ni(n) + a, RiverNodes.nj(n) + b);
                if (m != n && !h.drainage.ocean(m) && h.drainage.next(m) == n && h.levels.surf(m) < bs) { bs = h.levels.surf(m); best = m; }
            }
            if (best == RiverNodes.NONE) break;
            n = best;
        }
    }
}
