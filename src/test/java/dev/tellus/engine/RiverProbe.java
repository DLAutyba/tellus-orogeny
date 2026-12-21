package dev.tellus.engine;

/** Debug: follows the river downstream from the node nearest to (x, z). */
public final class RiverProbe {
    public static void main(String[] args) {
        long seed = Long.parseLong(args[0]);
        double x = Double.parseDouble(args[1]), z = Double.parseDouble(args[2]);
        TerrainEngine e = new TerrainEngine(seed, EngineSettings.defaults());
        Hydrology h = e.hydrology();
        long n = h.nearestNode(x, z);
        TerrainEngine.Column c = new TerrainEngine.Column();
        for (int k = 0; k < 14 && n != Hydrology.NONE; k++) {
            int bx = (int) Math.round(h.nodeX(n)), bz = (int) Math.round(h.nodeZ(n));
            e.sample(bx, bz, c);
            Hydrology.Lake wl = h.wetLakeAt(n);
            System.out.printf("(%d,%d) at %d,%d h %.1f ground %.1f surf %.1f acc %.1f | block ground %.1f water %d river %.0f%s%n",
                    Hydrology.ni(n), Hydrology.nj(n), bx, bz, h.h(n), h.ground(n), h.surf(n), h.acc(n),
                    c.height, c.waterTop, c.riverWidth, wl != null ? " LAKE " + wl.level : "");
            n = h.next(n);
        }
    }
}
