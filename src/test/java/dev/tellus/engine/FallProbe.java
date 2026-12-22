package dev.tellus.engine;

/** Debug: how many river links could fall, and how many do. */
public final class FallProbe {
    public static void main(String[] args) {
        TerrainEngine e = new TerrainEngine(Long.parseLong(args[0]), EngineSettings.defaults());
        Hydrology h = e.hydrology();
        int r = 20480 / Hydrology.G;
        int[] links = new int[5], falls = new int[5], mains = new int[5];
        for (int i = -r; i < r; i++) {
            for (int j = -r; j < r; j++) {
                long n = Hydrology.id(i, j);
                if (h.ocean(n) || h.acc(n) < Hydrology.RIVER_MIN_ACC) continue;
                long d = h.next(n);
                if (d == Hydrology.NONE || h.ocean(d)) continue;
                double drop = h.surf(n) - h.surf(d);
                int c = drop < 6 ? 0 : drop < 15 ? 1 : drop < 30 ? 2 : drop < 60 ? 3 : 4;
                links[c]++;
                Hydrology.Profile p = h.profile(n);
                if (p.falls() > 0) {
                    falls[c]++;
                }
            }
        }
        System.out.println("drop <6,<15,<30,<60,60+ links " + java.util.Arrays.toString(links));
        System.out.println("with falls                  " + java.util.Arrays.toString(falls));
        java.util.List<double[]> all = new java.util.ArrayList<>();
        h.forEachFall(-20480, -20480, 20480, 20480, (x, z, hg, tiers, w) -> all.add(new double[]{x, z, hg, tiers, w}));
        all.sort((a, b) -> Double.compare(b[2], a[2]));
        for (int k = 0; k < Math.min(12, all.size()); k++) {
            double[] q = all.get(k);
            System.out.printf("  fall %.0f high, %d tiers, width %.0f at %.0f %.0f%n", q[2], (int) q[3], q[4], q[0], q[1]);
        }
        all.sort((a, b) -> Double.compare(b[4], a[4]));
        for (int k = 0; k < Math.min(4, all.size()); k++) {
            double[] q = all.get(k);
            System.out.printf("  wide %.0f high, %d tiers, width %.0f at %.0f %.0f%n", q[2], (int) q[3], q[4], q[0], q[1]);
        }
    }
}
