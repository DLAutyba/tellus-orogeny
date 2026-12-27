package dev.tellus.feature;

import dev.tellus.Tellus;
import dev.tellus.engine.Surface;
import dev.tellus.world.TellusChunkGenerator;
import dev.tellus.world.WorldOptions;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import net.minecraft.world.level.storage.loot.LootTable;

/**
 * Traces of people away from the villages, each made of what the country has: an arch of stone or three logs over a brook,
 * a lean-to by the fire, a fisher's house on a lake, what is left of a watchtower on a bare hill, a draw well in the
 * desert, folds of dry stone on the meadows and cairns on the heights. A place that does not suit is left alone:
 * nothing here levels the ground.
 */
public final class SmallBuildingsFeature extends Feature<NoneFeatureConfiguration> {
    private static final int SET = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;

    public SmallBuildingsFeature() {
        super(NoneFeatureConfiguration.CODEC);
    }

    /** What a carpenter of the country has at hand. */
    private record Wood(Block log, Block planks, Block slab, Block stairs, Block fence, Block door, Block roof, Block ridge, Block shutter) {
        static final Wood OAK = new Wood(Blocks.OAK_LOG, Blocks.OAK_PLANKS, Blocks.OAK_SLAB, Blocks.OAK_STAIRS, Blocks.OAK_FENCE, Blocks.OAK_DOOR, Blocks.DARK_OAK_STAIRS, Blocks.DARK_OAK_SLAB, Blocks.SPRUCE_TRAPDOOR);
        static final Wood SPRUCE = new Wood(Blocks.SPRUCE_LOG, Blocks.SPRUCE_PLANKS, Blocks.SPRUCE_SLAB, Blocks.SPRUCE_STAIRS, Blocks.SPRUCE_FENCE, Blocks.SPRUCE_DOOR, Blocks.DARK_OAK_STAIRS, Blocks.DARK_OAK_SLAB, Blocks.DARK_OAK_TRAPDOOR);
        static final Wood ACACIA = new Wood(Blocks.ACACIA_LOG, Blocks.ACACIA_PLANKS, Blocks.ACACIA_SLAB, Blocks.ACACIA_STAIRS, Blocks.ACACIA_FENCE, Blocks.ACACIA_DOOR, Blocks.MANGROVE_STAIRS, Blocks.MANGROVE_SLAB, Blocks.ACACIA_TRAPDOOR);
        static final Wood JUNGLE = new Wood(Blocks.JUNGLE_LOG, Blocks.JUNGLE_PLANKS, Blocks.JUNGLE_SLAB, Blocks.JUNGLE_STAIRS, Blocks.JUNGLE_FENCE, Blocks.JUNGLE_DOOR, Blocks.SPRUCE_STAIRS, Blocks.SPRUCE_SLAB, Blocks.JUNGLE_TRAPDOOR);

        static Wood of(Holder<Biome> biome) {
            float t = biome.value().getBaseTemperature();
            return biome.is(BiomeTags.IS_JUNGLE) ? JUNGLE : t >= 1.0F ? ACACIA : biome.is(BiomeTags.IS_TAIGA) || t < 0.4F ? SPRUCE : OAK;
        }
    }

    /** One building being set: the level, a corner, and which way it looks; {@code a} runs along {@code to}, {@code b} to its right. */
    private record Site(WorldGenLevel level, RandomSource rnd, int x, int y, int z, Direction to, List<BlockPos> joined) {
        BlockPos at(int a, int up, int b) {
            Direction right = to.getClockWise();
            return new BlockPos(x + a * to.getStepX() + b * right.getStepX(), y + up, z + a * to.getStepZ() + b * right.getStepZ());
        }

        void set(int a, int up, int b, BlockState s) {
            BlockPos p = at(a, up, b);
            level.setBlock(p, s, SET);
            // (Fences, panes and walls take hold of what stands beside them once all of it is there.)
            if (s.hasProperty(BlockStateProperties.NORTH) || s.hasProperty(BlockStateProperties.NORTH_WALL)) joined.add(p);
        }

        void join() {
            for (BlockPos p : joined) level.setBlock(p, Block.updateFromNeighbourShapes(level.getBlockState(p), level, p), SET);
        }

        /** Fills down to firm ground. */
        void foot(int a, int up, int b, BlockState s) {
            for (int d = up; d > up - 6; d--) {
                BlockState there = level.getBlockState(at(a, d, b));
                if (there.isSolid() && !there.is(BlockTags.LEAVES) && !there.is(BlockTags.LOGS)) return;
                set(a, d, b, s);
            }
        }

        void chest(int a, int up, int b, BlockState s, String table) {
            set(a, up, b, s);
            RandomizableContainer.setBlockEntityLootTable(level, rnd, at(a, up, b), ResourceKey.create(Registries.LOOT_TABLE, Tellus.id("chests/" + table)));
        }
    }

    /** Ground worn by feet, more of it the nearer: bare earth and path on grass, hard mud on sand. */
    private static void trodden(Site s, int ma, int mb, double reach) {
        int r = (int) Math.ceil(reach);
        for (int a = ma - r; a <= ma + r; a++) {
            for (int b = mb - r; b <= mb + r; b++) {
                double far = Math.hypot(a - ma, b - mb) / reach;
                if (far > 1 || s.rnd.nextDouble() < far * far) continue;
                BlockPos p = s.at(a, 0, b), g = p.atY(ground(s.level, p.getX(), p.getZ()));
                BlockState top = s.level.getBlockState(g);
                if (!s.level.getFluidState(g.above()).isEmpty()) continue;
                if (top.is(BlockTags.SAND) || top.is(Blocks.SANDSTONE) || top.is(Blocks.SMOOTH_SANDSTONE)) s.level.setBlock(g, Blocks.PACKED_MUD.defaultBlockState(), SET);
                else if (top.is(Blocks.GRASS_BLOCK)) s.level.setBlock(g, (s.rnd.nextInt(3) > 0 && s.level.isEmptyBlock(g.above()) ? Blocks.DIRT_PATH : Blocks.COARSE_DIRT).defaultBlockState(), SET);
            }
        }
    }

