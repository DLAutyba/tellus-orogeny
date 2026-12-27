package dev.tellus.feature;

import dev.tellus.engine.Hash;
import dev.tellus.engine.TreeShapes;
import dev.tellus.engine.TreeShapes.Kind;
import dev.tellus.world.ShoreRoom;
import dev.tellus.world.TellusChunkGenerator;
import java.util.List;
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
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;

/**
 * Trees that stand where the game has none: crooked pines on rock, willows a few steps from the water, single old oaks
 * on open grass, dead trees in the dry steppe. The oaks and the dead trees are landmarks: far apart, over wide stretches
 * none at all. One chunk at a time.
 */
public final class OwnTreesFeature extends Feature<NoneFeatureConfiguration> {
    private static final int TRIES = 9;
    private static final ResourceLocation STEPPE = own("steppe"), MEADOW_STEPPE = own("meadow_steppe"), SEMI_DESERT = own("semi_desert"),
            ALPINE_MEADOW = own("alpine_meadow"), MONTANE = own("montane_forest");
    /** Shares of young, half-grown, grown and old trees on rock. */
    private static final double[] ROCK = {0.2, 0.3, 0.35, 0.15}, WATER = {0.12, 0.25, 0.4, 0.23}, DRY = {0.1, 0.3, 0.4, 0.2};

    public OwnTreesFeature() {
        super(NoneFeatureConfiguration.CODEC);
    }

