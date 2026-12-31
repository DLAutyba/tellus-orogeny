package dev.tellus.world;

import dev.tellus.engine.Caves;
import dev.tellus.engine.Hash;
import dev.tellus.engine.Noise;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.PointedDripstoneBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;

/**
 * What lies on the floor of a cave and hangs from its roof: gravel and rubble in patches, puddles and still brooks sunk into
 * the floor, ice under cold land, basalt by volcanoes. In broad patches, never sprinkled block by block; the green and the
 * dripstone caves are dressed by the game itself.
 */
final class CaveDress {
    private static final Noise PATCH = new Noise(0xCA7E1L), WET = new Noise(0xCA7E2L);
    private static final BlockState GRAVEL = Blocks.GRAVEL.defaultBlockState(), COBBLE = Blocks.COBBLESTONE.defaultBlockState(), DEEP_COBBLE = Blocks.COBBLED_DEEPSLATE.defaultBlockState(),
            TUFF = Blocks.TUFF.defaultBlockState(), CLAY = Blocks.CLAY.defaultBlockState(), ANDESITE = Blocks.ANDESITE.defaultBlockState(), MOSSY = Blocks.MOSSY_COBBLESTONE.defaultBlockState(),
            ICE = Blocks.PACKED_ICE.defaultBlockState(), BLUE_ICE = Blocks.BLUE_ICE.defaultBlockState(), SNOW = Blocks.SNOW_BLOCK.defaultBlockState(),
            BASALT = Blocks.SMOOTH_BASALT.defaultBlockState(), BLACKSTONE = Blocks.BLACKSTONE.defaultBlockState(), MAGMA = Blocks.MAGMA_BLOCK.defaultBlockState(), WATER = Blocks.WATER.defaultBlockState(),
            MOSS = Blocks.MOSS_BLOCK.defaultBlockState(), CARPET = Blocks.MOSS_CARPET.defaultBlockState(), MUD = Blocks.MUD.defaultBlockState(), PACKED_MUD = Blocks.PACKED_MUD.defaultBlockState(),
            SAND = Blocks.SAND.defaultBlockState(), SANDSTONE = Blocks.SANDSTONE.defaultBlockState(), RED_SAND = Blocks.RED_SAND.defaultBlockState(), GRANITE = Blocks.GRANITE.defaultBlockState(),
            ROOTS = Blocks.HANGING_ROOTS.defaultBlockState(), LICHEN = Blocks.GLOW_LICHEN.defaultBlockState(),
            CALCITE = Blocks.CALCITE.defaultBlockState(), STONE = Blocks.STONE.defaultBlockState(), COARSE = Blocks.COARSE_DIRT.defaultBlockState(),
            TIP = Blocks.POINTED_DRIPSTONE.defaultBlockState().setValue(PointedDripstoneBlock.TIP_DIRECTION, Direction.DOWN);

    private static final BlockState STUMP = TIP.setValue(PointedDripstoneBlock.TIP_DIRECTION, Direction.UP);
    private static final BlockState COLUMN = Blocks.BASALT.defaultBlockState(), ROOTED = Blocks.MUDDY_MANGROVE_ROOTS.defaultBlockState(), MUSHROOM = Blocks.BROWN_MUSHROOM.defaultBlockState();
    private static final BlockState BUSH = Blocks.DEAD_BUSH.defaultBlockState(), BONE = Blocks.BONE_BLOCK.defaultBlockState();
    private static final BlockState[] SANDS = {SANDSTONE, SANDSTONE, Blocks.SMOOTH_SANDSTONE.defaultBlockState(), SANDSTONE, Blocks.SMOOTH_SANDSTONE.defaultBlockState(), Blocks.RED_SANDSTONE.defaultBlockState(), SANDSTONE};
    private static final BlockState[] LAYERS = {Blocks.TERRACOTTA.defaultBlockState(), Blocks.ORANGE_TERRACOTTA.defaultBlockState(), Blocks.TERRACOTTA.defaultBlockState(), Blocks.RED_TERRACOTTA.defaultBlockState(),
            Blocks.YELLOW_TERRACOTTA.defaultBlockState(), Blocks.WHITE_TERRACOTTA.defaultBlockState(), Blocks.BROWN_TERRACOTTA.defaultBlockState()};

