package dev.tellus.engine;

import java.util.ArrayList;
import java.util.List;

/** Debug: dry columns on river middle lines (as RiverProfileTest's longitudinal walk). */
public final class DryLineProbe {
    public static void main(String[] args) {
        int r = 9000;
        for (String s : args) {
            long seed = Long.parseLong(s);
            TerrainEngine e = new TerrainEngine(seed, EngineSettings.defaults());
            TerrainEngine.Column c = new TerrainEngine.Column();
            List<Hydrology.Piece> all = new ArrayList<>();
            e.hydrology().forEachRiver(-r, -r, r, r, all::add);
            long samples = 0, dry = 0;
            int shown = 0;
            int[] byTg = new int[10];
            for (int i = 0; i < all.size(); i += 3) {
                Hydrology.Piece p = all.get(i);
                double len = 0;
                for (int k = 0; k < p.segs; k++) len += Math.hypot(p.x[k + 1] - p.x[k], p.z[k + 1] - p.z[k]);
                int pieceDry = 0;
                for (double tg = 0.03; tg < 0.97; tg += 1.5 / Math.max(1, len)) {
                    double f = tg * p.segs;
                    int k = Math.min(p.segs - 1, (int) f);
                    double t = f - k;
                    double x = p.x[k] + (p.x[k + 1] - p.x[k]) * t, z = p.z[k] + (p.z[k + 1] - p.z[k]) * t;
                    e.sample((int) Math.floor(x), (int) Math.floor(z), c);
                    samples++;
                    if (c.waterTop <= Math.floor(c.height)) {
                        dry++;
                        pieceDry++;
                        byTg[(int) (tg * 10)]++;
                    }
                }
                if (pieceDry > 20 && shown++ < 6) System.out.printf("  piece at %d,%d segs %d dry %d coastal %b trib %b falls %b w %.1f%n", (int) p.x[p.segs / 2], (int) p.z[p.segs / 2], p.segs, pieceDry, p.coastal, p.trib, p.falls(), p.w[p.segs / 2]);
            }
            System.out.printf("seed %d: %d samples, %d dry, by tenth %s%n", seed, samples, dry, java.util.Arrays.toString(byTg));
        }
    }
}