    /** The highest ground, without trees, water and plants. */
    private static int ground(WorldGenLevel level, int x, int z) {
        return level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1;
    }

    /** The highest water there, or below everything. */
    private static int water(WorldGenLevel level, int x, int z) {
        int top = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1;
        return top > ground(level, x, z) && level.getFluidState(new BlockPos(x, top, z)).is(FluidTags.WATER) ? top : Integer.MIN_VALUE;
    }

    private static boolean wet(WorldGenLevel level, int x, int z) {
        return water(level, x, z) != Integer.MIN_VALUE;
    }

    /** Lowest and highest ground of a rectangle; null where there is water, a tree, or something built. */
    private static int[] span(WorldGenLevel level, int x0, int z0, int x1, int z1) {
        int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
        for (int x = Math.min(x0, x1); x <= Math.max(x0, x1); x++) {
            for (int z = Math.min(z0, z1); z <= Math.max(z0, z1); z++) {
                int g = ground(level, x, z);
                if (wet(level, x, z) || !natural(level, new BlockPos(x, g, z)) || level.getBlockState(new BlockPos(x, g + 1, z)).is(BlockTags.LOGS)) return null;
                lo = Math.min(lo, g);
                hi = Math.max(hi, g);
            }
        }
        return new int[] {lo, hi};
    }