    private static final BlockState THREAD = Blocks.CAVE_VINES_PLANT.defaultBlockState(), THREAD_END = Blocks.CAVE_VINES.defaultBlockState()
            .setValue(net.minecraft.world.level.block.CaveVines.BERRIES, true).setValue(net.minecraft.world.level.block.GrowingPlantHeadBlock.AGE, 25);
    private static final BlockState DIORITE = Blocks.DIORITE.defaultBlockState();
    /** Marble with a thin grey vein, and rock salt, white and faintly rosy. */
    private static final BlockState[] MARBLE = {CALCITE, CALCITE, DIORITE, CALCITE, CALCITE, CALCITE, ANDESITE, CALCITE, DIORITE},
            SALT = {CALCITE, Blocks.WHITE_TERRACOTTA.defaultBlockState(), CALCITE, DIORITE, CALCITE, Blocks.WHITE_TERRACOTTA.defaultBlockState(), Blocks.WHITE_TERRACOTTA.defaultBlockState()};

    private final ChunkAccess chunk;
    private final byte[] cells;
    private final int minY, bx, bz;
    private final double[] warmth, volcano, shore, salt;
    private final byte[] above = new byte[4];
    private final java.util.List<float[]> pools;
    private final java.util.List<int[]> threads = new java.util.ArrayList<>(), spikes = new java.util.ArrayList<>();
    private final BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();

    /** At the four corners of the chunk: {@code warmth} of the land above, in degrees, and {@code volcano}, 0..1, {@code shore}, how near open water is, {@code salt}, how near a salt lake,
     * and {@code biome}. {@code pools}: of the caves, see {@link Caves#cut}. */
    CaveDress(ChunkAccess chunk, byte[] cells, double[] warmth, double[] volcano, double[] shore, double[] salt, int[] biome, java.util.List<float[]> pools) {
        this.shore = shore;
        this.salt = salt;
        this.pools = pools;
        for (int q = 0; q < 4; q++) above[q] = land(biome[q]);
        this.chunk = chunk;
        this.cells = cells;
        this.volcano = volcano;
        this.warmth = warmth;
        minY = chunk.getMinBuildHeight();
        bx = chunk.getPos().getMinBlockX();
        bz = chunk.getPos().getMinBlockZ();
    }

    private static double at(double[] corners, int lx, int lz) {
        double u = lx / 16.0, v = lz / 16.0;
        return (corners[0] * (1 - u) + corners[1] * u) * (1 - v) + (corners[2] * (1 - u) + corners[3] * u) * v;
    }

    /** What the land above does to the caves right under it. */
    private static final byte BARE = 0, SANDY = 1, RED = 2, MUDDY = 3, GREEN = 4;

    private static byte land(int biome) {
        return switch (dev.tellus.engine.Biomes.name(biome).replaceFirst("^.*:", "")) {
            case "desert", "semi_desert", "beach", "dry_river" -> SANDY;
            case "badlands", "wooded_badlands" -> RED;
            case "swamp", "mangrove_swamp", "peat_bog", "wet_meadow" -> MUDDY;
            case "jungle", "sparse_jungle", "bamboo_jungle", "jungle_river", "dark_forest", "dark_river", "old_growth_spruce_taiga", "old_growth_pine_taiga", "old_growth_birch_forest" -> GREEN;
            default -> BARE;
        };
    }

    /** That of the nearest corner, with an uneven border, down to some forty blocks. */
    private byte above(int lx, int y, int lz, int depth) {
        if (depth > 52) return BARE;
        byte a = above[0];
        double e = 0;
        if (a != above[1] || a != above[2] || a != above[3] || depth > 32) e = edge(lx, y, lz);
        if (depth + 10 * e > 42) return BARE;
        return above[(lx / 16.0 + 0.4 * e > 0.5 ? 1 : 0) + (lz / 16.0 - 0.4 * e > 0.5 ? 2 : 0)];
    }

