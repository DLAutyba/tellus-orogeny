package dev.tellus.engine;

/** Debug: the same area sampled in parallel and in order must match exactly. */
public final class DetProbe {
    public static void main(String[] args) {
        long seed = Long.parseLong(args[0]);
        int cx = Integer.parseInt(args[1]), cz = Integer.parseInt(args[2]), n = Integer.parseInt(args[3]);
        TerrainEngine ea = new TerrainEngine(seed, EngineSettings.defaults()), eb = new TerrainEngine(seed, EngineSettings.defaults());
        double[] a = grid(ea, cx, cz, n, true);
        double[] b = grid(eb, cx, cz, n, false);
        Hydrology ha = ea.hydrology(), hb = eb.hydrology();
        int g = RiverNodes.G;
        for (int i = Math.floorDiv(cx, g) - 4; i <= Math.floorDiv(cx, g) + 4; i++) {
            for (int j = Math.floorDiv(cz, g) - 4; j <= Math.floorDiv(cz, g) + 4; j++) {
                long m = RiverNodes.id(i, j);
                if (ha.drainage.ocean(m) || ha.levels.acc(m) < RiverNodes.RIVER_MIN_ACC || ha.drainage.next(m) == RiverNodes.NONE) continue;
                if (ha.levels.acc(m) != hb.levels.acc(m) || ha.levels.surf(m) != hb.levels.surf(m) || ha.drainage.next(m) != hb.drainage.next(m)) System.out.println("  node differs " + i + "," + j);
                FallProfile pa = ha.falls.profile(m), pb = hb.falls.profile(m);
                if (pa.top != pb.top || pa.lin != pb.lin || !java.util.Arrays.equals(pa.at, pb.at))
                    System.out.println("  profile differs " + i + "," + j + ": " + java.util.Arrays.toString(pa.at) + " vs " + java.util.Arrays.toString(pb.at) + " lin " + pa.lin + " vs " + pb.lin);
            }
        }
        int diff = 0;
        for (int k = 0; k < n * n; k++) {
            if (a[k] != b[k]) {
                if (diff < 8) {
                    int x = cx - n / 2 + k % n, z = cz - n / 2 + k / n;
                    TerrainEngine.Column c = new TerrainEngine.Column();
                    ea.sample(x, z, c);
                    double again = c.height;
                    System.out.printf("  %d %d: parallel %.3f, in order %.3f, parallel engine again %.3f%n", x, z, a[k], b[k], again);
                }
                diff++;
            }
        }
        System.out.println(diff + " columns differ");
        java.util.List<RiverPiece> la = ha.reaches.collect(cx - n / 2, cz - n / 2, cx + n / 2, cz + n / 2);
        java.util.List<RiverPiece> lb = hb.reaches.collect(cx - n / 2, cz - n / 2, cx + n / 2, cz + n / 2);
        System.out.println("pieces " + la.size() + " vs " + lb.size());
        for (int q = 0; q < Math.min(la.size(), lb.size()); q++) {
            RiverPiece p = la.get(q), r = lb.get(q);
            boolean same = java.util.Arrays.equals(p.x, r.x) && java.util.Arrays.equals(p.w, r.w) && p.trib == r.trib
                    && p.steep == r.steep && (p.pa == null) == (r.pa == null) && p.pb.top == r.pb.top
                    && java.util.Arrays.equals(p.pb.at, r.pb.at) && (p.pa == null || java.util.Arrays.equals(p.pa.at, r.pa.at));
            if (!same) System.out.printf("  piece %d differs: x0 %.1f/%.1f trib %s/%s pb.at %s/%s pa %s/%s%n", q, p.x[0], r.x[0], p.trib, r.trib,
                    java.util.Arrays.toString(p.pb.at), java.util.Arrays.toString(r.pb.at), p.pa == null ? "-" : java.util.Arrays.toString(p.pa.at), r.pa == null ? "-" : java.util.Arrays.toString(r.pa.at));
        }
    }

    static double[] grid(TerrainEngine e, int cx, int cz, int n, boolean parallel) {
        double[] out = new double[n * n];
        java.util.stream.IntStream rows = java.util.stream.IntStream.range(0, n);
        (parallel ? rows.parallel() : rows).forEach(j -> {
            TerrainEngine.Column c = new TerrainEngine.Column();
            for (int i = 0; i < n; i++) {
                e.sample(cx - n / 2 + i, cz - n / 2 + j, c);
                out[j * n + i] = Boolean.getBoolean("base") ? c.baseHeight : c.height;
            }
        });
        return out;
    }
}
