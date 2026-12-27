package dev.tellus.feature;

import dev.tellus.block.BranchBlock;
import dev.tellus.block.Branches;
import dev.tellus.engine.Surface;
import dev.tellus.world.TellusChunkGenerator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.SweetBerryBushBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;

/**
 * What lies and grows on the ground of woods and meadows away from the water, one chunk at a time: fallen trunks and
 * broken stumps, boulders of the rock below, drifts of one kind of flower, berry bushes and mushrooms. A wood has a
 * character for some 150 blocks (old, full of berries or flowers, stony), so that not all of it is everywhere.
 */
public final class SmallThingsFeature extends Feature<NoneFeatureConfiguration> {
    /** As trees are set: without waking the blocks around. */
    private static final int SET = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;

    private enum Mood { OLD, BERRIES, PLAIN, STONY }

    public SmallThingsFeature() {
        super(NoneFeatureConfiguration.CODEC);
    }

    private static Mood mood(int x, int z) {
        double u = 0.7 * Surface.blob(0x5B11L, x / 150.0, z / 150.0) + 0.3 * Surface.blob(0x5B12L, x / 60.0, z / 60.0);
        return u < 0.4 ? Mood.OLD : u < 0.48 ? Mood.BERRIES : u < 0.6 ? Mood.PLAIN : Mood.STONY;
    }

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> ctx) {
        if (!(ctx.chunkGenerator() instanceof TellusChunkGenerator)) return false;
        WorldGenLevel level = ctx.level();
        RandomSource rnd = ctx.random();
        int x0 = ctx.origin().getX(), z0 = ctx.origin().getZ();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        Holder<Biome> biome = level.getBiome(pos.set(x0 + 8, ground(level, x0 + 8, z0 + 8), z0 + 8));
        if (biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_BEACH) || biome.is(BiomeTags.IS_RIVER)) return false;
        boolean wood = biome.is(BiomeTags.IS_FOREST) || biome.is(BiomeTags.IS_TAIGA) || biome.is(BiomeTags.IS_JUNGLE);
        boolean fir = biome.is(BiomeTags.IS_TAIGA), cold = biome.value().coldEnoughToSnow(pos);
        Mood mood = mood(x0 + 8, z0 + 8);
        if (!cold) plants(level, rnd, x0, z0, wood, fir, mood, pos);
        if (wood) {
            double trunks = mood == Mood.OLD ? 0.32 : mood == Mood.PLAIN ? 0.12 : 0.07;
            if (rnd.nextDouble() < trunks) {
                Block log = RiversideFeature.logOf(biome);
                if (log == Blocks.OAK_LOG && rnd.nextInt(4) == 0) log = Blocks.BIRCH_LOG;
                for (int n = 0; n < 8 && !fallen(level, rnd, x0 + rnd.nextInt(16), z0 + rnd.nextInt(16), log, !cold, pos); n++) { }
            }
            if (rnd.nextDouble() < 0.4 * trunks) {
                Block log = RiversideFeature.logOf(biome);
                for (int n = 0; n < 6; n++) {
                    int x = x0 + rnd.nextInt(16), z = z0 + rnd.nextInt(16);
                    if (dry(level, x, z, 3, pos) && stump(level, rnd, new BlockPos(x, ground(level, x, z), z), log, !cold, 1 + rnd.nextInt(3))) break;
                }
            }
            if (!cold && rnd.nextInt(mood == Mood.OLD ? 45 : 140) == 0) ring(level, rnd, x0 + 8, z0 + 8, pos);
        }
        double stones = (wood ? 1 : 0.35) * (mood == Mood.STONY ? 0.3 : 0.035);
        if (rnd.nextDouble() < stones) boulders(level, rnd, x0 + rnd.nextInt(16), z0 + rnd.nextInt(16), !cold, pos);
        return true;
    }

    // ---- plants

    /** Flowers in drifts of one kind, thick in the middle and thin at the rim, and berry bushes in groups. */
    private static void plants(WorldGenLevel level, RandomSource rnd, int x0, int z0, boolean wood, boolean fir, Mood mood, BlockPos.MutableBlockPos pos) {
        for (int k = 0; k < 256; k++) {
            int x = x0 + (k & 15), z = z0 + (k >> 4);
            double drift = 0.72 * Surface.blob(0x5B13L, x / 34.0, z / 34.0) + 0.28 * Surface.blob(0x5B14L, x / 9.0, z / 9.0);
            if (drift < 0.68) continue;
            // (Full in the middle, a flower here and there at the rim.)
            double full = Math.min(1, (drift - 0.68) / 0.1);
            boolean berries = fir ? mood == Mood.BERRIES || mood == Mood.OLD : wood && mood == Mood.BERRIES;
            if (rnd.nextDouble() > full * (berries ? 0.2 : wood ? 0.34 : 0.48)) continue;
            int y = ground(level, x, z);
            if (!level.getBlockState(pos.set(x, y - 1, z)).is(Blocks.GRASS_BLOCK) && !level.getBlockState(pos).is(Blocks.PODZOL)) continue;
            if (!RiversideFeature.free(level, pos.set(x, y, z)) || !dry(level, x, z, 4, pos)) continue;
            BlockState plant;
            if (berries) plant = Blocks.SWEET_BERRY_BUSH.defaultBlockState().setValue(SweetBerryBushBlock.AGE, 2 + rnd.nextInt(2));
            else {
                // One kind for a whole stretch of country, and a second one scattered among it.
                double which = Surface.blob(0x5B15L, x / 120.0, z / 120.0);
                boolean other = rnd.nextInt(6) == 0;
                if (fir) plant = (other ? Blocks.LILY_OF_THE_VALLEY : Blocks.FERN).defaultBlockState();
                else if (wood) plant = (which < 0.5 ^ other ? Blocks.LILY_OF_THE_VALLEY : Blocks.AZURE_BLUET).defaultBlockState();
                else plant = (which < 0.33 ? other ? Blocks.OXEYE_DAISY : Blocks.CORNFLOWER : which < 0.5 ? other ? Blocks.CORNFLOWER : Blocks.POPPY
                        : which < 0.67 ? other ? Blocks.ALLIUM : Blocks.OXEYE_DAISY : other ? Blocks.OXEYE_DAISY : Blocks.DANDELION).defaultBlockState();
            }
            put(level, pos.set(x, y, z), plant);
        }
    }

    /** A ring of mushrooms, open in one or two places. */
    private static void ring(WorldGenLevel level, RandomSource rnd, int x, int z, BlockPos.MutableBlockPos pos) {
        double r = 2 + rnd.nextDouble();
        BlockState cap = (rnd.nextInt(3) == 0 ? Blocks.RED_MUSHROOM : Blocks.BROWN_MUSHROOM).defaultBlockState();
        int y = ground(level, x, z);
        for (int dz = -3; dz <= 3; dz++) for (int dx = -3; dx <= 3; dx++) {
            if (Math.abs(Math.sqrt(dx * dx + dz * dz) - r) > 0.5 || rnd.nextInt(5) == 0) continue;
            int g = ground(level, x + dx, z + dz);
            if (Math.abs(g - y) <= 1) mushroom(level, pos.set(x + dx, g, z + dz), cap);
        }
    }

    /** A mushroom, where it is dark enough for it: under leaves, on soil. */
    private static void mushroom(WorldGenLevel level, BlockPos.MutableBlockPos at, BlockState cap) {
        if (!RiversideFeature.free(level, at) || level.getHeight(Heightmap.Types.MOTION_BLOCKING, at.getX(), at.getZ()) < at.getY() + 3) return;
        at.move(Direction.DOWN);
        boolean soil = level.getBlockState(at).is(BlockTags.DIRT);
        at.move(Direction.UP);
        if (soil) put(level, at, cap);
    }

    // ---- wood

    /**
     * A tree that fell: the broken stump, a gap, and the trunk, which gets thinner towards its top and carries the stub
     * of an arm. It lies on the ground with nearly all its length and not where it would roll away.
     */
    private static boolean fallen(WorldGenLevel level, RandomSource rnd, int x, int z, Block log, boolean moss, BlockPos.MutableBlockPos pos) {
        Direction dir = Direction.Plane.HORIZONTAL.getRandomDirection(rnd), side = dir.getClockWise();
        int y = ground(level, x, z), length = 5 + rnd.nextInt(5), hanging = 0, left = 0, right = 0;
        for (int n = 0; n < length; n++) {
            int px = x + n * dir.getStepX(), pz = z + n * dir.getStepZ();
            if (!RiversideFeature.free(level, pos.set(px, y, pz)) || !dry(level, px, pz, 3, pos)) length = n;
            else if (!RiversideFeature.firm(level, pos.set(px, y - 1, pz)) && (n == 0 || ++hanging > 1)) length = n;
        }
        while (length >= 5 && !RiversideFeature.firm(level, pos.set(x + (length - 1) * dir.getStepX(), y - 1, z + (length - 1) * dir.getStepZ()))) length--;
        if (length < 5) return false;
        // (Its top does not run into a living tree.)
        for (int n = length; n < length + 2; n++) if (level.getBlockState(pos.set(x + n * dir.getStepX(), y, z + n * dir.getStepZ())).is(BlockTags.LOGS)) return false;
        if (level.getBlockState(pos.set(x - dir.getStepX(), y, z - dir.getStepZ())).is(BlockTags.LOGS)) return false;
        for (int n = 0; n < length; n++) {
            int px = x + n * dir.getStepX(), pz = z + n * dir.getStepZ();
            // (Nor against a living tree.)
            if (level.getBlockState(pos.set(px + side.getStepX(), y, pz + side.getStepZ())).is(BlockTags.LOGS) || level.getBlockState(pos.set(px - side.getStepX(), y, pz - side.getStepZ())).is(BlockTags.LOGS)) return false;
            if (!RiversideFeature.firm(level, pos.set(px + side.getStepX(), y - 1, pz + side.getStepZ()))) left++;
            if (!RiversideFeature.firm(level, pos.set(px - side.getStepX(), y - 1, pz - side.getStepZ()))) right++;
        }
        if (2 * Math.max(left, right) > length) return false;
        // (One by itself: two or three beside each other looked like a timber yard.)
        for (int b = -10; b <= 10; b++) for (int a = -10; a <= 10; a++) for (int h = -1; h <= 1; h++) {
            BlockState s = level.getBlockState(pos.set(x + a, y + h, z + b));
            if (s.hasProperty(RotatedPillarBlock.AXIS) && s.is(BlockTags.LOGS) && s.getValue(RotatedPillarBlock.AXIS) != Direction.Axis.Y) return false;
        }
        BlockState whole = log.defaultBlockState().setValue(RotatedPillarBlock.AXIS, dir.getAxis());
        BlockPos[] thin = new BlockPos[4];
        int thins = 0;
        for (int n = 0; n < length; n++) {
            pos.set(x + n * dir.getStepX(), y, z + n * dir.getStepZ());
            int over = n - (length - 3);
            BlockPos at = pos.immutable();
            put(level, pos, n == 0 ? RiversideFeature.barkOf(log) : over < 0 ? whole : Branches.of(log, 1 + over));
            if (over >= 0) thin[thins++] = at;
            pos.set(at).move(Direction.UP);
            if (over < 0 && moss && level.isEmptyBlock(pos) && Surface.blob(0x5B16L, pos.getX() / 3.0, pos.getZ() / 3.0) > 0.45) put(level, pos, Blocks.MOSS_CARPET.defaultBlockState());
        }
        // The stub of an arm that points up or lies beside it.
        BlockPos arm = thin[0].relative(rnd.nextBoolean() ? Direction.UP : rnd.nextBoolean() ? side : side.getOpposite());
        if (RiversideFeature.free(level, arm)) {
            put(level, pos.set(arm), Branches.of(log, 5));
            thin[thins++] = arm;
        }
        for (int n = 0; n < thins; n++) {
            BlockState s = level.getBlockState(thin[n]);
            if (s.getBlock() instanceof BranchBlock) level.setBlock(thin[n], BranchBlock.joined(s, level, thin[n]), SET);
        }
        int sx = x - 2 * dir.getStepX(), sz = z - 2 * dir.getStepZ(), sy = ground(level, sx, sz);
        if (Math.abs(sy - y) <= 1) stump(level, rnd, new BlockPos(sx, sy, sz), log, moss, 1);
        // Mushrooms along one side of it.
        BlockState cap = (rnd.nextInt(3) == 0 ? Blocks.RED_MUSHROOM : Blocks.BROWN_MUSHROOM).defaultBlockState();
        int many = moss ? rnd.nextInt(4) : 0, way = rnd.nextBoolean() ? 1 : -1;
        for (int n = 0; n < many; n++) {
            int k = rnd.nextInt(length), px = x + k * dir.getStepX() + way * side.getStepX(), pz = z + k * dir.getStepZ() + way * side.getStepZ();
            mushroom(level, pos.set(px, ground(level, px, pz), pz), cap);
        }
        return true;
    }

    /** What is left standing of a broken tree: bark all round, moss on a low one, and a tall one gets thinner upwards. */
    private static boolean stump(WorldGenLevel level, RandomSource rnd, BlockPos at, Block log, boolean moss, int high) {
        if (!RiversideFeature.soil(level, at.below())) return false;
        for (int h = 0; h <= high; h++) if (!RiversideFeature.free(level, at.above(h))) return false;
        for (Direction d : Direction.Plane.HORIZONTAL) if (level.getBlockState(at.relative(d)).is(BlockTags.LOGS)) return false;
        BlockPos.MutableBlockPos p = at.mutable();
        for (int h = 0; h < high; h++) {
            put(level, p.setY(at.getY() + h), h == 0 ? RiversideFeature.barkOf(log) : Branches.of(log, 2 * h - 1));
        }
        for (int h = 1; h < high; h++) {
            BlockState s = level.getBlockState(p.setY(at.getY() + h));
            if (s.getBlock() instanceof BranchBlock) level.setBlock(p, BranchBlock.joined(s, level, p), SET);
        }
        if (high == 1 && moss) put(level, p.setY(at.getY() + 1), Blocks.MOSS_CARPET.defaultBlockState());
        return true;
    }

    // ---- stone

    /** A large boulder and one or two smaller ones near it, of the rock that lies below. */
    private static void boulders(WorldGenLevel level, RandomSource rnd, int x, int z, boolean moss, BlockPos.MutableBlockPos pos) {
        BlockState rock = rock(level, x, z, pos);
        double r = 2.1 + 1.1 * rnd.nextDouble(), way = 2 * Math.PI * rnd.nextDouble();
        if (!boulder(level, rnd, x, z, r, rock, moss, pos)) return;
        for (int n = rnd.nextInt(3); n > 0; n--) {
            way += 1.2 + rnd.nextDouble();
            double off = r + 3 + 2 * rnd.nextDouble();
            boulder(level, rnd, x + (int) Math.round(off * Math.cos(way)), z + (int) Math.round(off * Math.sin(way)), 1.5 + 0.4 * rnd.nextDouble(), rock, moss, pos);
        }
    }

    /** The first rock under the soil. */
    private static BlockState rock(WorldGenLevel level, int x, int z, BlockPos.MutableBlockPos pos) {
        pos.set(x, ground(level, x, z) - 1, z);
        for (int n = 0; n < 12; n++, pos.move(Direction.DOWN)) {
            BlockState s = level.getBlockState(pos);
            if (s.is(BlockTags.BASE_STONE_OVERWORLD) && !s.is(Blocks.DEEPSLATE)) return s;
        }
        return Blocks.STONE.defaultBlockState();
    }

    /** One boulder: low and round, longer than wide, half in the ground, with moss on its top. */
    private static boolean boulder(WorldGenLevel level, RandomSource rnd, int x, int z, double r, BlockState rock, boolean moss, BlockPos.MutableBlockPos pos) {
        int y = ground(level, x, z), reach = (int) Math.ceil(1.3 * r);
        if (!RiversideFeature.soil(level, pos.set(x, y - 1, z)) || !dry(level, x, z, reach + 3, pos)) return false;
        for (int dz = -reach; dz <= reach; dz++) for (int dx = -reach; dx <= reach; dx++) {
            // (Not on the lip of a step, where it hung over, and not round the foot of a tree.)
            if (Math.abs(ground(level, x + dx, z + dz) - y) > (r < 2 ? 1 : 2) || level.getBlockState(pos.set(x + dx, y + 1, z + dz)).is(BlockTags.LOGS)) return false;
        }
        double turn = Math.PI * rnd.nextDouble(), cos = Math.cos(turn), sin = Math.sin(turn), high = 0.9 * r;
        int peak = y - 1 + (int) Math.round(high);
        for (int dz = -reach; dz <= reach; dz++) for (int dx = -reach; dx <= reach; dx++) {
            double a = (dx * cos + dz * sin) / 1.2, b = (dz * cos - dx * sin) / 0.9;
            double rim = r * (0.88 + 0.24 * Surface.blob(0x5B17L, (x + dx) / 2.3, (z + dz) / 2.3));
            double in = 1 - (a * a + b * b) / (rim * rim);
            if (in <= 0) continue;
            int top = y - 1 + (int) Math.round(high * Math.sqrt(in)), g = ground(level, x + dx, z + dz);
            if (top < g) continue;
            boolean any = false;
            for (int h = Math.min(g - 1, y - 1); h <= top; h++) {
                pos.set(x + dx, h, z + dz);
                if (!RiversideFeature.free(level, pos) && !RiversideFeature.soil(level, pos)) continue;
                boolean green = moss && rock.is(Blocks.STONE) && h == top && Surface.blob(0x5B18L, (x + dx) / 2.6, (z + dz) / 2.6) > 0.42;
                put(level, pos, green ? Blocks.MOSSY_COBBLESTONE.defaultBlockState() : rock);
                any = true;
            }
            pos.set(x + dx, top + 1, z + dz);
            if (any && RiversideFeature.free(level, pos)) {
                // (On the crown only: on low stones it was a green plate in the grass.)
                boolean carpet = moss && top >= peak - 1 && top > g && Surface.blob(0x5B19L, (x + dx) / 2.2, (z + dz) / 2.2) > 0.45;
                put(level, pos, (carpet ? Blocks.MOSS_CARPET : Blocks.AIR).defaultBlockState());
            }
        }
        return true;
    }

    // ---- helpers

    /** The first block over the ground as the land was made, without trees. */
    private static int ground(WorldGenLevel level, int x, int z) {
        return level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z);
    }

    /** Whether no water stands so near. */
    private static boolean dry(WorldGenLevel level, int x, int z, int far, BlockPos.MutableBlockPos pos) {
        for (int b = -far; b <= far; b += far) for (int a = -far; a <= far; a += far) {
            if (level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x + a, z + b) > ground(level, x + a, z + b)) return false;
        }
        return true;
    }

    /** Sets a block, and takes the upper half of a tall plant away with the lower one. */
    private static void put(WorldGenLevel level, BlockPos.MutableBlockPos at, BlockState s) {
        if (level.getBlockState(at).getBlock() instanceof DoublePlantBlock) {
            BlockPos up = at.above();
            if (level.getBlockState(up).getBlock() instanceof DoublePlantBlock) level.setBlock(up, Blocks.AIR.defaultBlockState(), SET);
        }
        level.setBlock(at, s, SET);
    }
}
