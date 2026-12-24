package dev.tellus.feature;

import dev.tellus.engine.Surface;
import dev.tellus.world.TellusChunkGenerator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.SweetBerryBushBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;

/**
 * What grows and lies by fresh water, one chunk at a time: reeds, tall grass, ferns and low bushes,
 * fallen trunks and boulders; and the dry shrubs in the bed of a desert river. How much of it, and
 * what, depends on the biome: a thicket in a swamp, strips and groups on a meadow, in a desert only
 * the very edge of the water.
 */
public final class RiversideFeature extends Feature<NoneFeatureConfiguration> {
    /** How far from the water plants of the bank reach, in blocks. */
    private static final int REACH = 4, SIZE = 16 + 2 * REACH;

    private static final ResourceLocation SEMI_DESERT = ResourceLocation.fromNamespaceAndPath("tellus_orogeny", "semi_desert"),
            TUNDRA = ResourceLocation.fromNamespaceAndPath("tellus_orogeny", "tundra");

    private enum Land {
        // How much of the bank is bare, and how dense plants stand elsewhere; trunks, boulders per chunk of bank.
        MEADOW(0.55, 0.6, 0.04, 0.02), FOREST(0.42, 0.6, 0.2, 0.05), TAIGA(0.45, 0.55, 0.22, 0.14), WET(0.32, 0.7, 0.24, 0.03),
        SAVANNA(0.62, 0.45, 0.03, 0), DESERT(0.5, 0.5, 0.01, 0), COLD(0.62, 0.35, 0.02, 0.24);

        final double bare, dense, trunks, boulders;

        Land(double bare, double dense, double trunks, double boulders) {
            this.bare = bare;
            this.dense = dense;
            this.trunks = trunks;
            this.boulders = boulders;
        }
    }