    /** Coloured layers, two or three blocks each, the same all over the land. */
    private static BlockState layer(int y) {
        return LAYERS[(int) (Hash.unit(Hash.mix(Math.floorDiv(y, 3) * 77L + 5)) * LAYERS.length)];
    }

    /** How damp the air is, 0..1: by a pool, and not far under a river, a lake or the sea. */
    private double damp(int lx, int y, int lz, int depth) {
        // (Nothing green right under cold land.)
        if (depth < 80 && at(warmth, lx, lz) < -0.5) return 0;
        double most = depth < 60 ? 0.75 * at(shore, lx, lz) * (1 - depth / 60.0) : 0;
        for (float[] p : pools) {
            if (p[3] < 0) continue;
            double dx = bx + lx + 0.5 - p[0], dz = bz + lz + 0.5 - p[2], up = Math.max(0, Math.abs(y - p[1]) - 4) / 7;
            if (up < 1) most = Math.max(most, 1 - up - Math.max(0, Math.sqrt(dx * dx + dz * dz) - p[3]) / 9);
        }
        return most;
    }

    /** How near a pool of lava is, 0..1. */
    private double scorched(int lx, int y, int lz) {
        double most = 0;
        for (float[] p : pools) {
            if (p[3] > 0 || Math.abs(y - p[1]) > 9) continue;
            double dx = bx + lx + 0.5 - p[0], dz = bz + lz + 0.5 - p[2];
            most = Math.max(most, 1 - Math.max(0, Math.sqrt(dx * dx + dz * dz) + p[3]) / 10);
        }
        return most;
    }

    /** A little chance from block to block, so that no patch ends in a clean line. */
    private double loose(int lx, int y, int lz) {
        return 0.22 * (chance(lx, y, lz, 0x700C5L) - 0.5);
    }

    /** The dark skin on a lake of lava, broken into plates with glowing seams. */
    void crust(int lx, int y, int lz) {
        double x = bx + lx, z = bz + lz, a = PATCH.sample(x / 8 + 140, z / 8), b = PATCH.sample(x / 5 - 60, z / 5 + 190);
        if (a < -0.05) return;
        double seam = Math.min(Math.abs(b), a + 0.05);
        if (seam > 0.16) put(lx, y, lz, a > 0.45 ? BLACKSTONE : BASALT);
        else if (seam > 0.08) put(lx, y, lz, MAGMA);
    }

    private double chance(int lx, int y, int lz, long what) {
        return Hash.unit(Hash.mix(Hash.cell(what + y * 31L, bx + lx, bz + lz)));
    }

    private boolean open(int lx, int y, int lz) {
        return chunk.getBlockState(at.set(bx + lx, y, bz + lz)).isAir();
    }

    /** Rock salt under the salt lakes, now and then a whole body of marble, both in wavy layers; null in ordinary rock. */
    private BlockState vein(int lx, int y, int lz, int depth, int country) {
        if (country == Caves.LUSH || country == Caves.DARK) return null;
        double x = bx + lx, z = bz + lz, s = at(salt, lx, lz);
        boolean salty = s > 0.1 && depth < 100 && s + 0.25 * edge(lx, y, lz) > 0.4;
        if (!salty) {
            if (country != Caves.PLAIN || depth < 16) return null;
            double body = WET.sample(x / 190 + 400 + y / 300.0, z / 190 - y / 260.0);
            if (body < 0.62 || body + 0.06 * edge(lx, y, lz) < 0.68) return null;
        }
        double wave = y + 5 * PATCH.sample(x / 31 + 200, z / 31) + 1.6 * PATCH.sample(x / 9, z / 9 + 200);
        BlockState[] of = salty ? SALT : MARBLE;
        return of[Math.floorMod((int) Math.floor(wave / (salty ? 1.8 : 1.3)), of.length)];
    }