    private static boolean natural(WorldGenLevel level, BlockPos p) {
        BlockState s = level.getBlockState(p);
        return s.is(BlockTags.DIRT) || s.is(BlockTags.SAND) || s.is(BlockTags.BASE_STONE_OVERWORLD) || s.is(Blocks.GRAVEL) || s.is(Blocks.SANDSTONE) || s.is(Blocks.CALCITE);
    }

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> ctx) {
        if (!(ctx.chunkGenerator() instanceof TellusChunkGenerator gen)) return false;
        WorldGenLevel level = ctx.level();
        RandomSource rnd = ctx.random();
        WorldOptions.Often much = WorldOptions.buildings(level);
        if (much == WorldOptions.Often.OFF || much == WorldOptions.Often.RARE && rnd.nextInt(3) > 0) return false;
        boolean often = much == WorldOptions.Often.OFTEN;
        int x = ctx.origin().getX() + 8, z = ctx.origin().getZ() + 8;
        Holder<Biome> biome = level.getBiome(new BlockPos(x, ground(level, x, z), z));
        if (biome.is(BiomeTags.IS_OCEAN)) return false;
        Wood wood = Wood.of(biome);
        // (Each kind by its own chance; the place then decides, and most places do not suit.)
        boolean alone = alone(ctx.origin().getX() >> 4, ctx.origin().getZ() >> 4, often);
        boolean desert = biome.is(Biomes.DESERT) || biome.is(ResourceKey.create(Registries.BIOME, Tellus.id("semi_desert")));
        if (alone && !desert && bridge(level, rnd, x, z, wood)) return true;
        if (alone) for (int i = 0; i < 64; i++) if (hut(level, rnd, gen, x - 7 + i % 8 * 2, z - 7 + i / 8 * 2, wood, desert)) return true;
        if (biome.is(BiomeTags.IS_RIVER)) return false;
        if (desert) return rnd.nextInt(often ? 110 : 220) == 0 && well(level, rnd, x, z);
        boolean woods = biome.is(BiomeTags.IS_FOREST) || biome.is(BiomeTags.IS_TAIGA) || biome.is(BiomeTags.IS_JUNGLE);
        if (alone && !woods && hilltop(level, x, z)) return rnd.nextInt(3) > 0 ? ruin(level, rnd, x, z) : cairn(level, rnd, x, z);
        if (!woods && rnd.nextInt(often ? 500 : 1000) == 0) return fold(level, rnd, x, z);
        return rnd.nextInt(often ? 45 : 90) == 0 && camp(level, rnd, x, z, wood);
    }

    /** One chunk out of each nine around (often: of five), so that two buildings never stand side by side. */
    private static boolean alone(int cx, int cz, boolean often) {
        long own = mix(cx, cz);
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) if ((dx != 0 || dz != 0) && (!often || dx == 0 || dz == 0) && mix(cx + dx, cz + dz) >= own) return false;
        return true;
    }

    private static long mix(int x, int z) {
        long h = (x * 0x9E3779B97F4A7C15L ^ z * 0xC2B2AE3D27D4EB4FL) + 0x5BD1L;
        h = (h ^ h >>> 30) * 0xBF58476D1CE4E5B9L;
        return (h ^ h >>> 27) * 0x94D049BB133111EBL;
    }

    /** Over still or slow water three to five blocks wide between two level banks; no pier stands in the water. */
    private static boolean bridge(WorldGenLevel level, RandomSource rnd, int cx, int cz, Wood wood) {
        for (int tries = 0; tries < 16; tries++) {
            int x = cx - 5 + rnd.nextInt(11), z = cz - 5 + rnd.nextInt(11), top = water(level, x, z);
            if (top == Integer.MIN_VALUE) continue;
            for (Direction to : new Direction[] {Direction.EAST, Direction.SOUTH}) {
                int back = 0, on = 0;
                while (back < 8 && wet(level, x - (back + 1) * to.getStepX(), z - (back + 1) * to.getStepZ())) back++;
                while (on < 8 && wet(level, x + (on + 1) * to.getStepX(), z + (on + 1) * to.getStepZ())) on++;
                int wide = back + on + 1;
                if (wide < 3 || wide > 5) continue;
                // From two blocks inland to two blocks inland; first block of water at a = 0.
                Site s = new Site(level, rnd, x - back * to.getStepX(), top + 1, z - back * to.getStepZ(), to, new ArrayList<>());
                if (!banks(s, wide, top)) continue;
                if (rnd.nextInt(5) < 3) arch(s, wide);
                else logs(s, wide, wood);
                paths(s, wide);
                s.join();
                return true;
            }
        }
        return false;
    }

    private static boolean banks(Site s, int wide, int top) {
        for (int b = -2; b <= 2; b++) {
            int wet = 0;
            for (int a = -3; a < wide + 3; a++) {
                BlockPos p = s.at(a, 0, b);
                int w = water(s.level, p.getX(), p.getZ()), g = ground(s.level, p.getX(), p.getZ());
                if (w != Integer.MIN_VALUE) {
                    // One and the same level all along: neither a fall nor a second arm.
                    if (w != top || a < -1 || a > wide) return false;
                    wet++;
                } else if ((a < 0 || a >= wide) && (g < top - 1 || g > top + 1 || !natural(s.level, new BlockPos(p.getX(), g, p.getZ())))) return false;
            }
            if (wet < wide - 1) return false;
        }
        return true;
    }

    /** Stone as a mason of the country lays it: old and mossy below, drier above. */
    private static BlockState masonry(RandomSource rnd, boolean damp) {
        int k = rnd.nextInt(12);
        return (damp ? k < 6 ? Blocks.MOSSY_COBBLESTONE : k < 10 ? Blocks.COBBLESTONE : Blocks.MOSSY_STONE_BRICKS
                : k < 5 ? Blocks.COBBLESTONE : k < 8 ? Blocks.STONE_BRICKS : k < 9 ? Blocks.ANDESITE : k < 10 ? Blocks.CRACKED_STONE_BRICKS : k < 11 ? Blocks.MOSSY_COBBLESTONE : Blocks.STONE).defaultBlockState();
    }

    private static BlockState stairs(Block of, Direction rises, boolean upsideDown) {
        return of.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, rises).setValue(BlockStateProperties.HALF, upsideDown ? Half.TOP : Half.BOTTOM);
    }

    /** One low arch of stone, one block above the water in the middle, between knee-high walls. */
    private static void arch(Site s, int wide) {
        Direction on = s.to, back = s.to.getOpposite();
        for (int a = -2; a <= wide + 1; a++) {
            boolean near = a < wide / 2 + (wide & 1);
            // Counted from the nearer bank: -2 the first step, -1 the bank, 0 the springing of the arch.
            int i = near ? a : wide - 1 - a;
            Direction up = near ? on : back;
            for (int b = -2; b <= 2; b++) {
                boolean edge = Math.abs(b) == 2;
                for (int h = 0; h < 4; h++) clear(s, a, h, b);
                if (i == -2) {
                    if (edge && s.rnd.nextInt(3) > 0) continue;
                    s.foot(a, -1, b, masonry(s.rnd, true));
                    s.set(a, 0, b, stairs(s.rnd.nextInt(3) == 0 ? Blocks.MOSSY_COBBLESTONE_STAIRS : Blocks.COBBLESTONE_STAIRS, up, false));
                } else if (i == -1) {
                    s.set(a, 0, b, masonry(s.rnd, edge));
                    s.foot(a, -1, b, masonry(s.rnd, true));
                } else {
                    if (i == 0) s.set(a, 0, b, stairs(Blocks.MOSSY_COBBLESTONE_STAIRS, up.getOpposite(), true));
                    s.set(a, 1, b, i == 0 && !edge ? stairs(Blocks.COBBLESTONE_STAIRS, up, false) : masonry(s.rnd, false));
                }
                // The walls follow the arch; the top course is worn and here and there gone.
                if (edge && i >= -1) {
                    BlockState wall = (s.rnd.nextInt(3) == 0 ? Blocks.MOSSY_COBBLESTONE_WALL : Blocks.COBBLESTONE_WALL).defaultBlockState();
                    if (i == -1 || s.rnd.nextInt(8) > 0) s.set(a, i == -1 ? 1 : 2, b, wall);
                }
            }
        }
    }

    /** Three logs of unequal length side by side, and a rail along one of them. */
    private static void logs(Site s, int wide, Wood wood) {
        BlockState log = wood.log.defaultBlockState().setValue(BlockStateProperties.AXIS, s.to.getAxis());
        int side = s.rnd.nextBoolean() ? 1 : -1;
        for (int b = -1; b <= 1; b++) {
            int from = -1 - s.rnd.nextInt(2), to = wide + s.rnd.nextInt(2);
            for (int a = from; a <= to; a++) {
                for (int h = 1; h < 4; h++) clear(s, a, h, b);
                s.set(a, 0, b, log);
                if (a < 0 || a >= wide) s.foot(a, -1, b, Blocks.COARSE_DIRT.defaultBlockState());
                if (b == side && a >= -1 && a <= wide) s.set(a, 1, b, wood.fence.defaultBlockState());
                else if (s.rnd.nextInt(5) == 0) s.set(a, 1, b, Blocks.MOSS_CARPET.defaultBlockState());
            }
        }
    }

    /** A trodden way towards either end, broken off here and there. */
    private static void paths(Site s, int wide) {
        for (int side = 0; side < 2; side++) {
            int b = 0;
            for (int i = 3; i <= 8; i++) {
                if (s.rnd.nextInt(3) == 0) b += s.rnd.nextBoolean() ? 1 : -1;
                for (int k = 0; k < 2; k++) {
                    if (s.rnd.nextInt(8) < i - 3) continue;
                    BlockPos p = s.at(side == 0 ? -i : wide - 1 + i, 0, b + k);
                    BlockPos g = new BlockPos(p.getX(), ground(s.level, p.getX(), p.getZ()), p.getZ());
                    if (s.level.getBlockState(g).is(Blocks.GRASS_BLOCK) && s.level.isEmptyBlock(g.above()))
                        s.level.setBlock(g, (s.rnd.nextInt(4) == 0 ? Blocks.COARSE_DIRT : Blocks.DIRT_PATH).defaultBlockState(), SET);
                }
            }
        }
    }

    private static void clear(Site s, int a, int up, int b) {
        BlockPos p = s.at(a, up, b);
        BlockState there = s.level.getBlockState(p);
        if (!there.isAir() && s.level.getFluidState(p).isEmpty() && (there.is(BlockTags.LEAVES) || there.canBeReplaced())) s.level.setBlock(p, Blocks.AIR.defaultBlockState(), SET);
    }

    /** A lean-to of poles open towards the fire, a bed of hay under it, logs to sit on and firewood cut for the night. */
    private static boolean camp(WorldGenLevel level, RandomSource rnd, int cx, int cz, Wood wood) {
        int[] g = span(level, cx - 4, cz - 4, cx + 4, cz + 4);
        if (g == null || g[1] != g[0]) return false;
        Direction to = Direction.Plane.HORIZONTAL.getRandomDirection(rnd);
        Site s = new Site(level, rnd, cx, g[1] + 1, cz, to, new ArrayList<>());
        for (int a = -4; a <= 4; a++) for (int b = -4; b <= 4; b++) for (int up = 0; up < 4; up++) clear(s, a, up, b);
        Direction right = to.getClockWise();
        BlockState across = wood.log.defaultBlockState().setValue(BlockStateProperties.AXIS, right.getAxis()), along = wood.log.defaultBlockState().setValue(BlockStateProperties.AXIS, to.getAxis());
        BlockState low = wood.ridge.defaultBlockState(), high = low.setValue(BlockStateProperties.SLAB_TYPE, SlabType.TOP);
        for (int b = -2; b <= 2; b++) {
            s.set(0, 2, b, high);
            // The back is low, the poles above it are of unequal length.
            s.set(4, 0, b, across);
            s.set(1, 2, b, low);
            s.set(2, 1, b, high);
            s.set(3, 1, b, low);
            if (rnd.nextInt(3) == 0) s.set(-1, 2, b, low);
            if (rnd.nextInt(3) == 0) s.set(2, 2, b, Blocks.MOSS_CARPET.defaultBlockState());
        }
        for (int b = -2; b <= 2; b += 4) for (int up = 0; up < 2; up++) s.set(0, up, b, wood.fence.defaultBlockState());
        s.set(2, 0, -2, wood.fence.defaultBlockState());
        s.set(3, 0, 1, Blocks.HAY_BLOCK.defaultBlockState().setValue(BlockStateProperties.AXIS, to.getAxis()));
        s.set(3, 0, 0, Blocks.HAY_BLOCK.defaultBlockState().setValue(BlockStateProperties.AXIS, to.getAxis()));
        for (int a = 1; a <= 2; a++) for (int b = 0; b <= 1; b++) s.set(a, 0, b, (rnd.nextInt(3) == 0 ? Blocks.GRAY_CARPET : Blocks.BROWN_CARPET).defaultBlockState());
        s.chest(3, 0, -1, Blocks.BARREL.defaultBlockState().setValue(BlockStateProperties.FACING, to.getOpposite()), "camp");
        // The ground round the fire is trodden bare.
        for (int a = -4; a <= -1; a++) {
            for (int b = -2; b <= 2; b++) {
                if (Math.abs(a + 2) + Math.abs(b) > 1 + rnd.nextInt(3)) continue;
                level.setBlock(s.at(a, -1, b), (rnd.nextInt(3) == 0 ? Blocks.GRAVEL : Blocks.DIRT_PATH).defaultBlockState(), SET);
            }
        }
        ringed(s, -2, 0, rnd.nextInt(5) > 0);
        for (int i = -3; i <= -1; i++) if (i != -1 || rnd.nextBoolean()) s.set(i, 0, 3, along);
        s.set(-4, 0, rnd.nextInt(2) - 1, across);
        // Firewood: three, two, one.
        for (int i = 0; i < 3; i++) s.set(1 + i, 0, -4, across);
        for (int i = 0; i < 2; i++) s.set(1 + i, 1, -4, across);
        s.set(-1, 0, -3, wood.log.defaultBlockState());
        s.join();
        return true;
    }

    /** A fireplace. */
    private static void ringed(Site s, int a, int b, boolean lit) {
        s.foot(a, -1, b, Blocks.COBBLESTONE.defaultBlockState());
        s.level.setBlock(s.at(a, -1, b), Blocks.COBBLESTONE.defaultBlockState(), SET);
        s.set(a, 0, b, Blocks.CAMPFIRE.defaultBlockState().setValue(BlockStateProperties.LIT, lit));
        // Stones about it.
        for (int i = -1; i <= 1; i++) {
            for (int k = -1; k <= 1; k++) {
                if (i == 0 && k == 0) continue;
                s.level.setBlock(s.at(a + i, -1, b + k), (s.rnd.nextBoolean() ? Blocks.GRAVEL : Blocks.DIRT_PATH).defaultBlockState(), SET);
                if (s.rnd.nextInt(3) > 0) s.set(a + i, 0, b + k, Blocks.STONE_BUTTON.defaultBlockState().setValue(BlockStateProperties.ATTACH_FACE, AttachFace.FLOOR));
            }
        }
    }

    /** On the shore of a lake: a hut of five by five and a jetty of planks out over the water. */
    private static boolean hut(WorldGenLevel level, RandomSource rnd, TellusChunkGenerator gen, int cx, int cz, Wood wood, boolean desert) {
        if (wet(level, cx, cz)) return false;
        for (Direction to : Direction.Plane.HORIZONTAL.shuffledCopy(rnd)) {
            int shore = 0;
            while (shore < 7 && !wet(level, cx + shore * to.getStepX(), cz + shore * to.getStepZ())) shore++;
            if (shore < 4 || shore == 7) continue;
            // The door is two blocks from the water; a = 0 is the first block of water.
            int x = cx + shore * to.getStepX(), z = cz + shore * to.getStepZ(), top = water(level, x, z);
            Site s = new Site(level, rnd, x, top + 1, z, to, new ArrayList<>());
            BlockPos back = s.at(-7, 0, -3), front = s.at(-2, 0, 3);
            BlockPos out = s.at(4, 0, 0);
            if (!level.getBiome(out).is(BiomeTags.IS_OCEAN) && !gen.lake(level, out.getX(), out.getZ()) || !openWater(s, top)) continue;
            int[] g = span(level, back.getX(), back.getZ(), front.getX(), front.getZ());
            if (g == null || g[0] < top - 1 || g[1] > top + 1) continue;
            int f = Math.max(0, g[1] - top);
            boolean dry = desert || wood == Wood.ACACIA || gen.humidity(level, x, z) < 0.3;
            if (dry) mudHouse(s, f);
            else house(s, wood, f);
            jetty(s, dry ? Wood.SPRUCE : wood, f, dry);
            s.join();
            return true;
        }
        return false;
    }

    private static boolean openWater(Site s, int top) {
        for (int a = 1; a <= 9; a += 2) {
            for (int b = -3; b <= 3; b += 3) {
                BlockPos p = s.at(a, 0, b);
                if (water(s.level, p.getX(), p.getZ()) != top) return false;
            }
        }
        return true;
    }

    /** Posts and beams on a stone foot, boards between them, a steep roof with light edges, a chimney and a porch towards the water. */
    private static void house(Site s, Wood wood, int f) {
        BlockState planks = wood.planks.defaultBlockState(), log = wood.log.defaultBlockState();
        Direction right = s.to.getClockWise(), left = right.getOpposite();
        for (int a = -7; a <= -3; a++) {
            for (int b = -2; b <= 2; b++) {
                boolean end = a == -7 || a == -3, side = Math.abs(b) == 2;
                s.set(a, f, b, planks);
                s.foot(a, f - 1, b, masonry(s.rnd, true));
                for (int h = 1; h <= 3; h++) {
                    BlockState w = end && side ? log : !end && !side ? Blocks.AIR.defaultBlockState()
                            : h == 1 ? masonry(s.rnd, true) : h == 3 ? log.setValue(BlockStateProperties.AXIS, end ? right.getAxis() : s.to.getAxis()) : planks;
                    s.set(a, f + h, b, w);
                }
            }
        }
        BlockState pane = Blocks.GLASS_PANE.defaultBlockState();
        s.set(-5, f + 2, 2, pane);
        BlockPos behind = s.at(-8, 0, 0);
        boolean view = ground(s.level, behind.getX(), behind.getZ()) - s.y <= f;
        if (view) s.set(-7, f + 2, 0, pane);
        BlockState shutter = wood.shutter.defaultBlockState().setValue(BlockStateProperties.OPEN, true);
        for (int a = -6; a <= -4; a += 2) s.set(a, f + 2, 3, shutter.setValue(BlockStateProperties.HORIZONTAL_FACING, right));
        if (view) for (int b = -1; b <= 1; b += 2) s.set(-8, f + 2, b, shutter.setValue(BlockStateProperties.HORIZONTAL_FACING, s.to.getOpposite()));
        BlockState door = wood.door.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, s.to.getOpposite());
        s.set(-3, f + 1, 0, door);
        s.set(-3, f + 2, 0, door.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER));
        // The roof runs with the jetty and reaches out over the porch; its ends are of lighter wood.
        for (int a = -8; a <= -1; a++) {
            boolean rim = a == -8 || a == -1;
            Block tile = rim ? wood.stairs : wood.roof;
            for (int b = 1; b <= 3; b++) {
                int h = f + 6 - b;
                s.set(a, h, b, stairs(tile, left, false));
                s.set(a, h, -b, stairs(tile, right, false));
                // Under the edge a second board, so that the end of the roof is not thin.
                if (rim && b < 3) {
                    s.set(a, h - 1, b, stairs(tile, right, true));
                    s.set(a, h - 1, -b, stairs(tile, left, true));
                }
            }
            s.set(a, f + 6, 0, (rim ? wood.slab : wood.ridge).defaultBlockState());
            s.set(a, f + 5, 0, rim ? log.setValue(BlockStateProperties.AXIS, s.to.getAxis()) : planks);
            if (a == -7 || a == -3) for (int b = -1; b <= 1; b++) s.set(a, f + 4, b, b == 0 && a == -3 ? pane : planks);
            else if (!rim) for (int b = -1; b <= 1; b++) s.set(a, f + 4, b, Blocks.AIR.defaultBlockState());
        }
        // The chimney stands outside, by the wall away from the window.
        for (int h = f + 6; h > f - 1; h--) s.set(-5, h, -3, masonry(s.rnd, h < f + 3));
        s.foot(-5, f - 1, -3, masonry(s.rnd, true));
        s.set(-5, f + 7, -3, Blocks.CAMPFIRE.defaultBlockState().setValue(BlockStateProperties.LIT, true));
        s.set(-5, f + 1, -2, Blocks.FURNACE.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, right));
        s.chest(-6, f + 1, 1, Blocks.BARREL.defaultBlockState().setValue(BlockStateProperties.FACING, s.to), "fisher");
        s.set(-6, f + 1, -1, Blocks.CRAFTING_TABLE.defaultBlockState());
        s.set(-6, f + 1, 0, Blocks.BROWN_CARPET.defaultBlockState());
        s.set(-5, f + 4, 0, Blocks.LANTERN.defaultBlockState().setValue(BlockStateProperties.HANGING, true));
        // The porch.
        for (int b = -2; b <= 2; b++) {
            s.set(-2, f, b, planks);
            s.foot(-2, f - 1, b, Math.abs(b) == 2 ? log : masonry(s.rnd, true));
            for (int h = 1; h < 4; h++) if (Math.abs(b) < 2) s.set(-2, f + h, b, Blocks.AIR.defaultBlockState());
        }
        for (int b = -2; b <= 2; b += 4) for (int h = 1; h <= 3; h++) s.set(-2, f + h, b, h == 3 ? log : wood.fence.defaultBlockState());
        s.set(-2, f + 1, 1, Blocks.BARREL.defaultBlockState().setValue(BlockStateProperties.FACING, Direction.UP));
    }

    /** In dry country: walls of mud thicker below than above, a flat roof on beams that stick out, and a shade of poles. */
    private static void mudHouse(Site s, int f) {
        for (int a = -7; a <= -3; a++) {
            for (int b = -2; b <= 2; b++) {
                boolean wall = a == -7 || a == -3 || Math.abs(b) == 2;
                s.set(a, f, b, Blocks.PACKED_MUD.defaultBlockState());
                s.foot(a, f - 1, b, Blocks.PACKED_MUD.defaultBlockState());
                for (int h = 1; h <= 3; h++) s.set(a, f + h, b, wall ? mud(s.rnd) : Blocks.AIR.defaultBlockState());
                s.set(a, f + 4, b, wall ? mud(s.rnd) : Blocks.SPRUCE_SLAB.defaultBlockState());
                // The rim of the roof, worn away here and there.
                if (wall && (a == -7 || a == -3) && Math.abs(b) == 2) s.set(a, f + 5, b, Blocks.MUD_BRICK_SLAB.defaultBlockState());
                else if (wall && s.rnd.nextInt(6) > 0) s.set(a, f + 5, b, Blocks.MUD_BRICK_SLAB.defaultBlockState());
            }
        }
        // The ends of the beams, thin.
        for (int a = -6; a <= -4; a += 2) for (int b = -3; b <= 3; b += 6) s.set(a, f + 4, b, Blocks.SPRUCE_FENCE.defaultBlockState());
        // An oven of clay against the side wall.
        for (int a = -6; a <= -4; a++) {
            s.set(a, f + 1, 3, a == -5 ? Blocks.SMOKER.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, s.to.getClockWise()) : Blocks.PACKED_MUD.defaultBlockState());
            s.foot(a, f, 3, Blocks.PACKED_MUD.defaultBlockState());
            s.set(a, f + 2, 3, Blocks.MUD_BRICK_SLAB.defaultBlockState());
        }
        // Buttresses at the back corners.
        for (int b = -2; b <= 2; b += 4) {
            s.set(-8, f + 1, b, stairs(Blocks.MUD_BRICK_STAIRS, s.to, false));
            s.foot(-8, f, b, Blocks.PACKED_MUD.defaultBlockState());
        }
        s.set(-5, f + 2, 2, Blocks.AIR.defaultBlockState());
        s.set(-5, f + 2, -2, Blocks.AIR.defaultBlockState());
        s.set(-3, f + 1, 0, Blocks.AIR.defaultBlockState());
        s.set(-3, f + 2, 0, Blocks.AIR.defaultBlockState());
        for (int b = -2; b <= 2; b++) {
            s.set(-2, f, b, Blocks.PACKED_MUD.defaultBlockState());
            s.foot(-2, f - 1, b, Blocks.PACKED_MUD.defaultBlockState());
            for (int h = 1; h < 4; h++) s.set(-2, f + h, b, Math.abs(b) == 2 && h < 3 ? Blocks.SPRUCE_FENCE.defaultBlockState() : h == 3 && s.rnd.nextInt(6) > 0 ? Blocks.SPRUCE_SLAB.defaultBlockState() : Blocks.AIR.defaultBlockState());
        }
        s.chest(-6, f + 1, 1, Blocks.BARREL.defaultBlockState().setValue(BlockStateProperties.FACING, s.to), "fisher");
        s.set(-6, f + 1, -1, Blocks.CRAFTING_TABLE.defaultBlockState());
        s.set(-4, f + 1, -1, Blocks.ORANGE_CARPET.defaultBlockState());
        s.set(-5, f + 1, -1, Blocks.ORANGE_CARPET.defaultBlockState());
        s.set(-2, f + 1, 1, Blocks.DECORATED_POT.defaultBlockState());
        trodden(s, -5, 4, 2.5);
    }

    private static BlockState mud(RandomSource rnd) {
        int k = rnd.nextInt(10);
        return (k < 8 ? Blocks.PACKED_MUD : Blocks.MUD_BRICKS).defaultBlockState();
    }

    /** Two boards wide, longer or shorter, with a platform to one side at its end and piles of unequal height. */
    private static void jetty(Site s, Wood wood, int f, boolean mud) {
        BlockState low = wood.slab.defaultBlockState(), pile = wood.fence.defaultBlockState();
        int far = 5 + s.rnd.nextInt(3), side = s.rnd.nextBoolean() ? 1 : -1;
        for (int b = 0; b <= 1; b++) {
            int k = b * side;
            // One step down from the porch where it is higher.
            s.set(-1, 0, k, f == 1 ? stairs(wood.stairs, s.to.getOpposite(), false) : low);
            s.foot(-1, -1, k, Blocks.COARSE_DIRT.defaultBlockState());
            for (int a = 0; a <= far; a++) s.set(a, 0, k, low);
        }
        for (int a = far - 2; a <= far; a++) for (int b = 2; b <= 3; b++) s.set(a, 0, b * side, low);
        for (int[] p : new int[][] {{1, -1, 0}, {far - 3, 2, 1}, {far + 1, 0, 1}, {far + 1, 3, 2}, {far - 2, 4, 0}}) {
            int a = p[0], b = p[1] * side;
            for (int d = 0; d > -9; d--) {
                BlockPos at = s.at(a, d, b);
                if (d < 0 && !s.level.getFluidState(at).is(FluidTags.WATER) && s.level.getBlockState(at).isSolid()) break;
                s.set(a, d, b, pile.setValue(BlockStateProperties.WATERLOGGED, s.level.getFluidState(at).is(FluidTags.WATER)));
            }
            for (int h = 1; h <= p[2]; h++) s.set(a, h, b, wood.fence.defaultBlockState());
            if (p[2] == 2) s.set(a, 3, b, Blocks.LANTERN.defaultBlockState());
        }
        s.set(far - 1, 1, 3 * side, Blocks.BARREL.defaultBlockState().setValue(BlockStateProperties.FACING, Direction.UP));
        if (!mud) s.set(far - 2, 1, 3 * side, Blocks.COMPOSTER.defaultBlockState());
    }

    /** Whether the land falls away on all sides. */
    private static boolean hilltop(WorldGenLevel level, int cx, int cz) {
        int top = ground(level, cx, cz), lower = 0;
        for (int i = 0; i < 8; i++) {
            int x = cx + (int) Math.round(14 * Math.cos(i * Math.PI / 4)), z = cz + (int) Math.round(14 * Math.sin(i * Math.PI / 4));
            if (ground(level, x, z) <= top - 2) lower++;
        }
        return lower >= 7;
    }

    /** What is left of a watchtower, round or square: one side stands with slits in it, the other lies as rubble below. */
    private static boolean ruin(WorldGenLevel level, RandomSource rnd, int cx, int cz) {
        int[] g = span(level, cx - 5, cz - 5, cx + 5, cz + 5);
        if (g == null || g[1] - g[0] > 4) return false;
        Site s = new Site(level, rnd, cx, g[0], cz, Direction.Plane.HORIZONTAL.getRandomDirection(rnd), new ArrayList<>());
        boolean round = rnd.nextBoolean();
        double turn = rnd.nextDouble() * 2 * Math.PI, high = 6 + rnd.nextInt(4);
        for (int a = -5; a <= 5; a++) {
            for (int b = -5; b <= 5; b++) {
                double far = round ? Math.sqrt(a * a + b * b) : Math.max(Math.abs(a), Math.abs(b)) + (Math.abs(a) == Math.abs(b) ? 0.2 : 0);
                BlockPos p = s.at(a, 0, b);
                int base = ground(level, p.getX(), p.getZ()) - s.y;
                // 1 in the middle of the side that stands, 0 in the middle of the one that fell.
                double stands = 0.5 + 0.5 * Math.cos(Math.atan2(b, a) - turn), rough = Surface.blob(0x7C31L, p.getX() / 1.7, p.getZ() / 1.7) - 0.5;
                boolean wall = round ? far > 3.4 && far <= 4.5 : far >= 3.9 && far < 4.5;
                if (wall) {
                    int tall = (int) Math.round(high * Math.pow(stands, 1.4) + 6 * rough);
                    boolean slit = stands > 0.75 && (a == 0 || b == 0);
                    if (tall > 0) s.foot(a, base, b, masonry(rnd, true));
                    for (int h = 1; h <= tall; h++) {
                        if (slit && (h == 3 || h == 4) && h < tall - 1) continue;
                        // The last block is broken.
                        BlockState last = rnd.nextInt(3) == 0 ? Blocks.COBBLESTONE_WALL.defaultBlockState() : rnd.nextBoolean() ? Blocks.STONE_BRICK_SLAB.defaultBlockState()
                                : stairs(Blocks.STONE_BRICK_STAIRS, Direction.Plane.HORIZONTAL.getRandomDirection(rnd), false);
                        s.set(a, base + h, b, h == tall && tall > 1 ? last : masonry(rnd, h < 3));
                    }
                } else if (far < 3.9) {
                    // Rubble, a heap against the fallen side, and grass that came back.
                    int heap = (int) Math.round(2.2 * (1 - stands) * far / 3.5 + rough);
                    if (rnd.nextInt(3) > 0) level.setBlock(p.atY(s.y + base), (rnd.nextInt(3) == 0 ? Blocks.GRAVEL : rnd.nextBoolean() ? Blocks.MOSSY_COBBLESTONE : Blocks.COARSE_DIRT).defaultBlockState(), SET);
                    clear(s, a, base + 1, b);
                    for (int h = 1; h <= heap; h++) s.set(a, base + h, b, h == heap && rnd.nextInt(3) == 0 ? Blocks.MOSSY_COBBLESTONE_SLAB.defaultBlockState() : masonry(rnd, true));
                } else if (stands < 0.45 && rnd.nextInt(3) == 0 && natural(level, p.atY(s.y + base))) {
                    clear(s, a, base + 1, b);
                    s.set(a, base + 1, b, rnd.nextBoolean() ? Blocks.MOSSY_COBBLESTONE_SLAB.defaultBlockState() : masonry(rnd, true));
                }
            }
        }
        // Under the wall that still stands: a chest, and the stubs of a floor above it.
        int ca = (int) Math.round(2 * Math.cos(turn)), cb = (int) Math.round(2 * Math.sin(turn));
        BlockPos in = s.at(ca, 0, cb);
        int up = ground(level, in.getX(), in.getZ()) - s.y;
        s.chest(ca, up + 1, cb, Blocks.CHEST.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, s.to), "ruin");
        s.join();
        return true;
    }

    /** Flat stones laid on one another by those who came up here. */
    private static boolean cairn(WorldGenLevel level, RandomSource rnd, int cx, int cz) {
        int[] g = span(level, cx - 1, cz - 1, cx + 1, cz + 1);
        if (g == null || g[1] - g[0] > 1) return false;
        Site s = new Site(level, rnd, cx, g[1] + 1, cz, Direction.Plane.HORIZONTAL.getRandomDirection(rnd), new ArrayList<>());
        for (int a = -1; a <= 1; a++) {
            for (int b = -1; b <= 1; b++) {
                boolean corner = a != 0 && b != 0;
                if (corner && rnd.nextInt(3) == 0) continue;
                s.foot(a, -1, b, masonry(rnd, true));
                s.set(a, 0, b, corner ? Blocks.COBBLESTONE_SLAB.defaultBlockState() : a == 0 && b == 0 ? Blocks.COBBLESTONE.defaultBlockState() : stairs(rnd.nextBoolean() ? Blocks.STONE_STAIRS : Blocks.COBBLESTONE_STAIRS, side(s, a, b), false));
            }
        }
        trodden(s, 0, 0, 3.2);
        s.set(0, 1, 0, Blocks.COBBLESTONE.defaultBlockState());
        if (rnd.nextBoolean()) s.set(0, 2, 0, Blocks.ANDESITE_WALL.defaultBlockState());
        else s.set(0, 2, 0, Blocks.COBBLESTONE_SLAB.defaultBlockState());
        s.join();
        return true;
    }

    /** From a block beside the middle towards the middle. */
    private static Direction side(Site s, int a, int b) {
        return a < 0 ? s.to : a > 0 ? s.to.getOpposite() : b < 0 ? s.to.getClockWise() : s.to.getCounterClockWise();
    }

    /** A fold for sheep: a ring of dry stone that goes up and down with the meadow, with a gate and a gap where it fell. */
    private static boolean fold(WorldGenLevel level, RandomSource rnd, int cx, int cz) {
        int[] g = span(level, cx - 6, cz - 6, cx + 6, cz + 6);
        if (g == null || g[1] - g[0] > 4 || !level.getBlockState(new BlockPos(cx, ground(level, cx, cz), cz)).is(Blocks.GRASS_BLOCK)) return false;
        Site s = new Site(level, rnd, cx, g[0], cz, Direction.Plane.HORIZONTAL.getRandomDirection(rnd), new ArrayList<>());
        double ra = 4 + rnd.nextDouble() * 1.4, rb = 3.6 + rnd.nextDouble() * 1.2, gap = Math.PI * (0.5 + rnd.nextDouble());
        for (int a = -6; a <= 6; a++) {
            for (int b = -6; b <= 6; b++) {
                boolean in = inside(a, b, ra, rb);
                BlockPos p = s.at(a, 0, b);
                int base = ground(level, p.getX(), p.getZ()) - s.y;
                if (!in) continue;
                boolean edge = !inside(a - 1, b, ra, rb) || !inside(a + 1, b, ra, rb) || !inside(a, b - 1, ra, rb) || !inside(a, b + 1, ra, rb);
                clear(s, a, base + 1, b);
                if (!edge) {
                    if (rnd.nextInt(3) == 0) level.setBlock(p.atY(s.y + base), Blocks.COARSE_DIRT.defaultBlockState(), SET);
                    continue;
                }
                double off = Math.abs(Math.IEEEremainder(Math.atan2(b, a) - gap, 2 * Math.PI));
                if (off < 0.28) {
                    if (rnd.nextInt(3) == 0) s.set(a, base + 1, b, Blocks.MOSSY_COBBLESTONE_SLAB.defaultBlockState());
                } else if (a > 0 && Math.abs(b) == 1) {
                    // The posts of the gate.
                    s.set(a, base + 1, b, masonry(rnd, true));
                    s.set(a, base + 2, b, Blocks.COBBLESTONE_WALL.defaultBlockState());
                } else if (a > 0 && b == 0) {
                    s.set(a, base + 1, b, Blocks.OAK_FENCE_GATE.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, s.to).setValue(BlockStateProperties.OPEN, true));
                } else {
                    // The wall is solid stone below and uneven above.
                    s.set(a, base + 1, b, masonry(rnd, true));
                    if (rnd.nextInt(5) < 3) s.set(a, base + 2, b, (rnd.nextInt(3) == 0 ? Blocks.MOSSY_COBBLESTONE_WALL : rnd.nextBoolean() ? Blocks.COBBLESTONE_WALL : Blocks.COBBLESTONE_SLAB).defaultBlockState());
                }
            }
        }
        trodden(s, (int) Math.round(ra), 0, 3);
        BlockPos p = s.at(-2, 0, 1);
        int base = ground(level, p.getX(), p.getZ()) - s.y;
        s.set(-2, base + 1, 1, Blocks.HAY_BLOCK.defaultBlockState());
        s.join();
        return true;
    }

    private static boolean inside(int a, int b, double ra, double rb) {
        return a * a / (ra * ra) + b * b / (rb * rb) <= 1.0;
    }

    /** A ring of old stone round a deep shaft, a beam on two posts with the chain, and a jar beside it. */
    private static boolean well(WorldGenLevel level, RandomSource rnd, int cx, int cz) {
        int[] g = span(level, cx - 3, cz - 3, cx + 3, cz + 3);
        if (g == null || g[1] - g[0] > 1) return false;
        Site s = new Site(level, rnd, cx, g[1] + 1, cz, Direction.Plane.HORIZONTAL.getRandomDirection(rnd), new ArrayList<>());
        for (int a = -3; a <= 3; a++) {
            for (int b = -3; b <= 3; b++) {
                int ring = Math.max(Math.abs(a), Math.abs(b));
                for (int up = 0; up < 5; up++) clear(s, a, up, b);
                if (ring >= 2) {
                    // Paving half under the sand.
                    if (Math.abs(a) + Math.abs(b) <= 2 + rnd.nextInt(3)) {
                        BlockPos p = s.at(a, 0, b);
                        level.setBlock(p.atY(ground(level, p.getX(), p.getZ())), dry(rnd), SET);
                    }
                } else if (ring == 1) {
                    s.foot(a, -1, b, dry(rnd));
                    for (int d = -1; d >= -8; d--) level.setBlock(s.at(a, d, b), dry(rnd), SET);
                    boolean corner = a != 0 && b != 0;
                    s.set(a, 0, b, corner && rnd.nextInt(4) == 0 ? Blocks.SANDSTONE_SLAB.defaultBlockState() : b == 0 && a > 0 ? stairs(Blocks.SANDSTONE_STAIRS, side(s, a, b), false) : dry(rnd));
                } else {
                    for (int d = 0; d >= -7; d--) level.setBlock(s.at(0, d, 0), d > -5 ? Blocks.AIR.defaultBlockState() : Blocks.WATER.defaultBlockState(), SET);
                    level.setBlock(s.at(0, -8, 0), dry(rnd), SET);
                }
            }
        }
        trodden(s, 2, 0, 3.4);
        for (int b = -1; b <= 1; b += 2) for (int up = 1; up < 3; up++) s.set(0, up, b, Blocks.SANDSTONE_WALL.defaultBlockState());
        for (int b = -1; b <= 1; b++) s.set(0, 3, b, (b == 0 ? Blocks.SPRUCE_PLANKS : Blocks.SPRUCE_SLAB).defaultBlockState());
        for (int up = 2; up >= -1; up--) s.set(0, up, 0, Blocks.CHAIN.defaultBlockState());
        BlockPos t = s.at(2, 0, 2);
        level.setBlock(t.atY(ground(level, t.getX(), t.getZ()) + 1), Blocks.DECORATED_POT.defaultBlockState(), SET);
        s.join();
        return true;
    }

    private static BlockState dry(RandomSource rnd) {
        int k = rnd.nextInt(10);
        return (k < 5 ? Blocks.SANDSTONE : k < 8 ? Blocks.SMOOTH_SANDSTONE : Blocks.CUT_SANDSTONE).defaultBlockState();
    }
}
