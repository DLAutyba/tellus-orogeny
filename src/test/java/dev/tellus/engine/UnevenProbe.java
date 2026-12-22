package dev.tellus.engine;

import java.util.ArrayList;
import java.util.List;

/** Debug: where cross-sections find water at two levels (same walk as RiverProfileTest). */
public final class UnevenProbe {
    public static void main(String[] args) {
        int sea = EngineSettings.SEA_LEVEL, r = 9000;
        for (String s : args) {
            long seed = Long.parseLong(s);
            TerrainEngine e = new TerrainEngine(seed, EngineSettings.defaults());
            TerrainEngine.Column c = new TerrainEngine.Column();
            List<Hydrology.Piece> all = new ArrayList<>();
            e.hydrology().forEachRiver(-r, -r, r, r, all::add);
            int sections = 0, coastal = 0, trib = 0, other = 0, curved = 0;
            for (int i = 0; i < all.size(); i += 3) {
                Hydrology.Piece p = all.get(i);
                if (p.falls()) continue;
                for (double tg = 0.2; tg < 0.85; tg += 0.15) {
                    double f = tg * p.segs;
                    int k = Math.min(p.segs - 1, (int) f);
                    double t = f - k, vx = p.x[k + 1] - p.x[k], vz = p.z[k + 1] - p.z[k], l = Math.max(1e-9, Math.hypot(vx, vz));
                    double ax = p.x[k] + vx * t, az = p.z[k] + vz * t, dx = vx / l, dz = vz / l;
                    double half = 0.5 * p.w[Math.min(p.segs, (int) Math.round(tg * p.segs))];
                    e.sample((int) Math.floor(ax), (int) Math.floor(az), c);
                    if (c.waterTop <= Math.floor(c.height) || c.lake || c.delta || c.offshore || c.waterTop <= sea) continue;
                    int water = c.waterTop;
                    sections++;
                    for (int o = (int) -half - 24; o <= half + 24; o++) {
                        int x = (int) Math.floor(ax - dz * o), z = (int) Math.floor(az + dx * o);
                        e.sample(x, z, c);
                        if (Math.abs(o) < half - 1.5 && c.waterTop > Math.floor(c.height) && c.waterTop != water && c.riverWidth > 0) {
                            double bend = Math.abs(p.k[k]) * 2 * half;
                            if (p.coastal) coastal++;
                            else if (p.trib) trib++;
                            else other++;
                            if (bend > 0.15) curved++;
                            System.out.printf("  %d %d,%d %d in %d coastal %b trib %b w %.0f bend %.2f segs %d%n", seed, x, z, c.waterTop, water, p.coastal, p.trib, 2 * half, bend, p.segs);
                            if (!Boolean.getBoolean("all")) break;
                        }
                    }
                }
            }
            System.out.printf("seed %d: sections %d, uneven coastal %d trib %d other %d (curved %d)%n", seed, sections, coastal, trib, other, curved);
        }
    }
}
