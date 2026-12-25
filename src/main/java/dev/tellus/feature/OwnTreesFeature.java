package dev.tellus.feature;

import dev.tellus.world.ShoreRoom;
import dev.tellus.world.TellusChunkGenerator;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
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
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;

/**
 * The trees of Tellus, each where such a tree stands: tall spruces in groups in the taiga, crooked pines on rock,
 * willows a few steps from the water, single old oaks on open grass, dead trees in the dry steppe. One chunk at a time.
 */
public final class OwnTreesFeature extends Feature<NoneFeatureConfiguration> {
    private static final int TRIES = 9;
    private static final ResourceLocation STEPPE = own("steppe"), MEADOW_STEPPE = own("meadow_steppe"), SEMI_DESERT = own("semi_desert"),
            ALPINE_MEADOW = own("alpine_meadow"), MONTANE = own("montane_forest");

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
        int x0 = ctx.origin().getX() & ~15, z0 = ctx.origin().getZ() & ~15;
        boolean any = false;
        for (int k = 0; k < TRIES; k++) {
            int x = x0 + rnd.nextInt(16), z = z0 + rnd.nextInt(16), y = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z);
            double chance = rnd.nextDouble();
            BlockPos pos = new BlockPos(x, y, z);
            if (level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) > y || !level.getBlockState(pos).canBeReplaced()) continue;
            Holder<Biome> b = level.getBiome(pos);
            BlockState ground = level.getBlockState(pos.below());
            boolean soil = ground.is(BlockTags.DIRT), rock = ground.is(BlockTags.BASE_STONE_OVERWORLD) || ground.is(Blocks.GRAVEL);
            if (!soil && !rock) continue;
            boolean taiga = b.is(BiomeTags.IS_TAIGA) || b.is(MONTANE), leafy = b.is(BiomeTags.IS_FOREST) && !taiga;
            boolean grass = b.is(Biomes.PLAINS) || b.is(Biomes.SUNFLOWER_PLAINS) || b.is(Biomes.MEADOW) || b.is(MEADOW_STEPPE);
            double grove = Biome.BIOME_INFO_NOISE.getValue(x / 90.0, z / 90.0, false);
            Tree t = new Tree(level, rnd, x, y, z);
            if (rock) {
                if (chance < 0.2 && steep(level, x, z) <= 7 && (taiga || leafy || b.is(ALPINE_MEADOW) || b.is(BiomeTags.IS_HILL)) && !b.is(Biomes.SNOWY_TAIGA) && t.room(3)) t.crookedPine();
            } else if (taiga) {
                if (grove > 0.1 && chance < 0.45 && ShoreRoom.dry(level, x, z) && t.room(2)) t.tallSpruce();
                else if (chance > 0.95 && steep(level, x, z) >= 4 && t.room(3)) t.crookedPine();
            } else if ((leafy || grass) && chance < 0.5 && ShoreRoom.dry(level, x, z) && nearWater(level, x, z)) {
                if (t.room(5)) t.willow();
            } else if (chance < (leafy ? 0.012 : grass ? 0.006 : 0) && steep(level, x, z) <= 2 && ShoreRoom.dry(level, x, z)) {
                if (t.room(6)) t.oldOak();
            } else if ((b.is(STEPPE) || b.is(SEMI_DESERT) || b.is(BiomeTags.IS_SAVANNA)) && chance < 0.006 && t.room(3)) t.deadTree();
            any |= t.grow();
        }
        return any;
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

    /** One tree: first drawn, then put into the world in one piece. */
    private static final class Tree {
        private final WorldGenLevel level;
        private final RandomSource rnd;
        private final int x, y, z;
        private final Map<BlockPos, BlockState> wood = new HashMap<>();
        private final Set<BlockPos> crown = new HashSet<>();
        private BlockState log = Blocks.OAK_LOG.defaultBlockState(), leaf = Blocks.OAK_LEAVES.defaultBlockState();
        private boolean overWater = true;

        Tree(WorldGenLevel level, RandomSource rnd, int x, int y, int z) {
            this.level = level;
            this.rnd = rnd;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        /** No other trunk so near. */
        boolean room(int r) {
            BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
            for (int i = -r; i <= r; i++) for (int j = -r; j <= r; j++) for (int h = 0; h <= 4; h += 2)
                if (level.getBlockState(at.set(x + i, y + h, z + j)).is(BlockTags.LOGS)) return false;
            return true;
        }

        void tallSpruce() {
            log = Blocks.SPRUCE_LOG.defaultBlockState();
            leaf = Blocks.SPRUCE_LEAVES.defaultBlockState();
            int high = 17 + rnd.nextInt(10), bare = 4 + rnd.nextInt(5);
            double wide = 3.3 + 1.1 * rnd.nextDouble(), phase = rnd.nextDouble();
            for (int h = -1; h < high; h++) log(x, y + h, z, Direction.Axis.Y);
            // (Rings of branches that hang at their ends, wider towards the ground, with gaps between them.)
            for (int h = bare; h < high + 2; h++) {
                double left = (high + 2 - h) / (double) (high + 2 - bare), ring = (h * 0.5 + phase) % 1;
                double r = wide * left * (ring < 0.5 ? 1 : 0.6) + 0.1;
                if (h < high) r = Math.max(r, 1); // (or the bare trunk stands out of the crown)
                disc(x, y + h, z, r, r < 1.5 ? 0 : 0.12);
                if (ring < 0.5 && r > 2) for (Direction d : Direction.Plane.HORIZONTAL)
                    if (rnd.nextInt(3) > 0) leaf(x + d.getStepX() * (int) r, y + h - 1, z + d.getStepZ() * (int) r);
            }
        }

        /** Bent by the wind, with flat tufts, and roots in the cracks of the rock. */
        void crookedPine() {
            log = Blocks.SPRUCE_LOG.defaultBlockState();
            leaf = Blocks.SPRUCE_LEAVES.defaultBlockState();
            int high = 5 + rnd.nextInt(5), px = x, pz = z;
            Direction to = Direction.Plane.HORIZONTAL.getRandomDirection(rnd);
            for (int h = -1; h < high; h++) {
                if (h > 1 && rnd.nextInt(5) < 2) {
                    log(px, y + h, pz, Direction.Axis.Y);
                    px += to.getStepX();
                    pz += to.getStepZ();
                    log(px, y + h, pz, to.getAxis());
                    if (rnd.nextInt(3) == 0) to = to.getClockWise();
                } else log(px, y + h, pz, Direction.Axis.Y);
                if (h > 2 && h < high - 2 && rnd.nextInt(3) == 0) {
                    Direction side = Direction.Plane.HORIZONTAL.getRandomDirection(rnd);
                    log(px + side.getStepX(), y + h, pz + side.getStepZ(), side.getAxis());
                    disc(px + 2 * side.getStepX(), y + h, pz + 2 * side.getStepZ(), 1.3, 0.2);
                }
            }
            disc(px, y + high - 1, pz, 2.4, 0.3);
            disc(px + to.getStepX(), y + high, pz + to.getStepZ(), 1.6, 0.2);
        }

        /** A thick short trunk, a round crown, and twigs that hang down almost to the ground, none of them over the water. */
        void willow() {
            overWater = false;
            int high = 5 + rnd.nextInt(3);
            for (int h = -1; h < high; h++) log(x, y + h, z, Direction.Axis.Y);
            for (Direction d : Direction.Plane.HORIZONTAL) {
                int out = 1 + rnd.nextInt(2);
                for (int k = 1; k <= out; k++) log(x + k * d.getStepX(), y + high - 2 + k / 2, z + k * d.getStepZ(), d.getAxis());
            }
            double r = 3.5 + 0.9 * rnd.nextDouble();
            for (int h = -1; h <= 2; h++) disc(x, y + high + h, z, r * Math.sqrt(1 - Math.pow((h + 0.5) / 3.2, 2)), 0.15);
            for (int i = -5; i <= 5; i++) for (int j = -5; j <= 5; j++) {
                double d = Math.sqrt(i * i + j * j);
                if (d < r - 1.3 || d > r + 0.2 || rnd.nextInt(5) < 2) continue;
                int down = 1 + rnd.nextInt(4);
                for (int k = 0; k <= down && high - 1 - k > 0; k++) leaf(x + i, y + high - 1 - k, z + j);
            }
        }

        /** Broad and alone: a trunk of four, roots, long arms with a round cloud of leaves on each. */
        void oldOak() {
            int high = 6 + rnd.nextInt(3), arms = 5 + rnd.nextInt(3);
            for (int h = -2; h < high; h++) for (int k = 0; k < 4; k++) log(x + (k & 1), y + h, z + (k >> 1), Direction.Axis.Y);
            for (int k = 0; k < 6; k++) {
                int side = rnd.nextInt(4), along = rnd.nextInt(2);
                int px = side == 0 ? x - 1 : side == 1 ? x + 2 : x + along, pz = side == 2 ? z - 1 : side == 3 ? z + 2 : z + along;
                for (int h = -2; h <= rnd.nextInt(2); h++) log(px, y + h, pz, Direction.Axis.Y);
            }
            double turn = rnd.nextDouble() * Math.PI;
            for (int a = 0; a < arms; a++) {
                double way = turn + 2 * Math.PI * a / arms + 0.5 * (rnd.nextDouble() - 0.5), dx = Math.cos(way), dz = Math.sin(way), rise = 0.35 + 0.5 * rnd.nextDouble();
                int from = high - 3 + rnd.nextInt(3), far = 4 + rnd.nextInt(3), px = x, py = y, pz = z;
                for (int k = 1; k <= far; k++) {
                    px = (int) Math.floor(x + 1 + k * dx);
                    py = y + from + (int) Math.round(k * rise);
                    pz = (int) Math.floor(z + 1 + k * dz);
                    log(px, py, pz, Math.abs(dx) > Math.abs(dz) ? Direction.Axis.X : Direction.Axis.Z);
                }
                cloud(px, py + 1, pz, 2.6 + 0.8 * rnd.nextDouble());
            }
            for (int h = high; h < high + 3; h++) log(x, y + h, z, Direction.Axis.Y);
            cloud(x, y + high + 3, z, 3.4);
        }

        /** Bare for years: a grey trunk with a few broken arms. */
        void deadTree() {
            log = Blocks.ACACIA_WOOD.defaultBlockState();
            int high = 4 + rnd.nextInt(4), px = x, pz = z;
            Direction to = Direction.Plane.HORIZONTAL.getRandomDirection(rnd);
            for (int h = -1; h < high; h++) {
                if (h == high / 2) {
                    px += to.getStepX();
                    pz += to.getStepZ();
                    log(px, y + h - 1, pz, Direction.Axis.Y);
                }
                log(px, y + h, pz, Direction.Axis.Y);
                if (h >= high / 2 && h < high && rnd.nextInt(2) == 0) {
                    Direction d = Direction.Plane.HORIZONTAL.getRandomDirection(rnd);
                    int far = 1 + rnd.nextInt(2);
                    for (int k = 1; k <= far; k++) log(px + k * d.getStepX(), y + h + k / 2, pz + k * d.getStepZ(), d.getAxis());
                    if (far == 2) log(px + 2 * d.getStepX(), y + h + 2, pz + 2 * d.getStepZ(), Direction.Axis.Y);
                }
            }
        }

        private void log(int px, int py, int pz, Direction.Axis way) {
            wood.putIfAbsent(new BlockPos(px, py, pz), log.setValue(RotatedPillarBlock.AXIS, way));
        }

        private void leaf(int px, int py, int pz) {
            if (overWater || level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, px, pz) <= level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, px, pz))
                crown.add(new BlockPos(px, py, pz));
        }

        /** A flat round of leaves; so many of those at its rim are missing. */
        private void disc(int px, int py, int pz, double r, double torn) {
            int n = (int) Math.ceil(r);
            for (int i = -n; i <= n; i++) for (int j = -n; j <= n; j++) {
                double d = Math.sqrt(i * i + j * j);
                if (d <= r && (d < r - 1 || rnd.nextDouble() >= torn)) leaf(px + i, py, pz + j);
            }
        }

        private void cloud(int px, int py, int pz, double r) {
            for (int h = -1; h <= 2; h++) disc(px, py + h, pz, r * Math.sqrt(1 - Math.pow((h - 0.3) / 2.6, 2)), 0.25);
        }

        /** Leaves get their true distance to the wood, as the game counts it: further than six they would fall. */
        boolean grow() {
            if (wood.isEmpty()) return false;
            for (BlockPos p : wood.keySet()) {
                BlockState s = level.getBlockState(p);
                if (p.getY() >= y && !s.canBeReplaced() && !s.is(BlockTags.LEAVES) && !(p.getY() < y + 3 && s.is(BlockTags.DIRT))) return false;
            }
            ArrayDeque<BlockPos> next = new ArrayDeque<>();
            Map<BlockPos, Integer> far = new HashMap<>();
            wood.forEach((p, s) -> {
                level.setBlock(p, s, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                far.put(p, 0);
                next.add(p);
            });
            while (!next.isEmpty()) {
                BlockPos p = next.poll();
                int d = far.get(p) + 1;
                if (d < LeavesBlock.DECAY_DISTANCE) for (Direction q : Direction.values()) {
                    BlockPos n = p.relative(q);
                    if (!crown.contains(n) || far.containsKey(n) || !level.getBlockState(n).canBeReplaced()) continue;
                    far.put(n, d);
                    next.add(n);
                    level.setBlock(n, leaf.setValue(LeavesBlock.DISTANCE, d), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                }
            }
            return true;
        }
    }
}