    public RiversideFeature() {
        super(NoneFeatureConfiguration.CODEC);
    }

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> ctx) {
        if (!(ctx.chunkGenerator() instanceof TellusChunkGenerator)) return false;
        WorldGenLevel level = ctx.level();
        RandomSource rnd = ctx.random();
        int x0 = ctx.origin().getX() - REACH, z0 = ctx.origin().getZ() - REACH;
        // The first free block over the ground, and over the water (0 where there is none).
        int[] ground = new int[SIZE * SIZE], water = new int[SIZE * SIZE];
        boolean any = false;
        for (int j = 0; j < SIZE; j++) {
            for (int i = 0; i < SIZE; i++) {
                int g = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x0 + i, z0 + j);
                ground[j * SIZE + i] = g;
                if (level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x0 + i, z0 + j) > g) {
                    water[j * SIZE + i] = waterOver(level, x0 + i, g, z0 + j);
                    any |= water[j * SIZE + i] > 0;
                }
            }
        }
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        Holder<Biome> biome = level.getBiome(pos.set(x0 + SIZE / 2, ground[SIZE * SIZE / 2 + SIZE / 2], z0 + SIZE / 2));
        if (biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_BEACH)) return false;
        if (biome.is(BiomeTags.IS_RIVER)) biome = countryOf(level, pos, biome);
        Land land = landOf(biome);
        if (land == null) return false;
        if (!any) return land == Land.DESERT && dryBed(level, rnd, x0, z0, ground, pos);

        Block leaves = leavesOf(biome), log = logOf(biome);
        int[] bank = new int[256], back = new int[256];
        int banks = 0, backs = 0;
        for (int j = REACH; j < SIZE - REACH; j++) {
            for (int i = REACH; i < SIZE - REACH; i++) {
                int k = j * SIZE + i, g = ground[k];
                if (water[k] > 0) continue;
                double near = 99;
                int over = 0;
                for (int b = -REACH; b <= REACH; b++) {
                    for (int a = -REACH; a <= REACH; a++) {
                        int w = water[k + b * SIZE + a];
                        double d = a * a + b * b;
                        if (w > 0 && d < near) {
                            near = d;
                            over = g - w;
                        }
                    }
                }
                double d = Math.sqrt(near);
                if (d > REACH || over < 0 || over > 2) continue;
                if (d < 2.5) bank[banks++] = k;
                else if (d >= 3) back[backs++] = k;
                int x = x0 + i, z = z0 + j;
                double group = 0.62 * Surface.blob(0x6B17L, x / 11.0, z / 11.0) + 0.38 * Surface.blob(0x6B18L, x / 4.0, z / 4.0);
                if (group < land.bare || rnd.nextDouble() > land.dense * (1 - (d - 1) / (land == Land.DESERT ? 1.5 : REACH + 0.5))) continue;
                plant(level, rnd, pos.set(x, g, z), land, leaves, over == 0 && near < 1.5);
            }
        }
        if (banks < 6) return true;
        if (backs > 0 && rnd.nextDouble() < land.trunks) {
            // (Most places do not suit: a slope, a tree, the water too near.)
            boolean moss = land != Land.SAVANNA && land != Land.DESERT;
            for (int n = 0; n < 6 && !trunk(level, rnd, x0, z0, back[rnd.nextInt(backs)], ground, water, log, moss); n++) { }
        }
        // Boulders: a few together on the bank; more in the mountains.
        double chance = land.boulders + (ground[bank[0]] > 130 ? 0.25 : 0);
        for (int n = 0; n < 3 && rnd.nextDouble() < chance; n++) {
            int k = bank[rnd.nextInt(banks)];
            boulder(level, rnd, x0 + k % SIZE + rnd.nextInt(3) - 1, z0 + k / SIZE + rnd.nextInt(3) - 1, x0, z0, ground, water, land, pos);
            chance = 0.5;
        }
        return true;
    }

    /** Top of still water standing on the ground at g, as its first free block; 0 for a fall. */
    private static int waterOver(WorldGenLevel level, int x, int g, int z) {
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos(x, g, z);
        while (level.getFluidState(p).isSource()) p.move(Direction.UP);
        return p.getY() > g ? p.getY() : 0;
    }

    /** The biome a river runs through, looked up beside it. */
    private static Holder<Biome> countryOf(WorldGenLevel level, BlockPos at, Holder<Biome> river) {
        for (Direction d : Direction.Plane.HORIZONTAL) {
            Holder<Biome> b = level.getBiome(at.relative(d, 14));
            if (!b.is(BiomeTags.IS_RIVER) && !b.is(BiomeTags.IS_OCEAN) && !b.is(BiomeTags.IS_BEACH)) return b;
        }
        return river;
    }

    /** What kind of country this is for the plants of the bank; null where nothing grows. */
    private static Land landOf(Holder<Biome> b) {
        if (b.is(Biomes.SWAMP) || b.is(Biomes.MANGROVE_SWAMP) || b.is(Biomes.DARK_FOREST) || b.is(BiomeTags.IS_JUNGLE)) return Land.WET;
        if (b.is(Biomes.DESERT) || b.is(BiomeTags.IS_BADLANDS)) return Land.DESERT;
        if (b.is(BiomeTags.IS_SAVANNA) || b.is(SEMI_DESERT)) return Land.SAVANNA;
        if (b.is(TUNDRA)) return Land.COLD;
        if (b.is(Biomes.ICE_SPIKES) || b.is(Biomes.FROZEN_PEAKS) || b.is(Biomes.JAGGED_PEAKS) || b.is(Biomes.STONY_SHORE)) return null;
        if (b.value().coldEnoughToSnow(BlockPos.ZERO.atY(64)) || b.is(BiomeTags.IS_MOUNTAIN) && !b.is(BiomeTags.IS_TAIGA) && !b.is(BiomeTags.IS_FOREST)) return Land.COLD;
        if (b.is(BiomeTags.IS_TAIGA)) return Land.TAIGA;
        return b.is(BiomeTags.IS_FOREST) ? Land.FOREST : Land.MEADOW;
    }

    private static Block leavesOf(Holder<Biome> b) {
        return b.is(BiomeTags.IS_TAIGA) || b.is(BiomeTags.IS_MOUNTAIN) ? Blocks.SPRUCE_LEAVES : b.is(BiomeTags.IS_SAVANNA) || b.is(Biomes.DESERT) ? Blocks.ACACIA_LEAVES
                : b.is(BiomeTags.IS_JUNGLE) ? Blocks.JUNGLE_LEAVES : b.is(Biomes.BIRCH_FOREST) || b.is(Biomes.OLD_GROWTH_BIRCH_FOREST) ? Blocks.BIRCH_LEAVES
                : b.is(Biomes.DARK_FOREST) ? Blocks.DARK_OAK_LEAVES : b.is(Biomes.MANGROVE_SWAMP) ? Blocks.MANGROVE_LEAVES : Blocks.OAK_LEAVES;
    }

    private static Block logOf(Holder<Biome> b) {
        return b.is(BiomeTags.IS_TAIGA) || b.is(BiomeTags.IS_MOUNTAIN) ? Blocks.SPRUCE_LOG : b.is(BiomeTags.IS_SAVANNA) || b.is(Biomes.DESERT) ? Blocks.ACACIA_LOG
                : b.is(BiomeTags.IS_JUNGLE) ? Blocks.JUNGLE_LOG : b.is(Biomes.BIRCH_FOREST) || b.is(Biomes.OLD_GROWTH_BIRCH_FOREST) ? Blocks.BIRCH_LOG
                : b.is(Biomes.DARK_FOREST) ? Blocks.DARK_OAK_LOG : b.is(Biomes.MANGROVE_SWAMP) ? Blocks.MANGROVE_LOG
                : b.is(Biomes.CHERRY_GROVE) ? Blocks.CHERRY_LOG : Blocks.OAK_LOG;
    }

    private static void plant(WorldGenLevel level, RandomSource rnd, BlockPos.MutableBlockPos pos, Land land, Block leaves, boolean edge) {
        if (!level.isEmptyBlock(pos)) return;
        int x = pos.getX(), y = pos.getY(), z = pos.getZ();
        // Reeds stand in a few stretches of their own, only level with the water.
        if (edge && Surface.blob(0x6B19L, x / 19.0, z / 19.0) > (land == Land.WET || land == Land.DESERT ? 0.76 : land == Land.COLD ? 1 : 0.82) && rnd.nextInt(2) == 0) {
            BlockState reed = Blocks.SUGAR_CANE.defaultBlockState();
            if (reed.canSurvive(level, pos)) {
                for (int n = 1 + rnd.nextInt(3); n > 0 && level.isEmptyBlock(pos); n--, pos.move(Direction.UP)) level.setBlock(pos, reed, 2);
                return;
            }
        }
        int roll = rnd.nextInt(100);
        int bushes = switch (land) {
            case MEADOW, COLD -> 3;
            case FOREST, TAIGA -> 7;
            case WET -> 9;
            case SAVANNA -> 6;
            case DESERT -> 8;
        };
        // (Not on the gravel and sand of a bar: there a bush was nothing but a cube of leaves.)
        if (roll < bushes && (level.getBlockState(pos.below()).is(BlockTags.DIRT) || land == Land.DESERT && !edge)) {
            bush(level, rnd, pos, leaves);
            return;
        }
        BlockState small = switch (land) {
            case MEADOW -> roll < 40 ? Blocks.TALL_GRASS.defaultBlockState() : Blocks.SHORT_GRASS.defaultBlockState();
            case FOREST -> roll < 30 ? Blocks.TALL_GRASS.defaultBlockState() : roll < 52 ? Blocks.FERN.defaultBlockState()
                    : roll < 60 ? Blocks.LARGE_FERN.defaultBlockState() : Blocks.SHORT_GRASS.defaultBlockState();
            case TAIGA -> roll < 30 ? Blocks.LARGE_FERN.defaultBlockState() : roll < 70 ? Blocks.FERN.defaultBlockState()
                    : roll < 75 ? Blocks.SWEET_BERRY_BUSH.defaultBlockState().setValue(SweetBerryBushBlock.AGE, 2) : Blocks.SHORT_GRASS.defaultBlockState();
            case WET -> roll < 34 ? Blocks.TALL_GRASS.defaultBlockState() : roll < 48 ? Blocks.LARGE_FERN.defaultBlockState()
                    : roll < 70 ? Blocks.FERN.defaultBlockState() : roll < 76 ? Blocks.MOSS_CARPET.defaultBlockState() : Blocks.SHORT_GRASS.defaultBlockState();
            case SAVANNA -> roll < 50 ? Blocks.TALL_GRASS.defaultBlockState() : Blocks.SHORT_GRASS.defaultBlockState();
            case DESERT -> roll < 40 ? Blocks.DEAD_BUSH.defaultBlockState() : Blocks.SHORT_GRASS.defaultBlockState();
            case COLD -> Blocks.SHORT_GRASS.defaultBlockState();
        };
        if (!small.canSurvive(level, pos)) return;
        if (small.getBlock() instanceof DoublePlantBlock) {
            if (level.isEmptyBlock(pos.above())) DoublePlantBlock.placeAt(level, small, pos.immutable(), 2);
        } else {
            level.setBlock(pos, small, 2);
        }
    }

    /** A low bush, one to five blocks wide and never square; it may hang over the water. */
    static void bush(WorldGenLevel level, RandomSource rnd, BlockPos at, Block leaves) {
        BlockPos root = at.immutable();
        if (!level.getBlockState(root.below()).isSolid()) return;
        BlockState state = leaves.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true);
        level.setBlock(root, state, 2);
        for (Direction d : Direction.Plane.HORIZONTAL) {
            BlockPos p = root.relative(d);
            if (rnd.nextInt(5) < 3 && level.isEmptyBlock(p)) {
                level.setBlock(p, state, 2);
                BlockPos corner = p.relative(d.getClockWise());
                if (rnd.nextInt(4) == 0 && level.isEmptyBlock(corner)) level.setBlock(corner, state, 2);
            }
        }
        if (rnd.nextInt(3) == 0 && level.isEmptyBlock(root.above())) level.setBlock(root.above(), state, 2);
    }

    /**
     * A fallen trunk lying some way back from the water. (Never in it or with an end over it: a river is nothing but
     * water.) It rests on the ground with both ends and all but one block of its length, and not where it would roll away.
     */
    private static boolean trunk(WorldGenLevel level, RandomSource rnd, int x0, int z0, int k, int[] ground, int[] water, Block log, boolean moss) {
        BlockPos start = new BlockPos(x0 + k % SIZE, ground[k], z0 + k / SIZE);
        Direction dir = Direction.Plane.HORIZONTAL.getRandomDirection(rnd);
        int length = 3 + rnd.nextInt(4), y = start.getY();
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int n = 0; n < length; n++) {
            int i = k % SIZE + n * dir.getStepX(), j = k / SIZE + n * dir.getStepZ();
            if (!free(level, p.set(x0 + i, y, z0 + j)) || byWater(water, i, j)) {
                length = n;
                break;
            }
        }
        // (Shorter, if the far end hangs over a hollow.)
        while (length >= 3 && !firm(level, p.set(start.getX() + (length - 1) * dir.getStepX(), y - 1, start.getZ() + (length - 1) * dir.getStepZ()))) length--;
        if (length < 3) return false;
        int hanging = 0, left = 0, right = 0;
        Direction side = dir.getClockWise();
        for (int n = 0; n < length; n++) {
            int x = start.getX() + n * dir.getStepX(), z = start.getZ() + n * dir.getStepZ();
            if (!firm(level, p.set(x, y - 1, z))) {
                if (n == 0 || ++hanging > 1) return false;
            }
            if (!firm(level, p.set(x + side.getStepX(), y - 1, z + side.getStepZ()))) left++;
            if (!firm(level, p.set(x - side.getStepX(), y - 1, z - side.getStepZ()))) right++;
        }
        // On a slope along its side it would not stay.
        if (2 * Math.max(left, right) > length) return false;
        BlockState state = log.defaultBlockState().setValue(RotatedPillarBlock.AXIS, dir.getAxis());
        for (int n = 0; n < length; n++) {
            p.set(start.getX() + n * dir.getStepX(), y, start.getZ() + n * dir.getStepZ());
            BlockPos up = p.above();
            if (level.getBlockState(up).getBlock() instanceof DoublePlantBlock) level.setBlock(up, Blocks.AIR.defaultBlockState(), 2);
            level.setBlock(p, state, 2);
            if (moss && level.isEmptyBlock(up) && rnd.nextInt(4) == 0) level.setBlock(up, Blocks.MOSS_CARPET.defaultBlockState(), 2);
        }
        return true;
    }

    /** Whether water stands within two blocks of a place in the window around the chunk, or could, beyond its edge. */
    private static boolean byWater(int[] water, int i, int j) {
        if (i < 2 || j < 2 || i >= SIZE - 2 || j >= SIZE - 2) return true;
        for (int b = -2; b <= 2; b++) for (int a = -2; a <= 2; a++) if (water[(j + b) * SIZE + i + a] > 0) return true;
        return false;
    }

    /** Ground that carries a trunk: no plant, leaves or water. */
    private static boolean firm(WorldGenLevel level, BlockPos p) {
        BlockState s = level.getBlockState(p);
        return s.blocksMotion() && !s.is(BlockTags.LEAVES);
    }

    /** Air, or a plant that a stone or a trunk may lie on. */
    private static boolean free(WorldGenLevel level, BlockPos p) {
        BlockState s = level.getBlockState(p);
        return s.isAir() || s.canBeReplaced() && s.getFluidState().isEmpty();
    }

    /**
     * A boulder of one kind of stone on the bank: two or three lumps grown together, never a square slab or a cross.
     * (In the shallows it looked like a cube left there by mistake.)
     */
    private static void boulder(WorldGenLevel level, RandomSource rnd, int x, int z, int x0, int z0, int[] ground, int[] water,
                                Land land, BlockPos.MutableBlockPos pos) {
        int k = (z - z0) * SIZE + x - x0;
        if (water[k] > 0) return;
        Block stone = land == Land.WET || land == Land.FOREST && rnd.nextBoolean() ? Blocks.MOSSY_COBBLESTONE : rnd.nextInt(3) == 0 ? Blocks.ANDESITE : rnd.nextBoolean() ? Blocks.COBBLESTONE : Blocks.STONE;
        // The first lump is the largest and two blocks high at most; the others lean on it.
        double turn = rnd.nextDouble() * 2 * Math.PI;
        int lumps = 2 + rnd.nextInt(2);
        double[] cx = new double[lumps], cz = new double[lumps], r = new double[lumps];
        for (int n = 0; n < lumps; n++) {
            r[n] = n == 0 ? 1.05 + 0.5 * rnd.nextDouble() : 0.6 + 0.4 * rnd.nextDouble();
            double off = n == 0 ? 0.3 : r[0] + 0.1, way = turn + n * (1.7 + 1.4 * rnd.nextDouble());
            cx[n] = off * Math.cos(way);
            cz[n] = off * Math.sin(way);
        }
        for (int dy = 0; dy <= 1; dy++) {
            for (int dz = -2; dz <= 2; dz++) {
                for (int dx = -2; dx <= 2; dx++) {
                    boolean in = false;
                    for (int n = 0; n < lumps; n++) {
                        double a = dx - cx[n], b = dz - cz[n];
                        in |= a * a + b * b + 1.2 * dy * dy < r[n] * r[n];
                    }
                    if (!in || water[k + dz * SIZE + dx] > 0) continue;
                    pos.set(x + dx, ground[k] + dy, z + dz);
                    // It takes the place of plants, not of what others have built, and stands on the ground.
                    if (!free(level, pos) || dy == 0 && !firm(level, pos.move(Direction.DOWN))) continue;
                    if (dy == 1 && !level.getBlockState(pos.move(Direction.DOWN)).is(stone)) continue;
                    pos.set(x + dx, ground[k] + dy, z + dz);
                    level.setBlock(pos, stone.defaultBlockState(), 2);
                }
            }
        }
    }

    /** The bed of a river that dried up: dead bushes in its bare earth, a green one here and there. */
    private static boolean dryBed(WorldGenLevel level, RandomSource rnd, int x0, int z0, int[] ground, BlockPos.MutableBlockPos pos) {
        boolean any = false;
        for (int j = REACH; j < SIZE - REACH; j++) {
            for (int i = REACH; i < SIZE - REACH; i++) {
                int x = x0 + i, z = z0 + j, g = ground[j * SIZE + i];
                BlockState soil = level.getBlockState(pos.set(x, g - 1, z));
                if (!soil.is(Blocks.COARSE_DIRT) || rnd.nextInt(100) >= 14 || Surface.blob(0x6B1AL, x / 9.0, z / 9.0) < 0.4) continue;
                pos.set(x, g, z);
                if (!level.isEmptyBlock(pos)) continue;
                if (rnd.nextInt(6) == 0) bush(level, rnd, pos, Blocks.ACACIA_LEAVES);
                else level.setBlock(pos, Blocks.DEAD_BUSH.defaultBlockState(), 2);
                any = true;
            }
        }
        return any;
    }
}