    /** Over some pools the roof is full of small lights, as in the caves of glow-worms. */
    private boolean worms(int lx, int y, int lz, int depth) {
        if (depth < 12 || pools.isEmpty() || depth < 80 && at(warmth, lx, lz) < -0.5 || WET.sample((bx + lx) / 170.0 - 300, (bz + lz) / 170.0) < 0.4) return false;
        for (float[] p : pools) {
            if (p[3] < 0) continue;
            double dx = bx + lx + 0.5 - p[0], dz = bz + lz + 0.5 - p[2], r = p[3] + 3;
            if (y > p[1] + 2 && y < p[1] + 26 && dx * dx + dz * dz < r * r) return true;
        }
        return false;
    }

    private boolean hot(int lx, int y, int lz) {
        double v = at(volcano, lx, lz);
        return v > 0.1 && v + 0.15 * edge(lx, y, lz) > 0.25;
    }

    private boolean icy(int lx, int y, int lz) {
        double w = at(warmth, lx, lz);
        return w < 0 && w + 1.5 * edge(lx, y, lz) < -1.5;
    }

    /** The uneven border of a kind of cave. */
    private double edge(int lx, int y, int lz) {
        return PATCH.sample((bx + lx) / 19.0 - 40 + 0.03 * y, (bz + lz) / 19.0 + 0.04 * y);
    }

    /** The block of the floor under an open cell at {@code y + 1}; {@code depth}: of rock over it. */
    void floor(int lx, int y, int lz, int depth, int country) {
        if (country == Caves.LUSH || country == Caves.DARK || !rock(lx, y, lz) || !rock(lx, y - 1, lz)) return;
        double x = bx + lx, z = bz + lz, n = PATCH.sample(x / 13 + 0.05 * y, z / 13 - 0.04 * y) + loose(lx, y, lz), m = PATCH.sample(x / 7 + 90, z / 7 + 0.06 * y);
        double heat = scorched(lx, y, lz) + 0.4 * n;
        boolean hot = hot(lx, y, lz) || heat > 0.45, icy = icy(lx, y, lz) && depth < 70;
        if (shore(lx, y + 1, lz) || shore(lx, y, lz)) {
            put(lx, y, lz, hot ? BASALT : m > 0.15 ? CLAY : m > -0.5 ? GRAVEL : y > 0 ? MOSSY : TUFF);
            return;
        }
        // (Sunk into the floor with rock on every side, so that it can never run out.)
        double line = WET.sample(x / 34 + 0.03 * y, z / 34 - 0.03 * y), pond = WET.sample(x / 9 + 50, z / 9 + 0.05 * y);
        if (!hot && heat < 0.05 && depth > 6 && (pond > 0.63 || Math.abs(line) < 0.028 && WET.sample(x / 90 - 30, z / 90 + 0.02 * y) > 0.2) && lx > 0 && lx < 15 && lz > 0 && lz < 15
                && holds(lx - 1, y, lz) && holds(lx + 1, y, lz) && holds(lx, y, lz - 1) && holds(lx, y, lz + 1)) {
            put(lx, y, lz, icy ? ICE : WATER);
            if (m > 0.1) put(lx, y - 1, lz, CLAY);
            return;
        }
        BlockState vein = hot || icy ? null : vein(lx, y, lz, depth, country);
        if (vein != null) {
            put(lx, y, lz, n < -0.55 ? GRAVEL : vein);
            return;
        }
        if (!hot && !icy) {
            double damp = damp(lx, y, lz, depth) + 0.35 * m;
            if (damp > 0.5) {
                if (n > -0.15) put(lx, y, lz, MOSS);
                else if (n < -0.5) put(lx, y, lz, CLAY);
                if (n > -0.1 && chance(lx, y, lz, 0xCA59L) < 0.14 && open(lx, y + 1, lz)) put(lx, y + 1, lz, CARPET);
                return;
            }
            byte land = above(lx, y, lz, depth);
            BlockState bed = switch (land) {
                case SANDY -> n > -0.1 ? SAND : n > -0.5 ? SANDSTONE : null;
                case RED -> n > 0.15 ? RED_SAND : n > -0.5 ? layer(y) : null;
                case MUDDY -> n > 0 ? MUD : n < -0.45 ? CLAY : null;
                case GREEN -> n > 0.2 ? MOSS : null;
                default -> null;
            };
            if (bed != null) {
                put(lx, y, lz, bed == MUD && m > 0.35 ? ROOTED : bed);
                if (bed == MUD && chance(lx, y, lz, 0x5A0L) < 0.05 && open(lx, y + 1, lz)) put(lx, y + 1, lz, MUSHROOM);
                if (bed == SAND || bed == RED_SAND) drift(lx, y + 1, lz, bed, m);
                return;
            }
        }
        if (hot) {
            if (n > 0.55 && m > (y < -40 ? 0.25 : 0.42)) put(lx, y, lz, MAGMA);
            else if (columns(lx, y, lz)) return;
            else if (n > -0.15) put(lx, y, lz, BASALT);
            else if (n < -0.45) put(lx, y, lz, BLACKSTONE);
        } else if (icy) {
            if (n > 0) put(lx, y, lz, ICE);
            else if (n < -0.35) put(lx, y, lz, depth < 25 ? SNOW : GRAVEL);
            else if (m > 0.55) put(lx, y, lz, BLUE_ICE);
        } else if (country == Caves.DRIPSTONE) {
            if (n > 0.15) put(lx, y, lz, CALCITE);
            else if (n < -0.5) put(lx, y, lz, GRAVEL);
        } else if (heap(lx, y, lz)) return;
        else if (n > 0.3) put(lx, y, lz, GRAVEL);
        else if (n < -0.42) put(lx, y, lz, y < 0 ? m > 0 ? DEEP_COBBLE : TUFF : m > 0 ? COBBLE : ANDESITE);
        else if (pond > 0.5 && y > 0) put(lx, y, lz, MOSSY);
        else if (m > 0.2 && chance(lx, y, lz, 0x57A1L) < 0.07 && open(lx, y + 1, lz) && open(lx, y + 3, lz)) put(lx, y + 1, lz, STUMP);
    }

