package dev.tellus.engine;

/** Debug: how many river mouths of each kind in a square of nodes, and where the deltas are. */
public final class MouthStats {
    public static void main(String[] a) {
        TerrainEngine e = new TerrainEngine(Long.parseLong(a[0]), EngineSettings.defaults());
        int r = Integer.parseInt(a[1]);
        Hydrology h = e.hydrology();
        int[] count = new int[3];
        StringBuilder deltas = new StringBuilder();
        for (int i = -r; i < r; i++) {
            for (int j = -r; j < r; j++) {
                Hydrology.Mouth m = h.mouth(Hydrology.id(i, j));
                if (m == null) continue;
                count[m.kind]++;
                if (m.kind == Hydrology.Mouth.BARS && count[2] <= 4) deltas.append(String.format("  bars %.0f %.0f w %.0f ux %.2f uz %.2f coast %.0f%n", m.x, m.z, m.width, m.ux, m.uz, m.coast));
                if (m.delta) {
                    int S = Hydrology.Mouth.SEG;
                    for (int q = 0; q < m.seg.length; q += S) if (m.seg[q + 8] == 0) deltas.append(String.format("    channel at s %.2f w %.1f minor %.0f heading %.2f%n", m.seg[q + 6], m.seg[q + 4], m.seg[q + 10], Math.atan2(m.seg[q + 3] - m.seg[q + 1], m.seg[q + 2] - m.seg[q])));
                }
                if (m.delta) deltas.append(String.format("  delta %.0f %.0f w %.0f reach %.0f band %.2f elong %.2f fan %.2f plain %.2f segs %d bars %d%n",
                        m.apexX, m.apexZ, m.width, m.reach, m.band, m.elong, m.fan, m.plain, m.seg.length / Hydrology.Mouth.SEG, m.bar.length / 4));
            }
        }
        System.out.printf("estuaries %d, deltas %d, bar mouths %d%n%s", count[0], count[1], count[2], deltas);
    }
}
