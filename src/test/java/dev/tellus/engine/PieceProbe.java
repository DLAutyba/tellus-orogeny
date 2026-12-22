package dev.tellus.engine;

import java.util.List;

/** Debug: every river piece near a column, with what each segment asks of the ground. */
public final class PieceProbe {
    public static void main(String[] args) {
        TerrainEngine e = new TerrainEngine(Long.parseLong(args[0]), EngineSettings.defaults());
        Hydrology h = e.hydrology();
        int x = Integer.parseInt(args[1]), z = Integer.parseInt(args[2]);
        int cx = Math.floorDiv(x, 64) * 64, cz = Math.floorDiv(z, 64) * 64;
        List<Hydrology.Piece> ps = h.collect(cx, cz, cx + 63, cz + 63);
        TerrainEngine.Column c = new TerrainEngine.Column();
        e.sampleBase(x, z, c);
        System.out.printf("column %d,%d base %.1f%n", x, z, c.height);
        int pi = 0;
        for (Hydrology.Piece p : ps) {
            pi++;
            double best = Double.MAX_VALUE;
            StringBuilder sb = new StringBuilder();
            double nd = Double.MAX_VALUE, nearTg = 0;
            for (int k = 0; k < p.segs; k++) {
                double ax = p.x[k], az = p.z[k], vx = p.x[k + 1] - ax, vz = p.z[k + 1] - az;
                double len2 = vx * vx + vz * vz;
                double tRaw = len2 == 0 ? 0 : ((x - ax) * vx + (z - az) * vz) / len2;
                double t = MathUtil.clamp(tRaw, 0, 1);
                double qx = ax + t * vx - x, qz = az + t * vz - z;
                double d = qx * qx + qz * qz;
                if (d < nd) {
                    nd = d;
                    boolean cap = (k == 0 && tRaw < 0) || (k == p.segs - 1 && tRaw > 1);
                    nearTg = (k + (cap ? tRaw : t)) / p.segs;
                }
            }
            double nearS = p.bank(nearTg);
            sb.append(String.format("    nearest %.1f tg %.3f bank %.1f%n", Math.sqrt(nd), nearTg, nearS));
            for (int k = 0; k < p.segs; k++) {
                double ax = p.x[k], az = p.z[k], vx = p.x[k + 1] - ax, vz = p.z[k + 1] - az;
                double len2 = vx * vx + vz * vz;
                double tRaw = len2 == 0 ? 0 : ((x - ax) * vx + (z - az) * vz) / len2;
                double t = MathUtil.clamp(tRaw, 0, 1);
                double qx = ax + t * vx - x, qz = az + t * vz - z;
                double d = Math.sqrt(qx * qx + qz * qz);
                if (d > Integer.getInteger("maxD", 120)) continue;
                best = Math.min(best, d);
                double bw = MathUtil.lerp(t, p.w[k], p.w[k + 1]);
                double flood = MathUtil.clamp(bw * 0.6, 2, 70) / (1 + 2 * p.steep);
                double tgB = (k + Math.min(t, tRaw)) / p.segs;
                double bank = p.bank(tgB);
                if (p.falls() && d > bw / 2) bank = Math.max(bank, p.bank(tgB, Hydrology.Piece.LAG + Math.min(60, (d - bw / 2) * (d - bw / 2) / 40)));
                double wall = bank + 1 + Math.max(0, d - bw / 2 - flood) * p.steep;
                sb.append(String.format("    seg %d d %.1f tRaw %.2f surf %.1f bank %.1f wall %.1f%n", k, d, tRaw,
                        p.surface((k + t) / p.segs, d, true), bank, wall));
            }
            if (best > Integer.getInteger("maxD", 120)) continue;
            System.out.printf("  coastal %s coastTg %.3f len %.0f end %.2f%n", p.coastal, p.coastTg, p.length, p.surface(1, 0, true)); System.out.printf("  piece %d trib %s steep %.2f falls a=%s b=%s top %.1f%n%s", pi, p.trib, p.steep,
                    p.pa == null ? "-" : java.util.Arrays.toString(p.pa.at) + "/" + p.pa.len, java.util.Arrays.toString(p.pb.at) + "/" + p.pb.len, p.pb.top, sb);
        }
    }
}