    /** The roof over an open cell at {@code y - 1}, and what hangs from it. */
    void roof(int lx, int y, int lz, int depth, int country) {
        if (!rock(lx, y, lz)) return;
        double x = bx + lx, z = bz + lz, n = PATCH.sample(x / 11 - 70, z / 11 + 0.05 * y);
        if (worms(lx, y, lz, depth)) {
            double u = chance(lx, y, lz, 0x910AL), often = 0.13 + 0.1 * n;
            if (u >= often) return;
            threads.add(new int[]{lx, y, lz, u < 0.2 * often ? 3 : u < 0.5 * often ? 2 : 1});
            return;
        }
        if (country == Caves.LUSH || country == Caves.DARK) return;
        if (hot(lx, y, lz)) {
            if (n > 0.1) put(lx, y, lz, BASALT);
            // (Drops of lava that grew cold as they fell.)
            if (chance(lx, y, lz, 0x1A7AL) < 0.09 + 0.08 * n) spikes.add(new int[]{lx, y, lz, 1 + (int) (2.2 * chance(lx, y, lz, 0x1A7BL)), 1});
        } else if (icy(lx, y, lz) && depth < 62) {
            if (n > 0.2) put(lx, y, lz, ICE);
            if (n > -0.1 && chance(lx, y, lz, 0x1C1CL) < 0.12) spikes.add(new int[]{lx, y, lz, 1 + (int) (4 * chance(lx, y, lz, 0x1C1DL) * chance(lx, y, lz, 0x1C1EL) + 0.6), 0});
        } else if (vein(lx, y, lz, depth, country) instanceof BlockState vein) {
            put(lx, y, lz, vein);
        } else if (!roofOf(lx, y, lz, depth, n) && (n > 0.35 || n > -0.2 && damp(lx, y, lz, depth) > 0.4) && Hash.unit(Hash.mix(Hash.cell(y * 31L, bx + lx, bz + lz))) < 0.16 && cells[(y - 2 - minY) * 256 + lz * 16 + lx] == Caves.AIR) {
            put(lx, y - 1, lz, TIP);
        }
    }

