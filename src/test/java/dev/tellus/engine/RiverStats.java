package dev.tellus.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Debug: geometry of the river courses in a square of nodes around (0, 0).
 * Usage: RiverStats seed radiusNodes [list]
 *
 * <ul>
 *   <li>grid: share of river length running within 4 degrees of a lattice direction (0, 45, 90...);
 *       for directions spread evenly it is 8/45 = 18%;</li>
 *   <li>straight: share of length in runs that turn less than 6 degrees over 100 blocks;</li>
 *   <li>sinuosity: course length / chord per link, mean and spread;</li>
 *   <li>junction gap: how far a tributary ends outside the bigger river's channel;</li>
 *   <li>junction angle: between the tributary's last direction and the river it joins;</li>
 *   <li>touch: places where two unrelated channels come closer than their widths.</li>
 * </ul>
 */
public final class RiverStats {
    public static void main(String[] args) {
        long seed = Long.parseLong(args[0]);
        int r = Integer.parseInt(args[1]);
        boolean list = args.length > 2;
        TerrainEngine e = new TerrainEngine(seed, EngineSettings.defaults());
        Hydrology h = e.hydrology();
        int g = Hydrology.G;
        List<Hydrology.Piece> pieces = new ArrayList<>();
        Map<Hydrology.Piece, Long> nodeOf = new HashMap<>();
        h.forEachRiver(-r * g, -r * g, r * g, r * g, p -> {
            pieces.add(p);
            nodeOf.put(p, p.pb.node);
        });

        double total = 0, onGrid = 0, straightLen = 0;
        double sinSum = 0, sinSq = 0;
        int links = 0, halves = 0, chordGrid = 0;
        double[] bins = new double[10];
        for (Hydrology.Piece p : pieces) {
            if (p.coastal) continue;
            double len = 0;
            for (int k = 0; k < p.segs; k++) {
                double dx = p.x[k + 1] - p.x[k], dz = p.z[k + 1] - p.z[k];
                double l = Math.hypot(dx, dz);
                if (l == 0) continue;
                double a = Math.toDegrees(Math.atan2(dz, dx));
                double m = ((a % 45) + 45) % 45;
                if (Math.min(m, 45 - m) < 4) onGrid += l;
                total += l;
                len += l;
            }
            double chord = Math.hypot(p.x[p.segs] - p.x[0], p.z[p.segs] - p.z[0]);
            if (chord > 40) {
                // Each half of a piece (about one node spacing): does its chord run along the lattice?
                for (int hlf = 0; hlf < 2; hlf++) {
                    int k0 = hlf == 0 ? 0 : p.segs / 2, k1 = hlf == 0 ? p.segs / 2 : p.segs;
                    double ca = Math.toDegrees(Math.atan2(p.z[k1] - p.z[k0], p.x[k1] - p.x[k0]));
                    double cm = ((ca % 45) + 45) % 45;
                    halves++;
                    if (Math.min(cm, 45 - cm) < 5) chordGrid++;
                }
                double s = len / chord;
                sinSum += s;
                sinSq += s * s;
                links++;
                bins[(int) Math.min(9, (s - 1) / 0.1)]++;
            }
            // Straight runs: arc windows of ~100 blocks whose direction changes < 6 degrees.
            double[] cum = new double[p.segs + 1];
            for (int k = 0; k < p.segs; k++) cum[k + 1] = cum[k] + Math.hypot(p.x[k + 1] - p.x[k], p.z[k + 1] - p.z[k]);
            for (int k = 0; k < p.segs; k++) {
                int j = k;
                while (j < p.segs && cum[j + 1] - cum[k] < 100) j++;
                if (j >= p.segs) break;
                double a0 = Math.atan2(p.z[k + 1] - p.z[k], p.x[k + 1] - p.x[k]);
                double maxDev = 0;
                for (int q = k + 1; q <= j; q++) {
                    double aq = Math.atan2(p.z[q + 1] - p.z[q], p.x[q + 1] - p.x[q]);
                    double d = Math.abs(Math.atan2(Math.sin(aq - a0), Math.cos(aq - a0)));
                    maxDev = Math.max(maxDev, d);
                }
                if (Math.toDegrees(maxDev) < 6) straightLen += cum[k + 1] - cum[k];
            }
        }
        // Corners: vertices where the polyline turns by more than 30 degrees (shows as a kink).
        int verts = 0, corners = 0;
        for (Hydrology.Piece p : pieces) {
            for (int k = 1; k < p.segs; k++) {
                double ax = p.x[k] - p.x[k - 1], az = p.z[k] - p.z[k - 1], bx = p.x[k + 1] - p.x[k], bz = p.z[k + 1] - p.z[k];
                if (Math.hypot(ax, az) < 1e-9 || Math.hypot(bx, bz) < 1e-9) continue;
                verts++;
                if (Math.abs(Math.atan2(ax * bz - az * bx, ax * bx + az * bz)) > Math.toRadians(30)) corners++;
            }
        }
        double mean = sinSum / Math.max(1, links);
        System.out.printf("corners over 30 degrees: %d of %d vertices (%.2f%%)%n", corners, verts, 100.0 * corners / Math.max(1, verts));
        System.out.printf("pieces %d, length %.0f km%n", pieces.size(), total / 1000);
        System.out.printf("grid-aligned %.1f%% (even spread 17.8%%), straight runs %.1f%%%n", 100 * onGrid / total, 100 * straightLen / total);
        System.out.printf("half-link chords along the lattice: %.1f%% (even spread 22.2%%)%n", 100.0 * chordGrid / Math.max(1, halves));
        System.out.printf("sinuosity mean %.3f sd %.3f; histogram 1.0..: ", mean, Math.sqrt(Math.max(0, sinSq / Math.max(1, links) - mean * mean)));
        for (double b : bins) System.out.printf("%.0f ", 100 * b / Math.max(1, links));
        System.out.println("%");

        // Junctions: tributary ends against the river they join.
        int jn = 0, outside = 0;
        double gapSum = 0, gapMax = 0, angSum = 0;
        int[] angBins = new int[6];
        for (Hydrology.Piece p : pieces) {
            if (!p.trib || p.coastal) continue;
            long n = nodeOf.get(p), down = h.next(n);
            double ex = p.x[p.segs], ez = p.z[p.segs];
            double best = Double.MAX_VALUE, bestHalf = 0, tx = 0, tz = 0;
            for (Hydrology.Piece q : pieces) {
                if (q == p || nodeOf.get(q) != down) continue;
                for (int k = 0; k < q.segs; k++) {
                    double ax = q.x[k], az = q.z[k], vx = q.x[k + 1] - ax, vz = q.z[k + 1] - az;
                    double l2 = vx * vx + vz * vz;
                    double t = l2 == 0 ? 0 : MathUtil.clamp(((ex - ax) * vx + (ez - az) * vz) / l2, 0, 1);
                    double d = Math.hypot(ax + t * vx - ex, az + t * vz - ez);
                    if (d < best) {
                        best = d;
                        bestHalf = MathUtil.lerp(t, q.w[k], q.w[k + 1]) * 0.5;
                        double l = Math.sqrt(l2);
                        tx = vx / l;
                        tz = vz / l;
                    }
                }
            }
            if (best == Double.MAX_VALUE) continue;
            jn++;
            double gap = Math.max(0, best - bestHalf);
            if (gap > 0.5) outside++;
            gapSum += gap;
            gapMax = Math.max(gapMax, gap);
            int k = p.segs - 1;
            double dx = p.x[k + 1] - p.x[k], dz = p.z[k + 1] - p.z[k], l = Math.hypot(dx, dz);
            if (l > 0) {
                double ang = Math.toDegrees(Math.acos(MathUtil.clamp((dx * tx + dz * tz) / l, -1, 1)));
                angSum += ang;
                angBins[(int) Math.min(5, ang / 30)]++;
            }
        }
        System.out.printf("junctions %d: end outside the main channel %d (%.0f%%), mean gap %.1f, max %.1f; mean angle %.0f deg, by 30 deg: ",
                jn, outside, 100.0 * outside / Math.max(1, jn), gapSum / Math.max(1, jn), gapMax, angSum / Math.max(1, jn));
        for (int b : angBins) System.out.print(b + " ");
        System.out.println();

        // Unrelated channels touching: not the same link chain within two steps.
        int touch = 0;
        for (int i = 0; i < pieces.size(); i++) {
            Hydrology.Piece p = pieces.get(i);
            long np = nodeOf.get(p);
            for (int j = i + 1; j < pieces.size(); j++) {
                Hydrology.Piece q = pieces.get(j);
                if (p.maxX + 60 < q.minX || q.maxX + 60 < p.minX || p.maxZ + 60 < q.minZ || q.maxZ + 60 < p.minZ) continue;
                long nq = nodeOf.get(q);
                if (related(h, np, nq) || related(h, nq, np)) continue;
                if (h.next(np) == h.next(nq)) continue; // two tributaries of one junction
                outer:
                for (int a = 0; a <= p.segs; a++) {
                    for (int b = 0; b <= q.segs; b++) {
                        double d = Math.hypot(p.x[a] - q.x[b], p.z[a] - q.z[b]);
                        if (d < 0.5 * (p.w[a] + q.w[b]) + 2) {
                            touch++;
                            if (list) System.out.printf("  touch near %.0f,%.0f%n", p.x[a], p.z[a]);
                            break outer;
                        }
                    }
                }
            }
        }
        System.out.println("unrelated channels touching: " + touch);

        // One river folding onto itself across two pieces: points far apart along the river
        // (more than 3 widths + 24) but closer than a channel and a gap.
        Map<Long, Hydrology.Piece> byNode = new HashMap<>();
        for (Hydrology.Piece p : pieces) byNode.put(nodeOf.get(p), p);
        int fold = 0;
        for (Hydrology.Piece p : pieces) {
            if (p.trib || p.coastal) continue;
            Hydrology.Piece q = byNode.get(h.next(nodeOf.get(p)));
            if (q == null) continue;
            double[] sp = arc(p), sq = arc(q);
            outer:
            for (int a = 0; a <= p.segs; a++) {
                for (int b = 0; b <= q.segs; b++) {
                    double ww = 0.5 * (p.w[a] + q.w[b]);
                    double along = sp[p.segs] - sp[a] + sq[b];
                    if (along < 3 * ww + 24) continue;
                    double d = Math.hypot(p.x[a] - q.x[b], p.z[a] - q.z[b]);
                    if (d < ww + Math.max(8, ww)) {
                        fold++;
                        if (list) System.out.printf("  fold near %.0f,%.0f%n", p.x[a], p.z[a]);
                        break outer;
                    }
                }
            }
        }
        System.out.println("river folding onto itself across pieces: " + fold);
        if (list) {
            // Some rivers by size, away from the sea, for renders.
            for (Hydrology.Piece p : pieces) {
                if (p.coastal || p.falls()) continue;
                double w = p.w[p.segs / 2];
                String cls = w < 5 ? "S" : w < 14 ? "M" : w > 30 ? "L" : null;
                if (cls == null) continue;
                long n = nodeOf.get(p);
                if (Math.floorMod(Hydrology.ni(n) * 7 + Hydrology.nj(n) * 3, 23) != 0) continue;
                System.out.printf("  %s w %.0f at %.0f,%.0f steep %.2f%n", cls, w, p.x[p.segs / 2], p.z[p.segs / 2], p.steep);
            }
        }
    }

    private static double[] arc(Hydrology.Piece p) {
        double[] s = new double[p.segs + 1];
        for (int k = 0; k < p.segs; k++) s[k + 1] = s[k] + Math.hypot(p.x[k + 1] - p.x[k], p.z[k + 1] - p.z[k]);
        return s;
    }

    /** True when b is a, or lies at most two links downstream of a. */
    private static boolean related(Hydrology h, long a, long b) {
        long c = a;
        for (int k = 0; k < 3 && c != Hydrology.NONE; k++) {
            if (c == b) return true;
            c = h.next(c);
        }
        return false;
    }
}
