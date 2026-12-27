package dev.tellus.feature;

import dev.tellus.Tellus;
import dev.tellus.block.BranchBlock;
import dev.tellus.block.Branches;
import dev.tellus.engine.Hash;
import dev.tellus.engine.TreeShapes;
import dev.tellus.engine.TreeShapes.Kind;
import dev.tellus.world.TellusBiomeSource;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.WeightedPlacedFeature;
import net.minecraft.world.level.levelgen.feature.configurations.RandomFeatureConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.SimpleRandomFeatureConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
import net.minecraft.world.level.levelgen.feature.foliageplacers.BushFoliagePlacer;
import net.minecraft.world.level.levelgen.feature.treedecorators.TreeDecorator;
import net.minecraft.world.level.levelgen.feature.trunkplacers.DarkOakTrunkPlacer;
import net.minecraft.world.level.levelgen.feature.trunkplacers.GiantTrunkPlacer;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;

/**
 * A tree of the game grown the Tellus way: the same kind in the same place, but in one of four ages and sixteen shapes
 * (see {@link TreeShapes}). Trees of one age stand together in patches, as they do in a wood that grew back in pieces.
 * Bees, vines and cocoa of the original tree stay. Unknown trees (other mods) are left as they are.
 */
public final class AgedTreeFeature extends Feature<TreeConfiguration> {
    private static final int SET = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
    /** Shares of young, half-grown, grown and old trees. */
    static final double[] INSIDE = {0.1, 0.25, 0.45, 0.2}, EDGE = {0.35, 0.35, 0.25, 0.05}, GLADE = {0.55, 0.3, 0.1, 0.05}, FIELD = {0.1, 0.15, 0.4, 0.35};

    public AgedTreeFeature() {
        super(TreeConfiguration.CODEC);
    }

    /** The same feature with every tree of the game in it replaced; the order and the chances stay. */
    public static Holder<ConfiguredFeature<?, ?>> swap(Holder<ConfiguredFeature<?, ?>> f) {
        Object c = f.value().config();
        if (c instanceof TreeConfiguration t) {
            return kind(t, RandomSource.create(1)) == null ? f : Holder.direct(new ConfiguredFeature<>(Tellus.AGED_TREE.get(), t));
        }
        if (c instanceof RandomFeatureConfiguration t) {
            List<WeightedPlacedFeature> list = t.features.stream().map(w -> new WeightedPlacedFeature(inner(w.feature), w.chance)).toList();
            return Holder.direct(new ConfiguredFeature<>(Feature.RANDOM_SELECTOR, new RandomFeatureConfiguration(list, inner(t.defaultFeature))));
        }
        if (c instanceof SimpleRandomFeatureConfiguration t) {
            return Holder.direct(new ConfiguredFeature<>(Feature.SIMPLE_RANDOM_SELECTOR,
                    new SimpleRandomFeatureConfiguration(HolderSet.direct(t.features.stream().map(AgedTreeFeature::inner).toList()))));
        }
        return f;
    }

    private static Holder<PlacedFeature> inner(Holder<PlacedFeature> p) {
        Holder<ConfiguredFeature<?, ?>> old = p.value().feature(), now = swap(old);
        return now == old ? p : Holder.direct(new PlacedFeature(now, p.value().placement()));
    }

    private static Kind kind(TreeConfiguration c, RandomSource rnd) {
        if (c.rootPlacer.isPresent()) return null;
        if (c.foliagePlacer instanceof BushFoliagePlacer) return Kind.BUSH;
        BlockState log = c.trunkProvider.getState(rnd, BlockPos.ZERO), leaf = c.foliageProvider.getState(rnd, BlockPos.ZERO);
        if (log.is(Blocks.OAK_LOG) && leaf.is(Blocks.OAK_LEAVES)) return Kind.OAK;
        if (log.is(Blocks.BIRCH_LOG) && leaf.is(Blocks.BIRCH_LEAVES)) return Kind.BIRCH;
        if (log.is(Blocks.SPRUCE_LOG) && leaf.is(Blocks.SPRUCE_LEAVES)) {
            return c.foliagePlacer instanceof net.minecraft.world.level.levelgen.feature.foliageplacers.PineFoliagePlacer
                    || c.foliagePlacer instanceof net.minecraft.world.level.levelgen.feature.foliageplacers.MegaPineFoliagePlacer ? Kind.PINE : Kind.SPRUCE;
        }
        if (log.is(Blocks.ACACIA_LOG) && leaf.is(Blocks.ACACIA_LEAVES)) return Kind.ACACIA;
        if (log.is(Blocks.DARK_OAK_LOG) && leaf.is(Blocks.DARK_OAK_LEAVES)) return Kind.DARK_OAK;
        if (log.is(Blocks.JUNGLE_LOG) && leaf.is(Blocks.JUNGLE_LEAVES)) return Kind.JUNGLE;
        if (log.is(Blocks.CHERRY_LOG) && leaf.is(Blocks.CHERRY_LEAVES)) return Kind.CHERRY;
        return null;
    }