    /** Hangs the threads up once the cave is hollow: one to three blocks with a light at the end, full grown, so that they stay as they are. */
    void threads() {
        for (int[] t : threads) {
            int size = 0;
            while (size < t[3] && open(t[0], t[1] - 1 - size, t[2])) size++;
            for (int k = 1; k <= size; k++) put(t[0], t[1] - k, t[2], k == size ? THREAD_END : THREAD);
        }
        // (Icicles, with room to walk under them.)
        for (int[] t : spikes) {
            int size = 0;
            while (size < t[3] && t[1] - 3 - size > minY && open(t[0], t[1] - 1 - size, t[2]) && open(t[0], t[1] - 3 - size, t[2])) size++;
            for (int k = 1; k <= size; k++) put(t[0], t[1] - k, t[2], t[4] == 1 ? COLUMN : ICE);
        }
    }

    /** Rock that has come down from the roof: a low heap in the middle of a broad patch. */
    private boolean heap(int lx, int y, int lz) {
        double x = bx + lx, z = bz + lz;
        if (WET.sample(x / 41 - 90, z / 41 + 0.02 * y) < 0.12) return false;
        double n = PATCH.sample(x / 6.5 + 33, z / 6.5 - 71);
        if (n < 0.28) return false;
        int high = Math.min(3, (int) ((n - 0.28) * 4.6));
        if (high > 0 && !open(lx, y + high + 2, lz)) return false;
        BlockState of = n > 0.5 ? y < 0 ? DEEP_COBBLE : COBBLE : y < 0 ? TUFF : ANDESITE;
        put(lx, y, lz, of);
        for (int k = 1; k <= high && open(lx, y + k, lz); k++) put(lx, y + k, lz, of);
        return true;
    }

    /** Stumps of basalt columns, in steps, where lava has cooled. */
    private boolean columns(int lx, int y, int lz) {
        double x = bx + lx, z = bz + lz, n = WET.sample(x / 21 + 130, z / 21 - 0.02 * y);
        if (n < 0.22) return false;
        int a = Math.floorDiv(bx + lx + Math.floorDiv(bz + lz, 2), 2), b = Math.floorDiv(bz + lz, 2), high = (int) (4.5 * Math.min(1, 2.2 * (n - 0.22)) * Hash.unit(Hash.mix(Hash.cell(0xBA5A17L, a, b))) + 0.4);
        if (!open(lx, y + high + 2, lz)) high = 0;
        put(lx, y, lz, COLUMN);
        for (int k = 1; k <= high && open(lx, y + k, lz); k++) put(lx, y + k, lz, COLUMN);
        return true;
    }

    /** The bed of a pool or of a river under the ground. */
    void bed(int lx, int y, int lz, int depth) {
        if (!rock(lx, y, lz)) return;
        double x = bx + lx, z = bz + lz, n = PATCH.sample(x / 9 + 17, z / 9 - 23);
        if (hot(lx, y, lz)) put(lx, y, lz, n > 0.42 ? MAGMA : BASALT);
        else if (above(lx, y, lz, depth) == SANDY) put(lx, y, lz, n > -0.4 ? SANDSTONE : CLAY);
        else if (n > 0.2) put(lx, y, lz, CLAY);
        else if (n < 0.05 && rock(lx, y - 1, lz)) put(lx, y, lz, GRAVEL);
        else if (n < 0.12) put(lx, y, lz, y < 0 ? TUFF : MOSSY);
    }

    /** Whether still water in a cave under cold land has a cover of ice. */
    boolean freezes(int lx, int y, int lz, int depth) {
        return depth < 70 && icy(lx, y, lz) && PATCH.sample((bx + lx) / 12.0 + 61, (bz + lz) / 12.0) > -0.45;
    }

    /** What lies on the sand of a cave: small drifts, dry bushes, now and then an old bone. */
    private void drift(int lx, int y, int lz, BlockState sand, double m) {
        if (!open(lx, y, lz) || cells[(y + 1 - minY) * 256 + lz * 16 + lx] == Caves.KEPT || !open(lx, y + 1, lz)) return;
        double u = chance(lx, y, lz, 0xB054L);
        if (m > 0.62) put(lx, y, lz, sand);
        else if (u < 0.03) put(lx, y, lz, BUSH);
        else if (u > 0.996) put(lx, y, lz, BONE);
    }

