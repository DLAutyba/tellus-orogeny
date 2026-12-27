package dev.tellus.engine;

/** Debug: the delta mouths around a point, and a character map of the ground there. */
public final class DeltaProbe {
    public static void main(String[] a) {
        long seed = Long.parseLong(a[0]);
        int x = Integer.parseInt(a[1]), z = Integer.parseInt(a[2]);
        int step = a.length > 3 ? Integer.parseInt(a[3]) : 8;
        TerrainEngine e = new TerrainEngine(seed, EngineSettings.defaults());
        Hydrology h = e.hydrology();
        int ci = Math.floorDiv(x, RiverNodes.G), cj = Math.floorDiv(z, RiverNodes.G);
        for (int i = ci - 4; i <= ci + 4; i++) {
            for (int j = cj - 4; j <= cj + 4; j++) {
                RiverMouth m = h.mouths.mouth(h.nodes.id(i, j));
                if (m == null) continue;
                System.out.printf("mouth at %.0f %.0f dir %.2f %.2f w %.1f reach %.0f coast %.0f delta %s segs %d lobes %d box %.0f..%.0f %.0f..%.0f%n",
                        m.x, m.z, m.ux, m.uz, m.width, m.reach, m.coast, m.delta, m.seg.length / RiverMouth.SEG, m.bar.length / 4,
                        m.minX, m.maxX, m.minZ, m.maxZ);
            }
        }
        TerrainEngine.Column c = new TerrainEngine.Column();
        int sea = EngineSettings.SEA_LEVEL;
        for (int dz = -40; dz <= 40; dz++) {
            StringBuilder sb = new StringBuilder();
            for (int dx = -60; dx <= 60; dx++) {
                e.sample(x + dx * step, z + dz * step, c);
                int g = (int) Math.floor(c.height);
                boolean wet = c.waterTop > g;
                char ch;
                if (!wet) ch = c.delta ? '#' : g > sea + 3 ? '^' : '.';
                else if (g < sea - 10) ch = ' ';
                else if (c.delta) ch = c.waterTop - g >= 2 ? '~' : '-';
                else ch = c.riverWidth > 0 ? 'r' : ':';
                sb.append(ch);
            }
            System.out.println(sb);
        }
    }
}