    private static BlockState log(Kind k) {
        return switch (k) {
            case OAK, OLD_OAK, WILLOW, BUSH -> Blocks.OAK_LOG.defaultBlockState();
            case BIRCH -> Blocks.BIRCH_LOG.defaultBlockState();
            case SPRUCE, PINE, CROOKED_PINE -> Blocks.SPRUCE_LOG.defaultBlockState();
            case ACACIA -> Blocks.ACACIA_LOG.defaultBlockState();
            case DARK_OAK -> Blocks.DARK_OAK_LOG.defaultBlockState();
            case JUNGLE -> Blocks.JUNGLE_LOG.defaultBlockState();
            case CHERRY -> Blocks.CHERRY_LOG.defaultBlockState();
            case DEAD -> Blocks.ACACIA_WOOD.defaultBlockState();
        };
    }

    /** The same wood with bark on every side. */
    private static BlockState bark(Kind k) {
        return switch (k) {
            case OAK, OLD_OAK, WILLOW, BUSH -> Blocks.OAK_WOOD.defaultBlockState();
            case BIRCH -> Blocks.BIRCH_WOOD.defaultBlockState();
            case SPRUCE, PINE, CROOKED_PINE -> Blocks.SPRUCE_WOOD.defaultBlockState();
            case ACACIA, DEAD -> Blocks.ACACIA_WOOD.defaultBlockState();
            case DARK_OAK -> Blocks.DARK_OAK_WOOD.defaultBlockState();
            case JUNGLE -> Blocks.JUNGLE_WOOD.defaultBlockState();
            case CHERRY -> Blocks.CHERRY_WOOD.defaultBlockState();
        };
    }

    private static BlockState leaf(Kind k) {
        return switch (k) {
            case OAK, OLD_OAK, WILLOW, DEAD, BUSH -> Blocks.OAK_LEAVES.defaultBlockState();
            case BIRCH -> Blocks.BIRCH_LEAVES.defaultBlockState();
            case SPRUCE, PINE, CROOKED_PINE -> Blocks.SPRUCE_LEAVES.defaultBlockState();
            case ACACIA -> Blocks.ACACIA_LEAVES.defaultBlockState();
            case DARK_OAK -> Blocks.DARK_OAK_LEAVES.defaultBlockState();
            case JUNGLE -> Blocks.JUNGLE_LEAVES.defaultBlockState();
            case CHERRY -> Blocks.CHERRY_LEAVES.defaultBlockState();
        };
    }

    @Override
    public boolean place(FeaturePlaceContext<TreeConfiguration> ctx) {
        TreeConfiguration c = ctx.config();
        RandomSource rnd = ctx.random();
        Kind kind = kind(c, rnd);
        if (kind == null) return false;
        BlockPos pos = ctx.origin();
        WorldGenLevel level = ctx.level();
        long seed = level.getSeed();
        if (kind == Kind.BUSH) {
            // (In groups with empty ground between them; the game strews its bushes evenly.)
            return soft(seed ^ 0xB054L, pos.getX() / 19.0, pos.getZ() / 19.0) > 0.52
                    && grow(level, rnd, pos, kind, rnd.nextInt(TreeShapes.AGES), c.decorators, c.foliageProvider.getState(rnd, pos));
        }
        if (kind != Kind.ACACIA && sand(level, pos)) return false;
        double open = glade(seed, pos.getX(), pos.getZ());
        Holder<Biome> land = level.getBiome(pos);
        boolean bog = BogPoolsFeature.bog(land);
        // (In a swamp willows stand among the oaks, in the water as well, in groups with openings; in the wet meadow around it only single ones.)
        if (kind == Kind.OAK && bog) {
            if (land.is(BogPoolsFeature.WET_MEADOW) ? rnd.nextInt(3) > 0 : soft(seed ^ 0xB0CL, pos.getX() / 21.0, pos.getZ() / 21.0) > 0.58 || rnd.nextInt(6) == 0) return false;
            if (rnd.nextInt(3) > 0) kind = Kind.WILLOW;
            return grow(level, rnd, pos, kind, age(seed, rnd, pos.getX(), pos.getZ(), EDGE), rnd.nextInt(3) == 0 ? c.decorators : List.of());
        }
        if (kind == Kind.OAK && WoodEdge.open(land)) {
            // (On open land only a few, and those that grew alone: an oak at every step made an orchard of a meadow.)
            return rnd.nextInt(7) == 0 && grow(level, rnd, pos, Kind.OLD_OAK, age(seed, rnd, pos.getX(), pos.getZ(), FIELD), c.decorators);
        }
        // (The first steps into a wood are thinner and younger.)
        boolean edge = WoodEdge.wood(land) && ctx.chunkGenerator().getBiomeSource() instanceof TellusBiomeSource b && WoodEdge.outer(b, pos.getX(), pos.getZ());
        if (edge && rnd.nextInt(10) < 3 || (kind == Kind.SPRUCE || kind == Kind.PINE) && rnd.nextInt(4) == 0) return false;
        // (Here and there a wood has a glade: a few young trees and grass.)
        boolean giant = c.trunkPlacer instanceof GiantTrunkPlacer;
        if (open > 0.86 && !giant && kind != Kind.ACACIA && rnd.nextInt(8) != 0) return false;
        int age = giant ? rnd.nextInt(3) == 0 ? TreeShapes.GROWN : TreeShapes.OLD : age(seed, rnd, pos.getX(), pos.getZ(), open > 0.8 ? GLADE : edge ? EDGE : INSIDE);
        if (c.trunkPlacer instanceof DarkOakTrunkPlacer && age == TreeShapes.YOUNG && rnd.nextBoolean()) age = TreeShapes.GROWN;
        return grow(level, rnd, pos, kind, age, c.decorators);
    }