    /** Under sand and red earth the roof is of that too, under woods and bogs roots hang from it. True where nothing else may hang. */
    private boolean roofOf(int lx, int y, int lz, int depth, double n) {
        byte land = above(lx, y, lz, depth);
        if (land == SANDY && n > -0.1) put(lx, y, lz, SANDSTONE);
        else if (land == RED && n > -0.4) put(lx, y, lz, layer(y));
        else if ((land == GREEN || land == MUDDY) && depth < 26 && n > 0 && chance(lx, y, lz, 0x2007L) < 0.14 && open(lx, y - 1, lz)) {
            put(lx, y - 1, lz, ROOTS);
            return true;
        }
        return land == SANDY || land == RED;
    }

    /** The rock beside an open cell: basalt by a volcano, ice under cold land, pale bands in the dripstone. */
    void walls(int lx, int y, int lz, int depth, int country) {
        if (country == Caves.LUSH || country == Caves.DARK) return;
        BlockState skin = hot(lx, y, lz) || !pools.isEmpty() && scorched(lx, y, lz) > 0.5 ? Math.floorMod(y + (int) (3 * PATCH.sample((bx + lx) / 23.0, (bz + lz) / 23.0 + 70)), 5) == 0 ? BLACKSTONE : BASALT : icy(lx, y, lz) && depth < 70 ? ICE : country == Caves.DRIPSTONE ? CALCITE : null;
        boolean plain = skin == null || skin == CALCITE;
        BlockState vein = plain ? vein(lx, y, lz, depth, country) : null;
        if (vein != null) {
            for (Direction d : Direction.Plane.HORIZONTAL) {
                int x = lx + d.getStepX(), z = lz + d.getStepZ();
                if (x >= 0 && x < 16 && z >= 0 && z < 16 && rock(x, y, z)) put(x, y, z, vein);
            }
            return;
        }
        if (plain && damp(lx, y, lz, depth) > 0.45) {
            if (chance(lx, y, lz, 0x11C4L) < 0.05) for (Direction d : Direction.Plane.HORIZONTAL) {
                int x = lx + d.getStepX(), z = lz + d.getStepZ();
                if (x < 0 || x > 15 || z < 0 || z > 15 || !rock(x, y, z) || !open(lx, y, lz)) continue;
                put(lx, y, lz, LICHEN.setValue(net.minecraft.world.level.block.MultifaceBlock.getFaceProperty(d), true));
                break;
            }
            skin = MOSS;
        } else if (plain) {
            byte land = above(lx, y, lz, depth);
            if (land == SANDY) skin = SANDS[(int) (Hash.unit(Hash.mix(Math.floorDiv(y, 3) * 91L + 8)) * SANDS.length)];
            else if (land == RED) skin = layer(y);
            else if (land == MUDDY) skin = PACKED_MUD;
            else if (land == GREEN) skin = MOSSY;
            else if (skin == null) {
                // (Else broad bodies of another rock.)
                double body = WET.sample((bx + lx) / 120.0 + 7, (bz + lz) / 120.0 + 0.012 * y) + 0.5 * loose(lx, y, lz);
                skin = body > 0.4 ? ANDESITE : body < -0.4 ? y < 10 ? TUFF : GRANITE : null;
            }
        }
        if (skin == null) return;
        double n = PATCH.sample((bx + lx) / 15.0 + 0.09 * y + 30, (bz + lz) / 15.0 - 0.07 * y);
        n += loose(lx, y, lz);
        if (n < (skin == BASALT || skin == BLACKSTONE ? -0.2 : plain && !(skin == CALCITE || skin == MOSS || skin == MOSSY || skin == PACKED_MUD || skin == ANDESITE || skin == TUFF || skin == GRANITE) ? -0.35 : skin == MOSS || skin == MOSSY ? 0.35 : 0.18)) return;
        for (Direction d : Direction.Plane.HORIZONTAL) {
            int x = lx + d.getStepX(), z = lz + d.getStepZ();
            if (x >= 0 && x < 16 && z >= 0 && z < 16 && rock(x, y, z)) put(x, y, z, skin);
        }
    }

