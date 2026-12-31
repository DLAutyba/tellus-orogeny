package dev.tellus.engine;

/**
 * Trees as they are seen from far away: their crowns, and near by their trunks, as many and as tall as those that really grow in each biome
 * (counted in finished worlds of the mod). They do not stand on the same blocks as the real ones: those need whole chunks.
 */
public final class FarTrees {
    public static final int OAK = 0, BIRCH = 1, SPRUCE = 2, JUNGLE = 3, ACACIA = 4, DARK_OAK = 5, CHERRY = 6, MANGROVE = 7;

    /** Per biome: how much of the ground the crowns cover (0..1), how wide (radius) and how tall they are, the depth of the crown, two kinds and how many are of the second. */
    private record Wood(double cover, double radius, int tall, int crown, int kind, int other, double share) {}

    private static final Wood[] WOODS = new Wood[Biomes.count()];

    private static void set(double cover, double radius, int tall, int crown, int kind, int other, double share, int... biomes) {
        for (int b : biomes) WOODS[b] = new Wood(cover, radius, tall, crown, kind, other, share);
    }

    static {
        set(0.09, 2.6, 10, 5, OAK, SPRUCE, 0.4, Biomes.PLAINS);
        set(0.06, 2.6, 9, 5, OAK, BIRCH, 0.16, Biomes.SUNFLOWER_PLAINS, Biomes.WET_MEADOW);
        set(0.46, 2.8, 13, 6, OAK, BIRCH, 0.12, Biomes.FOREST);
        set(0.55, 2.8, 13, 6, OAK, BIRCH, 0.1, Biomes.FLOWER_FOREST);
        set(0.40, 2.5, 13, 6, BIRCH, OAK, 0.05, Biomes.BIRCH_FOREST, Biomes.OLD_BIRCH);
        set(0.75, 3.4, 12, 5, DARK_OAK, OAK, 0.3, Biomes.DARK_FOREST);
        set(0.12, 3.0, 9, 4, OAK, OAK, 0, Biomes.SWAMP);
        set(0.60, 3.4, 11, 5, MANGROVE, MANGROVE, 0, Biomes.MANGROVE);
        set(0.45, 2.5, 15, 9, SPRUCE, SPRUCE, 0, Biomes.TAIGA, Biomes.MONTANE_FOREST, Biomes.OLD_SPRUCE, Biomes.OLD_PINE);
        set(0.40, 2.3, 13, 8, SPRUCE, SPRUCE, 0, Biomes.SNOWY_TAIGA, Biomes.GROVE);
        set(0.20, 2.8, 9, 3, ACACIA, OAK, 0.3, Biomes.SAVANNA, Biomes.SAVANNA_PLATEAU, Biomes.WINDSWEPT_SAVANNA);
        set(0.20, 3.0, 17, 5, JUNGLE, OAK, 0.25, Biomes.SPARSE_JUNGLE);
        set(0.73, 3.4, 24, 7, JUNGLE, OAK, 0.25, Biomes.JUNGLE, Biomes.BAMBOO);
        set(0.25, 2.8, 9, 4, OAK, OAK, 0, Biomes.WOODED_BADLANDS);
        set(0.35, 3.6, 10, 5, CHERRY, CHERRY, 0, Biomes.CHERRY);
        set(0.02, 2.2, 9, 6, SPRUCE, SPRUCE, 0, Biomes.ALPINE_MEADOW);
        set(0.03, 2.4, 10, 5, OAK, SPRUCE, 0.5, Biomes.MEADOW_STEPPE);
        set(0.012, 2.2, 8, 4, OAK, SPRUCE, 0.17, Biomes.STEPPE);
        set(0.17, 2.0, 8, 5, SPRUCE, SPRUCE, 0, Biomes.TUNDRA);
        set(0.09, 2.0, 7, 4, SPRUCE, BIRCH, 0.2, Biomes.PEAT_BOG);
        set(0.02, 2.2, 10, 6, SPRUCE, SPRUCE, 0, Biomes.SNOWY_PLAINS);
        set(0.21, 3.0, 22, 6, JUNGLE, OAK, 0.2, Biomes.JUNGLE_RIVER);
        set(0.05, 2.5, 10, 5, OAK, BIRCH, 0.1, Biomes.FOOTHILL_RIVER, Biomes.CLEAR_RIVER, Biomes.DARK_RIVER);
        set(0.05, 2.3, 11, 7, SPRUCE, SPRUCE, 0, Biomes.MOUNTAIN_RIVER, Biomes.TAIGA_RIVER);
    }