    /** Whether a place is a bit of soil on a beach. */
    private static boolean sand(WorldGenLevel level, BlockPos pos) {
        int sides = 0;
        for (Direction d : Direction.Plane.HORIZONTAL) {
            BlockPos q = pos.relative(d, 3);
            if (level.getBlockState(q.atY(level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, q.getX(), q.getZ()) - 1)).is(BlockTags.SAND)) sides++;
        }
        return sides > 1;
    }

    /** A slow noise, 0..1, the same for a whole patch of a wood; above some 0.86 lies a glade. */
    static double glade(long seed, int x, int z) {
        return soft(seed ^ 0x61ADEL, x / 34.0, z / 34.0);
    }

    /** Ages come in patches of some tens of blocks: each patch leans towards one of them. */
    static int age(long seed, RandomSource rnd, int x, int z, double[] shares) {
        double u = 0.62 * soft(seed ^ 0xA6E5L, x / 27.0, z / 27.0) + 0.38 * rnd.nextDouble();
        // (The sum of the two is not even; this makes it so again.)
        u = Math.min(0.999, Math.max(0, (u - 0.5) * 1.35 + 0.5));
        int age = 0;
        while (age < 3 && (u -= shares[age]) >= 0) age++;
        return age;
    }

    static double soft(long salt, double x, double z) {
        int i = (int) Math.floor(x), j = (int) Math.floor(z);
        double u = x - i, w = z - j;
        u = u * u * (3 - 2 * u);
        w = w * w * (3 - 2 * w);
        double a = Hash.unit(Hash.cell(salt, i, j)), b = Hash.unit(Hash.cell(salt, i + 1, j)), c = Hash.unit(Hash.cell(salt, i, j + 1)), d = Hash.unit(Hash.cell(salt, i + 1, j + 1));
        return (a + (b - a) * u) * (1 - w) + (c + (d - c) * u) * w;
    }

    /** Puts one tree into the world, turned one of four ways; false where there is no room for it. */
    static boolean grow(WorldGenLevel level, RandomSource rnd, BlockPos pos, Kind kind, int age, List<TreeDecorator> more) {
        return grow(level, rnd, pos, kind, age, more, leaf(kind));
    }

    static boolean grow(WorldGenLevel level, RandomSource rnd, BlockPos pos, Kind kind, int age, List<TreeDecorator> more, BlockState leaf) {
        TreeShapes.Shape s = TreeShapes.get(kind, age, rnd.nextInt(TreeShapes.SHAPES));
        int turn = rnd.nextInt(4), x0 = pos.getX(), y0 = pos.getY(), z0 = pos.getZ();
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        // Two trunks do not stand side by side, and old ones keep further away.
        int free = kind == Kind.BUSH ? 1 : age == TreeShapes.OLD ? 5 : age == TreeShapes.GROWN ? 4 : 2;
        for (int i = -free; i <= free; i++) for (int j = -free; j <= free; j++) for (int h = 0; h <= 2; h += 2)
            if (level.getBlockState(at.set(x0 + i, y0 + h, z0 + j)).is(BlockTags.LOGS)) return false;
        if (y0 + s.height() >= level.getMaxBuildHeight()) return false;
        byte[] logs = s.logs(), leaves = s.leaves();
        for (int k = 0; k < logs.length; k += 4) {
            // (Not half over a drop: there the foot of a thick trunk stood in the air.)
            if (logs[k + 1] == -2 && !root(s, logs, k) && level.getBlockState(put(at, logs, k, turn, x0, y0, z0)).canBeReplaced()) return false;
            if (logs[k + 1] < 1) continue;
            BlockState there = level.getBlockState(put(at, logs, k, turn, x0, y0, z0));
            if (!there.canBeReplaced() && !there.is(BlockTags.LEAVES) && !(logs[k + 1] < 3 && there.is(BlockTags.DIRT))) return false;
        }
        Set<BlockPos> wood = new HashSet<>(), crown = new HashSet<>();
        List<BlockPos> branches = new ArrayList<>();
        BlockState log = log(kind), bark = bark(kind);
        boolean list = !more.isEmpty(), dry = kind == Kind.WILLOW && !BogPoolsFeature.bog(level.getBiome(pos));
        for (int k = 0; k < logs.length; k += 4) {
            put(at, logs, k, turn, x0, y0, z0);
            // (The foot goes down only as far as it must: on flat ground no log shows in the soil.)
            if (logs[k + 1] < 0 && !level.getBlockState(at).canBeReplaced()) continue;
            if (root(s, logs, k) && level.getBlockState(new BlockPos(at.getX(), y0 - 1, at.getZ())).canBeReplaced()) continue;
            int way = logs[k + 3] & 3, thin = logs[k + 3] >> 2;
            // (In water a whole log: around a thin stem there would be a hole in it.)
            if (thin > 0 && level.getFluidState(at).isEmpty()) {
                level.setBlock(at, Branches.of(log.getBlock(), thin), SET);
                branches.add(at.immutable());
                continue;
            }
            if ((turn & 1) == 1 && (way == 1 || way == 2)) way = 3 - way;
            level.setBlock(at, way == 3 ? bark : log.setValue(RotatedPillarBlock.AXIS, way == 0 ? Direction.Axis.Y : way == 1 ? Direction.Axis.X : Direction.Axis.Z), SET);
            if (list) wood.add(at.immutable());
        }
        if (level.getBlockState(at.set(x0, y0 - 1, z0)).is(Blocks.GRASS_BLOCK)) level.setBlock(at, Blocks.DIRT.defaultBlockState(), SET);
        for (int k = 0; k < leaves.length; k += 4) {
            put(at, leaves, k, turn, x0, y0, z0);
            // (No twigs of a willow hang into a river.)
            if (dry && level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, at.getX(), at.getZ()) > level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, at.getX(), at.getZ())) continue;
            BlockState there = level.getBlockState(at);
            if (!there.canBeReplaced() || !there.getFluidState().isEmpty()) continue;
            level.setBlock(at, leaf.setValue(LeavesBlock.DISTANCE, (int) leaves[k + 3]), SET);
            if (list) crown.add(at.immutable());
        }
        // (Once the whole tree stands, each branch reaches out to the wood beside it and into its leaves.)
        // (A chunk already finished takes no more blocks, as after a power cut: there the branch is missing.)
        for (BlockPos p : branches) {
            BlockState branch = level.getBlockState(p);
            if (branch.getBlock() instanceof BranchBlock) level.setBlock(p, BranchBlock.joined(branch, level, p), SET);
        }
        if (list && !wood.isEmpty()) {
            TreeDecorator.Context c = new TreeDecorator.Context(level, (p, b) -> level.setBlock(p, b, SET), rnd, wood, crown, new HashSet<>());
            more.forEach(d -> d.place(c));
        }
        return true;
    }

    /** Whether a log is one of the roots around a thick trunk: they lie on the ground, and where it falls away there are none. */
    private static boolean root(TreeShapes.Shape s, byte[] logs, int k) {
        return s.trunk() > 1 && logs[k + 1] < 2 && (logs[k] < 0 || logs[k] >= s.trunk() || logs[k + 2] < 0 || logs[k + 2] >= s.trunk());
    }

    private static BlockPos.MutableBlockPos put(BlockPos.MutableBlockPos at, byte[] b, int k, int turn, int x0, int y0, int z0) {
        int x = b[k], z = b[k + 2];
        return switch (turn) {
            case 0 -> at.set(x0 + x, y0 + b[k + 1], z0 + z);
            case 1 -> at.set(x0 - z, y0 + b[k + 1], z0 + x);
            case 2 -> at.set(x0 - x, y0 + b[k + 1], z0 - z);
            default -> at.set(x0 + z, y0 + b[k + 1], z0 - x);
        };
    }
}
