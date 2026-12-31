package dev.tellus.feature;

import dev.tellus.engine.EngineSettings;
import dev.tellus.engine.Hash;
import dev.tellus.world.TellusChunkGenerator;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;

/**
 * Rock on the floor of the sea: boulders in groups, low reefs of bare stone, now and then a tall crag, and very rarely a small
 * cave in a steep side, sometimes with air under its roof. Rock is only put where there is water, and a cave is only cut into
 * whole rock, so that it never meets the caves of the land and never floods them.
 */
public final class SeaRocksFeature extends Feature<NoneFeatureConfiguration> {
    private static final int SEA = EngineSettings.SEA_LEVEL;
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();

    public SeaRocksFeature() {
        super(NoneFeatureConfiguration.CODEC);
    }

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> ctx) {
        if (!(ctx.chunkGenerator() instanceof TellusChunkGenerator)) return false;
        WorldGenLevel level = ctx.level();
        RandomSource rnd = ctx.random();
        long seed = level.getSeed();
        int x0 = ctx.origin().getX() & ~15, z0 = ctx.origin().getZ() & ~15;
        boolean any = false;
        // Boulders lie in fields, with bare floor between the fields.
        double field = AgedTreeFeature.soft(seed ^ 0x5EA1L, x0 / 90.0, z0 / 90.0);
        int boulders = field > 0.52 ? rnd.nextInt(4) : rnd.nextInt(12) == 0 ? 1 : 0;
        for (int i = 0; i < boulders; i++) any |= lump(level, rnd, x0 + rnd.nextInt(16), z0 + rnd.nextInt(16), 1 + 1.7 * rnd.nextDouble(), 0.9, 4);
        double reef = AgedTreeFeature.soft(seed ^ 0x5EA2L, x0 / 120.0, z0 / 120.0);
        if (reef > 0.62) {
            // A low reef: ribs of rock beside each other, all of them the same way.
            double turn = Math.PI * AgedTreeFeature.soft(seed ^ 0x5EA3L, x0 / 300.0, z0 / 300.0);
            for (int i = 0; i < 2; i++) {
                double x = x0 + rnd.nextInt(16), z = z0 + rnd.nextInt(16);
                for (int k = -2; k <= 2; k++) {
                    any |= lump(level, rnd, (int) (x + 3.2 * k * Math.cos(turn)), (int) (z + 3.2 * k * Math.sin(turn)), 1.8 + 1.5 * rnd.nextDouble(), 0.8 + 0.5 * rnd.nextDouble(), 6);
                }
            }
        }
        if (rnd.nextInt(reef > 0.55 ? 14 : 60) == 0) any |= crag(level, rnd, x0 + 8, z0 + 8);
        // At most one cave in a square of eight chunks, and never at its edge: two close to each other ran into one another.
        int cx = x0 >> 4, cz = z0 >> 4;
        long pick = Hash.cell(seed ^ 0x5EA5L, cx >> 3, cz >> 3);
        if ((cx & 7) == 1 + (int) ((pick >>> 8) % 6) && (cz & 7) == 1 + (int) ((pick >>> 24) % 6)) {
            for (int i = 0; i < 24; i++) if (cave(level, rnd, x0 + 4 + rnd.nextInt(8), z0 + 4 + rnd.nextInt(8))) return true;
        }
        return any;
    }

    private static int floor(WorldGenLevel level, int x, int z) {
        return level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z);
    }

    /** What a rock is made of: one kind, with a few patches of another, and weed on its top. */
    private static BlockState stone(int kind, double patch, boolean top) {
        if (top && patch > 0.5) return Blocks.MOSSY_COBBLESTONE.defaultBlockState();
        if (patch < 0.3) return Blocks.COBBLESTONE.defaultBlockState();
        return (kind == 0 ? Blocks.ANDESITE : kind == 1 ? Blocks.TUFF : Blocks.STONE).defaultBlockState();
    }

    /** A rounded rock, half in the ground; it stays at least {@code under} blocks under the sea. */
    private static boolean lump(WorldGenLevel level, RandomSource rnd, int x, int z, double r, double high, int under) {
        int y = floor(level, x, z), kind = rnd.nextInt(3), reach = (int) Math.ceil(r * 1.25);
        if (y + r * high > SEA - under) return false;
        long salt = rnd.nextLong();
        double sx = 0.8 + 0.4 * rnd.nextDouble(), sz = 0.8 + 0.4 * rnd.nextDouble();
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        boolean any = false;
        for (int dx = -reach; dx <= reach; dx++) for (int dz = -reach; dz <= reach; dz++) for (int dy = -reach - 1; dy <= reach; dy++) {
            double patch = AgedTreeFeature.soft(salt + dy / 2, (x + dx) / 2.3, (z + dz) / 2.3);
            double d = Math.sqrt(dx * dx / (sx * sx) + dz * dz / (sz * sz) + dy * dy / (high * high)) / r + 0.35 * (patch - 0.5);
            if (d > 1 || !level.getBlockState(at.set(x + dx, y + dy, z + dz)).is(Blocks.WATER)) continue;
            level.setBlock(at, stone(kind, patch, dy > 0.4 * r), Block.UPDATE_CLIENTS);
            any = true;
        }
        return any;
    }

    /** A tall crag in deep water: steep, with ledges, thinner towards its top and leaning a little. */
    private static boolean crag(WorldGenLevel level, RandomSource rnd, int x, int z) {
        int y = floor(level, x, z), room = SEA - 7 - y;
        if (room < 12) return false;
        int high = Math.min(room, 9 + rnd.nextInt(16)), kind = rnd.nextInt(3);
        double r = 3 + 0.14 * high + 1.5 * rnd.nextDouble(), leanX = 0.2 * (rnd.nextDouble() - 0.5), leanZ = 0.2 * (rnd.nextDouble() - 0.5);
        long salt = rnd.nextLong();
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (int h = -6; h <= high; h++) {
            double up = Math.max(0, h / (double) high);
            // (Ledges: every few blocks it draws in at once.)
            double wide = r * (1 - 0.72 * Math.floor(up * high / 4) * 4 / high) * (h == high ? 0.6 : 1);
            int reach = (int) Math.ceil(wide * 1.3);
            for (int dx = -reach; dx <= reach; dx++) for (int dz = -reach; dz <= reach; dz++) {
                double turn = Math.atan2(dz, dx), rough = AgedTreeFeature.soft(salt, 3 + 2.2 * Math.cos(turn) + h / 9.0, 3 + 2.2 * Math.sin(turn));
                if (Math.hypot(dx, dz) > wide * (0.65 + 0.7 * rough)) continue;
                at.set((int) (x + dx + leanX * h), y + h, (int) (z + dz + leanZ * h));
                if (!level.getBlockState(at).is(Blocks.WATER)) continue;
                level.setBlock(at, stone(kind, AgedTreeFeature.soft(salt + 7 + h / 3, at.getX() / 3.1, at.getZ() / 3.1), h % 4 == 3 || h == high), Block.UPDATE_CLIENTS);
            }
        }
        return true;
    }

    /** Whole rock or soil. (What caves may be cut through counts for the game as well where it is water.) */
    private static boolean whole(BlockState s) {
        return s.getFluidState().isEmpty() && (s.is(BlockTags.BASE_STONE_OVERWORLD) || s.is(BlockTags.DIRT) || s.is(BlockTags.SAND) || s.is(Blocks.GRAVEL) || s.is(Blocks.CLAY)
                || s.is(Blocks.COBBLESTONE) || s.is(Blocks.SANDSTONE) || s.is(Blocks.CALCITE) || s.is(BlockTags.OVERWORLD_CARVER_REPLACEABLES));
    }

    /** A passage into a steep side and a small hall at its end. Only where all the rock around is whole. */
    private static boolean cave(WorldGenLevel level, RandomSource rnd, int x, int z) {
        int y = floor(level, x, z);
        if (y > SEA - 9) return false;
        // Into the hill: where the floor rises most within a dozen blocks.
        int best = 0;
        double dirX = 0, dirZ = 0;
        for (int k = 0; k < 8; k++) {
            double a = k * Math.PI / 4;
            int rise = floor(level, x + (int) Math.round(12 * Math.cos(a)), z + (int) Math.round(12 * Math.sin(a))) - y;
            if (rise > best) {
                best = rise;
                dirX = Math.cos(a);
                dirZ = Math.sin(a);
            }
        }
        if (best < 9) return false;
        int length = 11 + rnd.nextInt(3), hall = y + 3;
        double sway = 0.3 * (rnd.nextDouble() - 0.5), wide = 3.1 + 0.9 * rnd.nextDouble();
        boolean air = rnd.nextInt(5) < 3;
        Map<BlockPos, Integer> cells = new HashMap<>();
        double px = x, pz = z;
        for (int i = -1; i <= length; i++) {
            double r = i == length ? wide : 1.7 + 0.5 * rnd.nextDouble(), py = y + 1.5 + 1.5 * Math.max(0, i) / length;
            px = x + dirX * i - dirZ * sway * i * i / length;
            pz = z + dirZ * i + dirX * sway * i * i / length;
            int reach = (int) Math.ceil(r);
            for (int dx = -reach; dx <= reach; dx++) for (int dy = -reach; dy <= reach; dy++) for (int dz = -reach; dz <= reach; dz++) {
                // (Its floor is level.)
                if (dx * dx + dz * dz + dy * dy * (i == length ? 1.3 : 1) > r * r || py + dy < y) continue;
                cells.merge(BlockPos.containing(px + dx, py + dy, pz + dz), i, Math::max);
            }
        }
        // Nothing hollow near it, two blocks around: only whole rock, or the sea itself, which fills the passage anyway.
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (BlockPos p : cells.keySet()) {
            for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) for (int dy = -2; dy <= 2; dy++) {
                BlockState there = level.getBlockState(at.setWithOffset(p, dx, dy, dz));
                if (!there.is(Blocks.WATER) && !whole(there)) return false;
            }
        }
        // And a roof over the hall, or it is a pit.
        for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) for (int up = 1; up <= 2; up++) {
            if (!whole(level.getBlockState(at.set((int) Math.floor(px) + dx, y + 3 + (int) wide + up, (int) Math.floor(pz) + dz)))) return false;
        }
        // The pocket of air lies over the water of the hall, higher than the passage: water does not climb.
        int passage = y;
        for (Map.Entry<BlockPos, Integer> cell : cells.entrySet()) if (cell.getValue() < length) passage = Math.max(passage, cell.getKey().getY());
        int line = Math.max(hall, passage);
        // (Rock or more air on every side of it, or the sea would run in.)
        for (BlockPos p : cells.keySet()) {
            if (p.getY() <= line) continue;
            for (Direction d : Direction.values()) if (d != Direction.DOWN && !cells.containsKey(at.setWithOffset(p, d)) && !whole(level.getBlockState(at))) air = false;
        }
        for (BlockPos p : cells.keySet()) {
            // (Sand over it would fall in.)
            for (int up = 1; up <= 3; up++) {
                BlockState roof = level.getBlockState(at.setWithOffset(p, 0, up, 0));
                if (!cells.containsKey(at) && (roof.is(BlockTags.SAND) || roof.is(Blocks.GRAVEL))) level.setBlock(at, Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
            }
        }
        for (BlockPos p : cells.keySet()) level.setBlock(p, air && p.getY() > line ? Blocks.CAVE_AIR.defaultBlockState() : WATER, Block.UPDATE_CLIENTS);
        for (Map.Entry<BlockPos, Integer> cell : cells.entrySet()) {
            BlockPos p = cell.getKey();
            BlockPos below = p.below();
            // (Only where there is a floor: before the mouth single blocks of gravel hung in the water.)
            if (!cells.containsKey(below) && level.getBlockState(p).is(Blocks.WATER) && whole(level.getBlockState(below)) && whole(level.getBlockState(at.setWithOffset(below, Direction.DOWN)))) {
                double soft = AgedTreeFeature.soft(level.getSeed() ^ 0x5EA4L, p.getX() / 4.0, p.getZ() / 4.0);
                level.setBlock(below, (soft < 0.35 ? Blocks.CLAY : soft < 0.6 ? Blocks.GRAVEL : soft < 0.75 ? Blocks.MOSS_BLOCK : Blocks.STONE).defaultBlockState(), Block.UPDATE_CLIENTS);
                if (rnd.nextInt(9) == 0) level.setBlock(p, Blocks.SEA_PICKLE.defaultBlockState().setValue(net.minecraft.world.level.block.SeaPickleBlock.PICKLES, 1 + rnd.nextInt(3)), Block.UPDATE_CLIENTS);
                else if (rnd.nextInt(4) == 0) level.setBlock(p, Blocks.SEAGRASS.defaultBlockState(), Block.UPDATE_CLIENTS);
            } else if (level.getBlockState(p).is(Blocks.CAVE_AIR) && rnd.nextInt(4) == 0) {
                for (Direction d : Direction.values()) {
                    if (cells.containsKey(p.relative(d)) || !level.getBlockState(p.relative(d)).isFaceSturdy(level, p.relative(d), d.getOpposite())) continue;
                    level.setBlock(p, Blocks.GLOW_LICHEN.defaultBlockState().setValue(MultifaceBlock.getFaceProperty(d), true), Block.UPDATE_CLIENTS);
                    break;
                }
            }
        }
        return true;
    }
}
