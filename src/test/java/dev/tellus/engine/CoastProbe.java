package dev.tellus.engine;

/** Debug: how fast the continent value changes at the coast (blocks per 0.01). */
public final class CoastProbe {
    public static void main(String[] args) {
        TerrainEngine e = new TerrainEngine(Long.parseLong(args[0]), EngineSettings.defaults());
        TerrainEngine.Column c = new TerrainEngine.Column();
        java.util.Random r = new java.util.Random(1);
        java.util.List<Double> per = new java.util.ArrayList<>();
        int found = 0;
        while (found < 200) {
            int x = r.nextInt(60000) - 30000, z = r.nextInt(60000) - 30000;
            e.sample(x, z, c);
            if (Math.abs(c.continent) > 0.004) continue;
            double c0 = c.continent;
            e.sample(x + 16, z, c);
            double gx = (c.continent - c0) / 16;
            e.sample(x, z + 16, c);
            double gz = (c.continent - c0) / 16;
            double g = Math.hypot(gx, gz);
            per.add(0.01 / g);
            found++;
        }
        java.util.Collections.sort(per);
        System.out.printf("blocks per 0.01 of continent at the coast: p10 %.0f, median %.0f, p90 %.0f%n",
                per.get(20), per.get(100), per.get(180));
    }
}
