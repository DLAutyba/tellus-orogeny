package dev.tellus.engine;

/** Debug: river sources near a point: dry head, pond or spring. */
public final class PondProbe {
    public static void main(String[] args) {
        Hydrology h = new TerrainEngine(Long.parseLong(args[0]), EngineSettings.defaults()).hydrology();
        int x = Integer.parseInt(args[1]), z = Integer.parseInt(args[2]), r = Integer.parseInt(args[3]);
        int[] n = {0};
        h.forEachRiver(x - r, z - r, x + r, z + r, p -> {
            if (p.w[0] > 0 && p.pa != null) return; // not a source
            int k = 0;
            while (k < p.segs && p.w[k] == 0) k++;
            if (n[0]++ > 12) return;
            System.out.printf("source at %.0f %.0f: %s %.1f wide, dry head %s (water %.1f)%n", p.x[k], p.z[k],
                    p.w[k] >= 4 ? "pond" : "spring", p.w[k], k > 0 ? String.format("%.0f blocks from %.0f %.0f", Math.hypot(p.x[k] - p.x[0], p.z[k] - p.z[0]), p.x[0], p.z[0]) : "none", p.pb.top);
        });
    }
}
