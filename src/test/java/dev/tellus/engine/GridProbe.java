package dev.tellus.engine;

/** Debug: ground/water grid around a block: "g" dry ground, "g~w" water over ground. */
public final class GridProbe {
    public static void main(String[] args) {
        TerrainEngine e = new TerrainEngine(Long.parseLong(args[0]), EngineSettings.defaults());
        int cx = Integer.parseInt(args[1]), cz = Integer.parseInt(args[2]), r = Integer.parseInt(args[3]);
        TerrainEngine.Column c = new TerrainEngine.Column();
        System.out.print("z\\x  ");
        for (int x = cx - r; x <= cx + r; x++) System.out.printf("%8d", x);
        System.out.println();
        for (int z = cz - r; z <= cz + r; z++) {
            System.out.printf("%6d", z);
            for (int x = cx - r; x <= cx + r; x++) {
                e.sample(x, z, c);
                int g = (int) Math.floor(c.height);
                System.out.printf("%8s", c.waterTop > g ? g + "~" + c.waterTop : String.valueOf(g));
            }
            System.out.println();
        }
    }
}