    /** A chamber lined with amethyst: broad bands of it and of calcite, and crystals that stand out from the rock here and there. */
    void gems(int lx, int y, int lz) {
        for (Direction d : Direction.values()) {
            int x = lx + d.getStepX(), z = lz + d.getStepZ(), h = y + d.getStepY();
            if (x < 0 || x > 15 || z < 0 || z > 15 || !rock(x, h, z)) continue;
            double n = PATCH.sample((bx + x) / 6.0 + 0.11 * h, (bz + z) / 6.0 - 0.12 * h), u = Hash.unit(Hash.mix(Hash.cell(0x93E5L + h, bx + x, bz + z)));
            if (n < -0.15) {
                put(x, h, z, n < -0.55 ? Blocks.SMOOTH_BASALT.defaultBlockState() : CALCITE);
                continue;
            }
            put(x, h, z, u < 0.12 ? Blocks.BUDDING_AMETHYST.defaultBlockState() : Blocks.AMETHYST_BLOCK.defaultBlockState());
            if (u > 0.72) put(lx, y, lz, (u > 0.9 ? Blocks.AMETHYST_CLUSTER : u > 0.8 ? Blocks.LARGE_AMETHYST_BUD : Blocks.MEDIUM_AMETHYST_BUD).defaultBlockState().setValue(net.minecraft.world.level.block.AmethystClusterBlock.FACING, d.getOpposite()));
        }
    }

    /** Bare rock round a mouth in place of the soil, and stones that fell from it. */
    void rims(float[] rim, double[] ground, int[] water) {
        for (int q = 0; q < 256; q++) {
            if (rim[q] > 6) continue;
            int lx = q % 16, lz = q / 16, k = (lz + 1) * 18 + lx + 1, top = (int) Math.floor(ground[k]);
            if (water[k] > top) continue;
            double x = bx + lx, z = bz + lz, n = PATCH.sample(x / 5 + 11, z / 5 - 17), out = rim[q] + 0.9 * n;
            if (out < 3.2) {
                for (int y = top; y > top - 6; y--) if (soil(lx, y, lz)) put(lx, y, lz, n > 0.45 ? ANDESITE : n < -0.45 ? COBBLE : STONE);
            } else if (out < 6 && soil(lx, top, lz)) {
                double u = Hash.unit(Hash.mix(Hash.cell(0x5703L, bx + lx, bz + lz)));
                if (u < 0.14) put(lx, top, lz, u < 0.05 && at(warmth, lx, lz) > 0 ? MOSSY : COBBLE);
                else if (u < 0.3) put(lx, top, lz, COARSE);
            }
        }
    }

    private boolean soil(int lx, int y, int lz) {
        BlockState s = chunk.getBlockState(at.set(bx + lx, y, bz + lz));
        return s.is(net.minecraft.tags.BlockTags.DIRT) || s.is(net.minecraft.tags.BlockTags.SAND);
    }

    /** Whether there is a pool beside a block. */
    private boolean shore(int lx, int y, int lz) {
        for (int a = -1; a < 2; a++) for (int b = -1; b < 2; b++) {
            int x = lx + a, z = lz + b;
            if (x >= 0 && x < 16 && z >= 0 && z < 16 && cells[(y - minY) * 256 + z * 16 + x] == Caves.WATER) return true;
        }
        return false;
    }

    private boolean holds(int lx, int y, int lz) {
        return cells[(y - minY) * 256 + lz * 16 + lx] == Caves.ROCK && !chunk.getBlockState(at.set(bx + lx, y, bz + lz)).isAir();
    }

    private boolean rock(int lx, int y, int lz) {
        if (y <= minY + 5 || cells[(y - minY) * 256 + lz * 16 + lx] != Caves.ROCK) return false;
        BlockState s = chunk.getBlockState(at.set(bx + lx, y, bz + lz));
        // (Whole blocks only: not what hangs, grows or lies in a cell that is done already.)
        return s.getFluidState().isEmpty() && s.isSolidRender(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
    }

    private void put(int lx, int y, int lz, BlockState state) {
        TellusChunkGenerator.setBlock(chunk, lx, y, lz, state);
    }
}
