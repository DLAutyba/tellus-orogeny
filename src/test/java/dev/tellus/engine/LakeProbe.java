package dev.tellus.engine;

import java.util.IdentityHashMap;
import java.util.Map;

/** Debug: lake counts by depth and area in a square of nodes. */
public final class LakeProbe {
    public static void main(String[] args) {
        long seed = args.length > 0 ? Long.parseLong(args[0]) : 12345;
        TerrainEngine e = new TerrainEngine(seed, EngineSettings.defaults());
        Hydrology h = e.hydrology();
        int r = 160;
        Map<RiverNodes.Lake, double[]> lakes = new IdentityHashMap<>();
        int land = 0;
        for (int i = -r; i < r; i++) for (int j = -r; j < r; j++) {
            long n = RiverNodes.id(i, j);
            if (h.drainage.ocean(n)) continue;
            land++;
            RiverNodes.Lake l = h.drainage.wetLakeAt(n);
            if (l != null) lakes.computeIfAbsent(l, k -> new double[]{h.nodes.steep(k.pit)});
        }
        int[] byDepth = new int[6];
        int[] byArea = new int[5];
        int mountain = 0, plainRandom = 0;
        for (var en : lakes.entrySet()) {
            RiverNodes.Lake l = en.getKey();
            double d = l.depth;
            byDepth[d < 8 ? 0 : d < 14 ? 1 : d < 20 ? 2 : d < 30 ? 3 : d < 50 ? 4 : 5]++;
            byArea[l.area <= 1 ? 0 : l.area <= 3 ? 1 : l.area <= 10 ? 2 : l.area <= 40 ? 3 : 4]++;
            if (en.getValue()[0] > 0.7) mountain++;
            if (d < 8) plainRandom++;
        }
        System.out.printf("land nodes %d, wet lakes %d (steep>0.7: %d)%n", land, lakes.size(), mountain);
        System.out.println("depth <8,<14,<20,<30,<50,50+: " + java.util.Arrays.toString(byDepth));
        System.out.println("area 1,<=3,<=10,<=40,40+: " + java.util.Arrays.toString(byArea));
    }
}
