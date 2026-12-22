package dev.tellus.engine;

/** Debug: each main channel of the delta nearest (x, z): where it starts and ends, and the ground there. */
public final class DeltaChannels {
    public static void main(String[] a) {
        TerrainEngine e = new TerrainEngine(Long.parseLong(a[0]), EngineSettings.defaults());
        double x = Double.parseDouble(a[1]), z = Double.parseDouble(a[2]);
        Hydrology h = e.hydrology();
        Hydrology.Mouth best = null;
        for (int i = (int) Math.floor(x / 128) - 6; i <= x / 128 + 6; i++)
            for (int j = (int) Math.floor(z / 128) - 6; j <= z / 128 + 6; j++) {
                Hydrology.Mouth m = h.mouth(Hydrology.id(i, j));
                if (m != null && m.delta && (best == null || Math.hypot(m.apexX - x, m.apexZ - z) < Math.hypot(best.apexX - x, best.apexZ - z))) best = m;
            }
        if (best == null) return;
        TerrainEngine.Column c = new TerrainEngine.Column(), b = new TerrainEngine.Column();
        int S = Hydrology.Mouth.SEG;
        double[] s = best.seg;
        for (int q = 0; q < s.length; q += S) {
            boolean head = s[q + 8] == 0, tail = q + S >= s.length || s[q + S + 8] == 0;
            if (!head && !tail || s[q + 10] > 0) continue;
            double px = head ? s[q] : s[q + 2], pz = head ? s[q + 1] : s[q + 3];
            e.sample((int) px, (int) pz, c);
            e.sampleBase((int) px, (int) pz, b);
            System.out.printf("%s %.0f %.0f w %.1f s %.2f  base %.1f height %.1f water %d delta %s%n", head ? "start" : "  end", px, pz,
                    head ? s[q + 4] : s[q + 5], head ? s[q + 6] : s[q + 7], b.baseHeight, c.height, c.waterTop, c.delta);
        }
    }
}