    private static final long TRUNK = 1L << 40;

    private FarTrees() {}

    /** Whether trees grow on this ground. */
    public static boolean soil(int block) {
        return block == Surface.GRASS || block == Surface.DIRT || block == Surface.PODZOL || block == Surface.MUD || block == Surface.MOSS || block == Surface.ROOTED;
    }

    /** The crown over a column, or 0: see {@link #height}, {@link #leaves} and {@link #kind}. Columns lie {@code step} blocks apart. */
    public static long at(int biome, int x, int z, int step) {
        Wood w = WOODS[biome];
        if (w == null) return 0;
        // Thicker here, thinner there; the same on average.
        double cover = Math.min(0.92, w.cover * (0.45 + 1.1 * Surface.blob(0x7EE5L, x / 44.0, z / 44.0)));
        if (step > 4) {
            long rnd = Hash.cell(0x7EE1L, x, z);
            if (Hash.unit(rnd) >= cover) return 0;
            return pack(w, rnd, Hash.unit(rnd * 31 + 7) * 0.8);
        }
        // At most one tree in every square, somewhere in it, and in as many squares as make up that cover (a column can lie
        // under the crowns of about four of them).
        double side = w.radius * 1.6, each = Math.PI / (1.6 * 1.6) / 4, some = Math.min(1, (1 - Math.pow(1 - cover, 0.25)) / each);
        int cx = (int) Math.floor(x / side), cz = (int) Math.floor(z / side);
        long best = 0;
        for (int q = 0; q < 9; q++) {
            int gx = cx + q % 3 - 1, gz = cz + q / 3 - 1;
            long rnd = Hash.cell(0x7EE3L, gx, gz);
            if (Hash.unit(rnd) >= some) continue;
            double dx = (gx + Hash.unit(rnd * 31 + 7)) * side - x, dz = (gz + Hash.unit(rnd * 37 + 11)) * side - z;
            double far = Math.sqrt(dx * dx + dz * dz) / w.radius;
            if (far >= 1) continue;
            long tree = pack(w, rnd, far);
            // (One column of the grid under each crown is its trunk; farther away it would be as thick as a house.)
            if (step <= 2 && dx >= -0.5 * step && dx < 0.5 * step && dz >= -0.5 * step && dz < 0.5 * step) tree |= TRUNK;
            if (height(tree) > height(best)) best = tree;
        }
        return best;
    }

    private static long pack(Wood w, long rnd, double far) {
        int kind = Hash.unit(rnd * 41 + 13) < w.share ? w.other : w.kind;
        double tall = w.tall * (0.65 + 0.5 * Hash.unit(rnd * 43 + 17));
        // A spruce is a cone, the others are round.
        double drop = kind == SPRUCE ? far * (w.crown - 1) : far * far * (w.crown - 1) * 0.7;
        int top = Math.max(2, (int) Math.round(tall - drop)), under = Math.max(1, (int) Math.round(tall - w.crown));
        return (long) kind << 32 | (long) Math.max(1, top - under) << 16 | top;
    }

    /** How high the top of the crown is over the ground. */
    public static int height(long tree) {
        return (int) (tree & 0xFFFF);
    }

    /** How many blocks of leaves there are, from the top down. */
    public static int leaves(long tree) {
        return (int) (tree >>> 16 & 0xFFFF);
    }

    public static int kind(long tree) {
        return (int) (tree >>> 32 & 0xFF);
    }

    /** Whether the trunk stands under this part of the crown. */
    public static boolean trunk(long tree) {
        return (tree & TRUNK) != 0;
    }
}