    private static ResourceLocation own(String name) {
        return ResourceLocation.fromNamespaceAndPath("tellus_orogeny", name);
    }

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> ctx) {
        if (!(ctx.chunkGenerator() instanceof TellusChunkGenerator)) return false;
        WorldGenLevel level = ctx.level();
        RandomSource rnd = ctx.random();
        long seed = level.getSeed();
        int x0 = ctx.origin().getX() & ~15, z0 = ctx.origin().getZ() & ~15;
        boolean any = landmarks(level, rnd, seed, x0, z0, Kind.OLD_OAK, 96, 0.5, 0.9, 4)
                | landmarks(level, rnd, seed, x0, z0, Kind.DEAD, 150, 0.42, 0.85, 1);
        for (int k = 0; k < TRIES; k++) {
            int x = x0 + rnd.nextInt(16), z = z0 + rnd.nextInt(16);
            double chance = rnd.nextDouble();
            if (chance > 0.5) continue;
            BlockPos pos = free(level, x, z);
            if (pos == null) continue;
            Holder<Biome> b = level.getBiome(pos);
            BlockState ground = level.getBlockState(pos.below());
            boolean soil = ground.is(BlockTags.DIRT), rock = ground.is(BlockTags.BASE_STONE_OVERWORLD) || ground.is(Blocks.GRAVEL);
            boolean taiga = b.is(BiomeTags.IS_TAIGA) || b.is(MONTANE), leafy = b.is(BiomeTags.IS_FOREST) && !taiga;
            if (rock) {
                if (chance < 0.12 && (taiga || leafy || b.is(ALPINE_MEADOW) || b.is(BiomeTags.IS_HILL)) && !b.is(Biomes.SNOWY_TAIGA) && steep(level, x, z) <= 4) {
                    boolean stands = AgedTreeFeature.grow(level, rnd, pos, Kind.CROOKED_PINE, Math.max(TreeShapes.HALF, AgedTreeFeature.age(seed, rnd, x, z, ROCK)), List.of());
                    if (stands) pocket(level, rnd, pos, taiga);
                    any |= stands;
                }
            } else if (soil && (leafy || meadow(b)) && ShoreRoom.dry(level, x, z) && nearWater(level, x, z)
                    // (Willows line some stretches of a bank and leave others open.)
                    && AgedTreeFeature.soft(seed ^ 0x3111L, x / 45.0, z / 45.0) > 0.42) {
                any |= AgedTreeFeature.grow(level, rnd, pos, Kind.WILLOW, AgedTreeFeature.age(seed, rnd, x, z, WATER), List.of());
            }
        }
        return any | undergrowth(level, rnd, seed, x0, z0);
    }

    private static boolean open(BlockState s) {
        return s.canBeReplaced() || s.is(BlockTags.LOGS) || s.is(BlockTags.LEAVES);
    }

    /** A pocket of soil in the rock, where a tree found hold: with a little grass around its foot. (On the bare stone it stood as if put down there.) */
    private static void pocket(WorldGenLevel level, RandomSource rnd, BlockPos foot, boolean taiga) {
        for (int i = -2; i <= 2; i++) for (int j = -2; j <= 2; j++) {
            if (i * i + j * j > 1 + rnd.nextInt(5)) continue;
            // (Looked for from the foot, not from the height map: that one shows the crown over it, and the tree stood on bare stone.)
            int x = foot.getX() + i, z = foot.getZ() + j, y = foot.getY() + 1;
            while (y > foot.getY() - 2 && open(level.getBlockState(new BlockPos(x, y - 1, z)))) y--;
            BlockPos top = new BlockPos(x, y - 1, z);
            if (!open(level.getBlockState(top.above())) || !level.getBlockState(top).is(BlockTags.BASE_STONE_OVERWORLD) && !level.getBlockState(top).is(Blocks.GRAVEL)) continue;
            int roll = rnd.nextInt(10);
            boolean green = level.getBlockState(top.above()).isAir() && roll > 2;
            level.setBlock(top, (green ? taiga && roll < 6 ? Blocks.PODZOL : Blocks.GRASS_BLOCK : roll < 2 ? Blocks.ROOTED_DIRT : Blocks.COARSE_DIRT).defaultBlockState(), 2);
            if (green && roll > 5) level.setBlock(top.above(), (taiga ? Blocks.FERN : Blocks.SHORT_GRASS).defaultBlockState(), 2);
        }
    }

    /**
     * What grows under the trees: grass, ferns and flowers in patches that run into each other, with a few bushes. Denser than the game
     * makes it: the floor of a wood was a lawn.
     */
    private static boolean undergrowth(WorldGenLevel level, RandomSource rnd, long seed, int x0, int z0) {
        boolean any = false;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int k = 0; k < 190; k++) {
            int x = x0 + rnd.nextInt(16), z = z0 + rnd.nextInt(16);
            double patch = 0.6 * AgedTreeFeature.soft(seed ^ 0x9A55L, x / 14.0, z / 14.0) + 0.4 * AgedTreeFeature.soft(seed ^ 0x9A56L, x / 4.5, z / 4.5);
            if (rnd.nextDouble() > (patch > 0.38 ? 0.8 : 0.2)) continue;
            pos.set(x, level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z), z);
            Holder<Biome> b = level.getBiome(pos);
            if (!WoodEdge.wood(b) || !level.isEmptyBlock(pos)) {
                if (k == 12 && !any) return false;
                continue;
            }
            if (!level.getBlockState(pos.below()).is(BlockTags.DIRT)) continue;
            // (Here and there a trunk lies in the wood where it fell.)
            if (k == 20 && rnd.nextInt(4) == 0) {
                any |= fallen(level, rnd, pos.immutable(), b);
                continue;
            }
            // (Bushes in a few places only, two or three together.)
            if (k < 16 && patch > 0.6 && rnd.nextInt(3) == 0) {
                any |= EdgeTreesFeature.bushes(level, rnd, pos.immutable(), EdgeTreesFeature.bushLeaf(EdgeTreesFeature.kind(b, rnd)));
                continue;
            }
            BlockState plant = small(b, rnd.nextInt(100), AgedTreeFeature.soft(seed ^ 0x9A57L, x / 23.0, z / 23.0));
            if (!plant.canSurvive(level, pos)) continue;
            if (plant.getBlock() instanceof DoublePlantBlock) {
                if (level.isEmptyBlock(pos.above())) DoublePlantBlock.placeAt(level, plant, pos.immutable(), 2);
            } else level.setBlock(pos, plant, 2);
            any = true;
        }
        return any;
    }

    /** A fallen trunk of three to six blocks, flat on the ground along its whole length, with moss and a mushroom on it. */
    private static boolean fallen(WorldGenLevel level, RandomSource rnd, BlockPos start, Holder<Biome> b) {
        Direction dir = Direction.Plane.HORIZONTAL.getRandomDirection(rnd);
        int length = 0, most = 3 + rnd.nextInt(4);
        for (BlockPos p = start; length < most && level.getBlockState(p).canBeReplaced() && level.getFluidState(p).isEmpty() && level.getBlockState(p.below()).is(BlockTags.DIRT); p = p.relative(dir)) length++;
        if (length < 3) return false;
        Block log = switch (EdgeTreesFeature.kind(b, rnd)) {
            case SPRUCE, PINE -> Blocks.SPRUCE_LOG;
            case BIRCH -> Blocks.BIRCH_LOG;
            case DARK_OAK -> Blocks.DARK_OAK_LOG;
            case JUNGLE -> Blocks.JUNGLE_LOG;
            default -> Blocks.OAK_LOG;
        };
        for (int n = 0; n < length; n++) {
            BlockPos p = start.relative(dir, n);
            if (level.getBlockState(p.above()).getBlock() instanceof DoublePlantBlock) level.setBlock(p.above(), Blocks.AIR.defaultBlockState(), 2);
            level.setBlock(p, log.defaultBlockState().setValue(net.minecraft.world.level.block.RotatedPillarBlock.AXIS, dir.getAxis()), 2);
            int roll = rnd.nextInt(8);
            if (roll < 3 && level.isEmptyBlock(p.above())) level.setBlock(p.above(), (roll < 2 ? Blocks.MOSS_CARPET : Blocks.BROWN_MUSHROOM).defaultBlockState(), 2);
        }
        return true;
    }

    /** One plant of a wood's floor; kind: 0..1, slow, so that ferns, tall grass and flowers have places of their own. */
    private static BlockState small(Holder<Biome> b, int roll, double kind) {
        Block p;
        if (b.is(BiomeTags.IS_TAIGA) || b.is(MONTANE)) p = roll < 34 ? Blocks.FERN : roll < 34 + 26 * kind ? Blocks.LARGE_FERN : roll < 66 ? Blocks.SHORT_GRASS : roll < 69 ? Blocks.MOSS_CARPET : roll < 78 ? Blocks.BROWN_MUSHROOM : Blocks.FERN;
        else if (b.is(BiomeTags.IS_JUNGLE)) p = roll < 30 ? Blocks.LARGE_FERN : roll < 60 ? Blocks.FERN : roll < 75 ? Blocks.TALL_GRASS : Blocks.SHORT_GRASS;
        else if (b.is(Biomes.DARK_FOREST)) p = roll < 30 ? Blocks.FERN : roll < 42 ? Blocks.LARGE_FERN : roll < 50 ? Blocks.MOSS_CARPET : roll < 54 ? Blocks.RED_MUSHROOM : roll < 58 ? Blocks.BROWN_MUSHROOM : Blocks.SHORT_GRASS;
        else if (kind > 0.66 && roll < 22) p = roll < 9 ? Blocks.LILY_OF_THE_VALLEY : roll < 15 ? Blocks.OXEYE_DAISY : Blocks.AZURE_BLUET;
        else p = kind < 0.42 && roll < 45 ? roll < 28 ? Blocks.FERN : Blocks.LARGE_FERN : roll < 60 ? Blocks.TALL_GRASS : Blocks.SHORT_GRASS;
        return p.defaultBlockState();
    }

    /**
     * Rare single trees: at most one place in every square of the given size, and only where a slow noise allows them.
     * One place in so many is a group of two or three, of different ages.
     */
    private static boolean landmarks(WorldGenLevel level, RandomSource rnd, long seed, int x0, int z0, Kind kind, int size, double from, double share, int groups) {
        boolean any = false;
        long salt = Hash.derive(seed, kind.ordinal() + 0x0A4L);
        int ci = Math.floorDiv(x0 + 8, size), cj = Math.floorDiv(z0 + 8, size);
        for (int i = ci - 1; i <= ci + 1; i++) for (int j = cj - 1; j <= cj + 1; j++) {
            long h = Hash.cell(salt, i, j);
            // (A margin in every square keeps two neighbours apart.)
            int x = i * size + 14 + (int) ((size - 28) * Hash.unit(Hash.mix(h + 1))), z = j * size + 14 + (int) ((size - 28) * Hash.unit(Hash.mix(h + 2)));
            if (Math.abs(x - x0 - 8) > 40 || Math.abs(z - z0 - 8) > 40 || Hash.unit(Hash.mix(h + 3)) > share) continue;
            if (AgedTreeFeature.soft(salt ^ 0x51L, x / 400.0, z / 400.0) < from) continue;
            int more = Hash.unit(Hash.mix(h + 4)) < 1.0 / groups ? 2 + (int) (2 * Hash.unit(Hash.mix(h + 5))) : 1;
            for (int k = 0; k < more; k++) {
                double way = 2 * Math.PI * Hash.unit(Hash.mix(h + 10 + k)), far = k == 0 ? 0 : 10 + 9 * Hash.unit(Hash.mix(h + 20 + k));
                int px = x + (int) (far * Math.cos(way)), pz = z + (int) (far * Math.sin(way));
                if (px >> 4 != x0 >> 4 || pz >> 4 != z0 >> 4) continue;
                BlockPos pos = free(level, px, pz);
                if (pos == null || !level.getBlockState(pos.below()).is(BlockTags.DIRT) && kind != Kind.DEAD || steep(level, px, pz) > 3 || !ShoreRoom.dry(level, px, pz)) continue;
                Holder<Biome> b = level.getBiome(pos);
                if (kind == Kind.OLD_OAK ? !meadow(b) : !(b.is(STEPPE) || b.is(SEMI_DESERT) || b.is(BiomeTags.IS_SAVANNA))) continue;
                int age = kind == Kind.DEAD ? AgedTreeFeature.age(seed, rnd, px, pz, DRY)
                        : k == 0 ? Hash.unit(Hash.mix(h + 6)) < 0.55 ? TreeShapes.OLD : TreeShapes.GROWN : (int) (3 * Hash.unit(Hash.mix(h + 30 + k)));
                any |= AgedTreeFeature.grow(level, rnd, pos, kind, age, List.of());
            }
        }
        return any;
    }

    private static boolean meadow(Holder<Biome> b) {
        return b.is(Biomes.PLAINS) || b.is(Biomes.SUNFLOWER_PLAINS) || b.is(Biomes.MEADOW) || b.is(MEADOW_STEPPE);
    }

    /** The first free block over dry ground, or null. */
    private static BlockPos free(WorldGenLevel level, int x, int z) {
        int y = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z);
        if (level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) > y) return null;
        BlockPos pos = new BlockPos(x, y, z);
        return level.getBlockState(pos).canBeReplaced() ? pos : null;
    }

    /** The greatest step of the ground from a column to three blocks beside it. */
    private static int steep(WorldGenLevel level, int x, int z) {
        int y = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z), most = 0;
        for (Direction d : Direction.Plane.HORIZONTAL)
            most = Math.max(most, Math.abs(level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x + 3 * d.getStepX(), z + 3 * d.getStepZ()) - y));
        return most;
    }

    /** Whether fresh water stands four to seven blocks away, not far below. */
    private static boolean nearWater(WorldGenLevel level, int x, int z) {
        int y = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z);
        for (int d = 4; d <= 7; d++) for (Direction q : Direction.Plane.HORIZONTAL) {
            int px = x + d * q.getStepX(), pz = z + d * q.getStepZ(), top = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, px, pz);
            if (top > level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, px, pz) && y - top <= 3) return true;
        }
        return false;
    }
}
