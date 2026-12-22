package dev.tellus.engine;

/** Debug: river mouths in a region, deltas first. */
public final class MouthProbe {
    public static void main(String[] args) {
        Hydrology h = new TerrainEngine(Long.parseLong(args[0]), EngineSettings.defaults()).hydrology();
        int r = 20480 / Hydrology.G, deltas = 0, estuaries = 0;
        java.util.List<Hydrology.Mouth> list = new java.util.ArrayList<>();
        for (int i = -r; i < r; i++) {
            for (int j = -r; j < r; j++) {
                Hydrology.Mouth m = h.mouth(Hydrology.id(i, j));
                if (m == null) continue;
                if (m.delta) deltas++;
                else estuaries++;
                list.add(m);
            }
        }
        list.sort((a, b) -> Double.compare(b.width, a.width));
        System.out.println(deltas + " deltas, " + estuaries + " estuaries");
        for (int k = 0; k < Math.min(8, list.size()); k++) {
            Hydrology.Mouth m = list.get(k);
            System.out.printf("  %s width %.0f at %.0f %.0f dir %.2f %.2f%n", m.delta ? "delta" : "estuary", m.width, m.x, m.z, m.ux, m.uz);
        }
    }
}
