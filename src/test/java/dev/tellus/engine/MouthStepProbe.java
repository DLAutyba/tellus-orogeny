package dev.tellus.engine;

import java.util.ArrayList;
import java.util.List;

/** Debug: river mouths whose water past the coast is not at the sea's level (as RiverProfileTest). */
public final class MouthStepProbe {
    public static void main(String[] args) {
        int sea = EngineSettings.SEA_LEVEL, r = 9000;
        for (String s : args) {
            long seed = Long.parseLong(s);
            TerrainEngine e = new TerrainEngine(seed, EngineSettings.defaults());
            TerrainEngine.Column c = new TerrainEngine.Column();
            List<Hydrology.Piece> all = new ArrayList<>();
            e.hydrology().forEachRiver(-r, -r, r, r, all::add);
            for (Hydrology.Piece p : all) {
                if (!p.coastal || p.coastTg >= 1) continue;
                double len = 0;
                for (int k = 0; k < p.segs; k++) len += Math.hypot(p.x[k + 1] - p.x[k], p.z[k + 1] - p.z[k]);
                double from = Math.max(0.5, p.coastTg - 120 / len), to = Math.min(1, p.coastTg + 15 / len);
                for (double tg = from; tg <= to; tg += 1.0 / len) {
                    double f = tg * p.segs;
                    int k = Math.min(p.segs - 1, (int) f);
                    double t = f - k;
                    double x = p.x[k] + (p.x[k + 1] - p.x[k]) * t, z = p.z[k] + (p.z[k + 1] - p.z[k]) * t;
                    e.sample((int) Math.floor(x), (int) Math.floor(z), c);
                    if (c.waterTop <= Math.floor(c.height)) continue;
                    if (tg >= p.coastTg && c.waterTop != sea - 1 && !c.lake) {
                        System.out.printf("%d %d,%d water %d ground %.1f tg %.3f coastTg %.3f segs %d sea %b trib %b delta %b w %.1f river %.1f%n", seed, (int) x, (int) z,
                                c.waterTop, c.height, tg, p.coastTg, p.segs, p.sea, p.trib, c.delta, p.w[k], c.riverWidth);
                        break;
                    }
                }
            }
        }
    }
}
