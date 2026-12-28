package dev.tellus.feature;

import dev.tellus.engine.Surface;
import dev.tellus.world.TellusChunkGenerator;
import dev.tellus.engine.TreeShapes;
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

    /** What a stretch of the bank is like, for some fifty blocks: the next one is another. */
    private enum Stretch { TURF, REEDS, BUSHES, FLOWERS, MIXED, STONES }

    private static Stretch stretch(int x, int z) {
        double u = 0.65 * Surface.blob(0x6B1CL, x / 62.0, z / 62.0) + 0.35 * Surface.blob(0x6B1DL, x / 25.0, z / 25.0);
        return u < 0.36 ? Stretch.TURF : u < 0.445 ? Stretch.REEDS : u < 0.515 ? Stretch.BUSHES : u < 0.575 ? Stretch.FLOWERS : u < 0.65 ? Stretch.MIXED : Stretch.STONES;
    }

    private enum Land {
        // How much of the bank is bare, and how dense plants stand elsewhere; trunks, boulders per chunk of bank.
        MEADOW(0.55, 0.6, 0.07, 0.05), FOREST(0.42, 0.6, 0.27, 0.07), TAIGA(0.45, 0.55, 0.28, 0.14), WET(0.32, 0.7, 0.28, 0.04),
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
        // (The kind of country first: at sea each column was looked through from the bottom up to the surface, for nothing.)
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int mid = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x0 + SIZE / 2, z0 + SIZE / 2);
        Holder<Biome> biome = level.getBiome(pos.set(x0 + SIZE / 2, mid, z0 + SIZE / 2));
        if (biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_BEACH)) return false;
        if (biome.is(BiomeTags.IS_RIVER)) biome = countryOf(level, pos, biome);
        Land land = landOf(biome);
        if (land == null) return false;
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
        if (!any) return land == Land.DESERT && dryBed(level, rnd, x0, z0, ground, pos);

        Block leaves = leavesOf(biome), log = logOf(biome);
        // Around lakes, in places, the bank is overgrown thickly, and water lilies lie before it.
        boolean lake = land != Land.DESERT && land != Land.COLD && atLake(ctx, water, x0, z0);
        if (lake) lilies(level, rnd, x0, z0, ground, water, pos);
        int[] bank = new int[256], back = new int[256];
        int[] moss = new int[256];
        int banks = 0, backs = 0, wet = 0;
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
                if (d < 2.5 && level.getBlockState(pos.set(x0 + i, g - 1, z0 + j)).is(Blocks.MOSS_BLOCK)) moss[wet++] = k;
                else if (d >= 3) back[backs++] = k;
                int x = x0 + i, z = z0 + j;
                if (lake && thicket(x, z)) {
                    if (rnd.nextDouble() < 0.9 - 0.1 * d) overgrow(level, rnd, pos.set(x, g, z), leaves, over == 0 && near < 1.5, d);
                    continue;
                }
                double group = 0.62 * Surface.blob(0x6B17L, x / 11.0, z / 11.0) + 0.38 * Surface.blob(0x6B18L, x / 4.0, z / 4.0);
                boolean close = d < 2.3 && land != Land.DESERT;
                Stretch s = stretch(x, z);
                double bare = s == Stretch.TURF ? 0.14 : s == Stretch.STONES ? 0.08 : s == Stretch.MIXED ? 0 : -0.12;
                if (group < land.bare + bare - (close ? 0.08 : 0) || rnd.nextDouble() > Math.min(0.9, land.dense + (close ? 0.2 : 0)) * (1 - (d - 1) / (land == Land.DESERT ? 1.5 : REACH + 0.5))) continue;
                plant(level, rnd, pos.set(x, g, z), land, leaves, over == 0 && near < 1.5, s);
            }
        }
        if (banks < 6) return true;
        if (backs > 0 && rnd.nextDouble() < land.trunks) {
            // (Most places do not suit: a slope, a tree, the water too near.)
            boolean mossy = land != Land.SAVANNA && land != Land.DESERT;
            for (int n = 0; n < 6 && !trunk(level, rnd, x0, z0, back[rnd.nextInt(backs)], ground, water, log, mossy); n++) { }
        }
        // (Stones lie by most springs, where the ground is mossy: without them the water just stopped in the grass.)
        if (wet > 2 && rnd.nextDouble() < 0.7) {
            int k = moss[rnd.nextInt(wet)];
            for (int n = 0; n < 8 && wetBeside(water, k); n++) k = moss[rnd.nextInt(wet)];
            boulder(level, rnd, x0 + k % SIZE, z0 + k / SIZE, x0, z0, ground, water, land, true, pos);
        }
        // Boulders: a few together on the bank; more in the mountains.
        double chance = land.boulders + (land.boulders > 0 && ground[bank[0]] > 130 ? 0.25 : 0);
        if (land.boulders > 0) chance = stretch(x0 + bank[banks / 2] % SIZE, z0 + bank[banks / 2] / SIZE) == Stretch.STONES ? 1.6 * chance + 0.05 : 0.7 * chance;
        for (int n = 0; n < 3 && rnd.nextDouble() < chance; n++) {
            int k = bank[rnd.nextInt(banks)];
            boulder(level, rnd, x0 + k % SIZE + rnd.nextInt(3) - 1, z0 + k / SIZE + rnd.nextInt(3) - 1, x0, z0, ground, water, land, false, pos);
            chance = 0.5;
        }
        return true;
    }

    /** Whether the water of this piece of land is a lake: asked at one place of it, the nearest to the middle. */
    private static boolean atLake(FeaturePlaceContext<NoneFeatureConfiguration> ctx, int[] water, int x0, int z0) {
        int best = -1;
        double near = 1e9;
        for (int k = 0; k < water.length; k++) {
            double a = k % SIZE - SIZE / 2.0, b = k / SIZE - SIZE / 2.0;
            if (water[k] > 0 && a * a + b * b < near) {
                near = a * a + b * b;
                best = k;
            }
        }
        return best >= 0 && ((TellusChunkGenerator) ctx.chunkGenerator()).lake(ctx.level(), x0 + best % SIZE, z0 + best / SIZE);
    }

    /** Stretches of a lake shore that are overgrown. */
    private static boolean thicket(int x, int z) {
        return 0.75 * Surface.blob(0x1A4EL, x / 27.0, z / 27.0) + 0.25 * Surface.blob(0x1A4FL, x / 7.0, z / 7.0) > 0.6;
    }

    private static void lilies(WorldGenLevel level, RandomSource rnd, int x0, int z0, int[] ground, int[] water, BlockPos.MutableBlockPos pos) {
        for (int j = REACH; j < SIZE - REACH; j++) {
            for (int i = REACH; i < SIZE - REACH; i++) {
                int k = j * SIZE + i, x = x0 + i, z = z0 + j;
                if (water[k] == 0 || water[k] - ground[k] > 2 || !thicket(x, z) || Surface.blob(0x1A50L, x / 3.5, z / 3.5) < 0.5 || rnd.nextInt(5) > 1) continue;
                pos.set(x, water[k], z);
                if (level.isEmptyBlock(pos) && Blocks.LILY_PAD.defaultBlockState().canSurvive(level, pos)) level.setBlock(pos, Blocks.LILY_PAD.defaultBlockState(), 2);
            }
        }
    }

    /** One place of a thicket: reeds at the water, behind them tall grass, big ferns, bushes and here and there a young willow. */
    private static void overgrow(WorldGenLevel level, RandomSource rnd, BlockPos.MutableBlockPos pos, Block leaves, boolean edge, double d) {
        if (!level.isEmptyBlock(pos) || !level.getBlockState(pos.below()).is(BlockTags.DIRT)) return;
        BlockState reed = Blocks.SUGAR_CANE.defaultBlockState();
        if (edge && rnd.nextInt(5) < 3 && reed.canSurvive(level, pos)) {
            for (int n = 2 + rnd.nextInt(2); n > 0 && level.isEmptyBlock(pos); n--, pos.move(Direction.UP)) level.setBlock(pos, reed, 2);
            return;
        }
        if (d >= 2.5 && rnd.nextInt(45) == 0 && AgedTreeFeature.grow(level, rnd, pos.immutable(), TreeShapes.Kind.WILLOW, 0, java.util.List.of())) return;
        int roll = rnd.nextInt(100);
        if (roll < 16) {
            bush(level, rnd, pos, leaves);
            return;
        }
        BlockState plant = (roll < 55 ? Blocks.TALL_GRASS : roll < 74 ? Blocks.LARGE_FERN : roll < 84 ? Blocks.FERN : Blocks.SHORT_GRASS).defaultBlockState();
        if (!plant.canSurvive(level, pos)) return;
        if (plant.getBlock() instanceof DoublePlantBlock) {
            if (level.isEmptyBlock(pos.above())) DoublePlantBlock.placeAt(level, plant, pos.immutable(), 2);
        } else {
            level.setBlock(pos, plant, 2);
        }
    }

    /** Top of still water standing on the ground at g, as its first free block; 0 for a fall. */
    private static int waterOver(WorldGenLevel level, int x, int g, int z) {
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos(x, g, z);
        while (level.getFluidState(p).isSource()) p.move(Direction.UP);
        // (A brook that glides down a slope is running water at its top. Not taken for water it had no plants beside it.)
        net.minecraft.world.level.material.FluidState last = level.getFluidState(p);
        if (!last.isEmpty() && !last.getValue(net.minecraft.world.level.material.FlowingFluid.FALLING)) p.move(Direction.UP);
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

    /** The bark of a log on all sides: no sawn end shows. */
    static BlockState barkOf(Block log) {
        return (log == Blocks.SPRUCE_LOG ? Blocks.SPRUCE_WOOD : log == Blocks.ACACIA_LOG ? Blocks.ACACIA_WOOD : log == Blocks.JUNGLE_LOG ? Blocks.JUNGLE_WOOD
                : log == Blocks.BIRCH_LOG ? Blocks.BIRCH_WOOD : log == Blocks.DARK_OAK_LOG ? Blocks.DARK_OAK_WOOD : log == Blocks.MANGROVE_LOG ? Blocks.MANGROVE_WOOD
                : log == Blocks.CHERRY_LOG ? Blocks.CHERRY_WOOD : Blocks.OAK_WOOD).defaultBlockState();
    }

    static Block logOf(Holder<Biome> b) {
        return b.is(BiomeTags.IS_TAIGA) || b.is(BiomeTags.IS_MOUNTAIN) ? Blocks.SPRUCE_LOG : b.is(BiomeTags.IS_SAVANNA) || b.is(Biomes.DESERT) ? Blocks.ACACIA_LOG
                : b.is(BiomeTags.IS_JUNGLE) ? Blocks.JUNGLE_LOG : b.is(Biomes.BIRCH_FOREST) || b.is(Biomes.OLD_GROWTH_BIRCH_FOREST) ? Blocks.BIRCH_LOG
                : b.is(Biomes.DARK_FOREST) ? Blocks.DARK_OAK_LOG : b.is(Biomes.MANGROVE_SWAMP) ? Blocks.MANGROVE_LOG
                : b.is(Biomes.CHERRY_GROVE) ? Blocks.CHERRY_LOG : Blocks.OAK_LOG;
    }

    private static BlockState flower(Land land, int roll) {
        return switch (land) {
            case WET -> Blocks.BLUE_ORCHID.defaultBlockState();
            case TAIGA -> (roll < 80 ? Blocks.LILY_OF_THE_VALLEY : Blocks.OXEYE_DAISY).defaultBlockState();
            case SAVANNA -> Blocks.DANDELION.defaultBlockState();
            default -> (roll < 65 ? Blocks.CORNFLOWER : roll < 77 ? Blocks.OXEYE_DAISY : roll < 88 ? Blocks.AZURE_BLUET : Blocks.POPPY).defaultBlockState();
        };
    }

    private static void plant(WorldGenLevel level, RandomSource rnd, BlockPos.MutableBlockPos pos, Land land, Block leaves, boolean edge, Stretch s) {
        if (!level.isEmptyBlock(pos)) return;
        int x = pos.getX(), y = pos.getY(), z = pos.getZ();
        // Reeds stand in a few stretches of their own, only level with the water.
        if (edge && (s == Stretch.REEDS ? land != Land.COLD && Surface.blob(0x6B19L, x / 9.0, z / 9.0) > 0.45 : land != Land.COLD && Surface.blob(0x6B19L, x / 19.0, z / 19.0) > 0.82) && rnd.nextInt(2) == 0) {
            BlockState reed = Blocks.SUGAR_CANE.defaultBlockState();
            if (reed.canSurvive(level, pos)) {
                for (int n = 1 + rnd.nextInt(3); n > 0 && level.isEmptyBlock(pos); n--, pos.move(Direction.UP)) level.setBlock(pos, reed, 2);
                return;
            }
        }
        int roll = rnd.nextInt(100);
        int bushes = switch (land) {
            case MEADOW, COLD -> 2;
            case FOREST, TAIGA -> 5;
            case WET -> 6;
            case SAVANNA -> 6;
            case DESERT -> 8;
        };
        if (s == Stretch.BUSHES && land != Land.COLD) bushes = 3 * bushes + 4;
        // (Not on the gravel and sand of a bar: there a bush was nothing but a cube of leaves.)
        if (roll < bushes && (level.getBlockState(pos.below()).is(BlockTags.DIRT) || land == Land.DESERT && !edge)) {
            bush(level, rnd, pos, leaves);
            return;
        }
        BlockState small = s == Stretch.FLOWERS && land != Land.DESERT && land != Land.COLD && roll >= 55 ? flower(land, roll) : switch (land) {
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

    /** A low bush, one to five blocks wide and never square. (Never over the water: it grew right across a narrow brook.) */
    static void bush(WorldGenLevel level, RandomSource rnd, BlockPos at, Block leaves) {
        BlockPos root = at.immutable();
        if (!level.getBlockState(root.below()).isSolid()) return;
        BlockState state = leaves.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true);
        level.setBlock(root, state, 2);
        for (Direction d : Direction.Plane.HORIZONTAL) {
            BlockPos p = root.relative(d);
            if (rnd.nextInt(5) < 3 && level.isEmptyBlock(p) && level.getBlockState(p.below()).isSolid()) {
                level.setBlock(p, state, 2);
                BlockPos corner = p.relative(d.getClockWise());
                if (rnd.nextInt(4) == 0 && level.isEmptyBlock(corner) && level.getBlockState(corner.below()).isSolid()) level.setBlock(corner, state, 2);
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
            if (!free(level, p.set(x0 + i, y, z0 + j)) || byWater(water, i, j) || !level.getBlockState(p.below()).isAir() && !level.getBlockState(p.below()).is(BlockTags.DIRT)) { // (nor on a bar)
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

    /** Whether water stands within three blocks of a place in the window around the chunk, or could, beyond its edge. */
    private static boolean byWater(int[] water, int i, int j) {
        if (i < 3 || j < 3 || i >= SIZE - 3 || j >= SIZE - 3) return true;
        for (int b = -3; b <= 3; b++) for (int a = -3; a <= 3; a++) if (water[(j + b) * SIZE + i + a] > 0) return true;
        return false;
    }

    /** Ground that carries a trunk: no plant, leaves or water. */
    static boolean firm(WorldGenLevel level, BlockPos p) {
        BlockState s = level.getBlockState(p);
        return s.blocksMotion() && !s.is(BlockTags.LEAVES);
    }

    /** Earth that a stone can sink into. */
    static boolean soil(WorldGenLevel level, BlockPos p) {
        BlockState s = level.getBlockState(p);
        return s.is(BlockTags.DIRT) || s.is(Blocks.MOSS_BLOCK);
    }

    /** Air, or a plant that a stone or a trunk may lie on. */
    static boolean free(WorldGenLevel level, BlockPos p) {
        BlockState s = level.getBlockState(p);
        return s.isAir() || s.canBeReplaced() && s.getFluidState().isEmpty();
    }

    private static boolean wetBeside(int[] water, int k) {
        for (int dz = -SIZE; dz <= SIZE; dz += SIZE) {
            for (int dx = -1; dx <= 1; dx++) {
                if (water[k + dz + dx] > 0) return true;
            }
        }
        return false;
    }

    /**
     * A boulder of one kind of stone on the bank: two or three lumps grown together, never a square slab or a cross.
     * (In the shallows it looked like a cube left there by mistake.)
     */
    private static void boulder(WorldGenLevel level, RandomSource rnd, int x, int z, int x0, int z0, int[] ground, int[] water,
                                Land land, boolean spring, BlockPos.MutableBlockPos pos) {
        int k = (z - z0) * SIZE + x - x0;
        if (water[k] > 0) return;
        // (Never right in the first water of a brook: a stone stood in its neck.)
        if (spring && wetBeside(water, k)) return;
        Block stone = spring || land == Land.WET || land == Land.FOREST && rnd.nextBoolean() ? Blocks.MOSSY_COBBLESTONE : rnd.nextInt(3) == 0 ? Blocks.ANDESITE : rnd.nextBoolean() ? Blocks.COBBLESTONE : Blocks.STONE;
        // (In soft ground it lies a block deep. On top of the turf it looked like cubes put down there.)
        boolean sunk = soil(level, pos.set(x, ground[k] - 1, z));
        int low = ground[k] - (sunk ? 1 : 0), over = 0;
        // (It lies where the bank goes up behind it. On level turf it stays flush with the grass, as stones that look out of it, and on a smooth bar there is none: there it was a heap.)
        boolean rising = false;
        // (By two blocks at least: the low terraces of a meadow were no bank, and there the stones stood in stairs.)
        for (int at = 0; at < 49; at++) rising |= ground[k + (at / 7 - 3) * SIZE + at % 7 - 3] > ground[k] + 1;
        if (!rising && !sunk) return;
        // (Flush with the grass smooth stone looked like laid plates.)
        if (!rising && stone == Blocks.STONE) stone = land == Land.COLD ? Blocks.COBBLESTONE : Blocks.MOSSY_COBBLESTONE;
        // The first lump is the largest and two blocks high at most; the others lean on it.
        double turn = rnd.nextDouble() * 2 * Math.PI;
        int lumps = 2 + rnd.nextInt(2);
        double[] cx = new double[lumps], cz = new double[lumps], r = new double[lumps];
        for (int n = 0; n < lumps; n++) {
            r[n] = n == 0 ? (sunk ? 1.4 : 1.05) + 0.5 * rnd.nextDouble() : 0.6 + 0.4 * rnd.nextDouble();
            double off = n == 0 ? 0.3 : r[0] + 0.1, way = turn + n * (1.7 + 1.4 * rnd.nextDouble());
            cx[n] = off * Math.cos(way);
            cz[n] = off * Math.sin(way);
        }
        // (On a slope only a post or two of it found room, and stood there alone: then there is none. And a block on top only where two more lean on it.)
        boolean[] base = new boolean[49];
        BlockPos[] top = new BlockPos[25];
        for (int dy = 0; dy <= 1; dy++) {
            int fit = 0;
            for (int dz = -2; dz <= 2; dz++) {
                for (int dx = -2; dx <= 2; dx++) {
                    int at = (dz + 3) * 7 + dx + 3;
                    boolean in = false;
                    for (int n = 0; n < lumps; n++) {
                        double a = dx - cx[n], b = dz - cz[n];
                        in |= a * a + b * b + 1.2 * dy * dy < r[n] * r[n];
                    }
                    if (!in || water[k + dz * SIZE + dx] > 0 || spring && Math.abs(dx) + Math.abs(dz) > 2) continue;
                    pos.set(x + dx, low + dy, z + dz);
                    // It takes the place of plants, not of what others have built, and stands on the ground.
                    if (!free(level, pos) && !(sunk && soil(level, pos)) || dy == 0 && !firm(level, pos.move(Direction.DOWN))) continue;
                    if (dy == 0) {
                        base[at] = true;
                        fit++;
                    } else if (base[at] && (base[at - 1] ? 1 : 0) + (base[at + 1] ? 1 : 0) + (base[at - 7] ? 1 : 0) + (base[at + 7] ? 1 : 0) >= 2) {
                        top[over++] = pos.set(x + dx, low + 1, z + dz).immutable();
                    }
                }
            }
            if (dy == 1) {
                // (Never a cube by itself.)
                for (int n = 0; over > 2 && rising && n < over; n++) level.setBlock(top[n], stone.defaultBlockState(), 2);
                return;
            }
            if (fit < 4) return;
            for (int at = 0; at < 49; at++) {
                if (!base[at]) continue;
                // (Grown over in part, or it was a pad of paving stones.)
                int grown = rising ? 9 : rnd.nextInt(10);
                if (grown < 3) continue;
                level.setBlock(pos.set(x + at % 7 - 3, low, z + at / 7 - 3), grown < 5 && spring ? Blocks.MOSS_BLOCK.defaultBlockState() : stone.defaultBlockState(), 2);
                // (No flower stands on bare stone.)
                for (int up = 1; up <= 2; up++) if (free(level, pos.setY(low + up)) && !level.getBlockState(pos).isAir()) level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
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
