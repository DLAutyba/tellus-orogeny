package dev.tellus.world;

import java.util.BitSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.BulkSectionAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.feature.OreFeature;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.structure.templatesystem.AlwaysTrueTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockMatchTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockStateMatchTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.TagMatchTest;

/**
 * The game's ore vein, block for block the same, in about three quarters of the time. The game asks for every single block whether
 * its chunk may be written, which part of the chunk it is in and whether the stone there can hold the ore; here that is
 * asked once for each part of a chunk, and once for a kind of stone. Ores were a sixth of all the work on a chunk.
 */
final class QuickOre extends OreFeature {
    static final QuickOre ORE = new QuickOre();
    /** Tests that answer by the block alone, without chance. */
    private static final Set<Class<?>> BY_BLOCK = Set.of(TagMatchTest.class, BlockMatchTest.class, BlockStateMatchTest.class, AlwaysTrueTest.class);

    private QuickOre() {
        super(OreConfiguration.CODEC);
    }

    private static boolean plain(WorldGenLevel level, OreConfiguration config) {
        if (!(level instanceof WorldGenRegion region) || config.targetStates.size() > 31 || config.size > 64) return false;
        for (OreConfiguration.TargetBlockState t : config.targetStates) if (!BY_BLOCK.contains(t.target.getClass())) return false;
        ChunkPos c = region.getCenter();
        return !region.getChunk(c.x, c.z).isUpgrading();
    }

    @Override
    protected boolean doPlace(WorldGenLevel level, RandomSource random, OreConfiguration config, double minX, double maxX, double minZ, double maxZ, double minY, double maxY,
                              int x, int y, int z, int width, int height) {
        if (!plain(level, config)) return super.doPlace(level, random, config, minX, maxX, minZ, maxZ, minY, maxY, x, y, z, width, height);
        double[] ball = balls(random, config.size, minX, maxX, minZ, maxZ, minY, maxY);
        List<OreConfiguration.TargetBlockState> targets = config.targetStates;
        BitSet seen = new BitSet(width * height * width);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        // The parts of the chunks (16 x 16 x 16) this vein has touched: a vein is never as wide as four of them.
        LevelChunkSection[] parts = new LevelChunkSection[64];
        long known = 0;
        BlockState last = null;
        int fits = 0;
        boolean placed = false;
        try (BulkSectionAccess sections = new BulkSectionAccess(level)) {
            for (int b = 0; b < ball.length; b += 4) {
                double r = ball[b + 3];
                if (r < 0.0) continue;
                double cx = ball[b], cy = ball[b + 1], cz = ball[b + 2];
                int x0 = Math.max(Mth.floor(cx - r), x), y0 = Math.max(Mth.floor(cy - r), y), z0 = Math.max(Mth.floor(cz - r), z);
                int x1 = Math.max(Mth.floor(cx + r), x0), y1 = Math.max(Mth.floor(cy + r), y0), z1 = Math.max(Mth.floor(cz + r), z0);
                for (int px = x0; px <= x1; px++) {
                    double dx = (px + 0.5 - cx) / r;
                    dx *= dx;
                    if (!(dx < 1.0)) continue;
                    for (int py = y0; py <= y1; py++) {
                        double dy = (py + 0.5 - cy) / r;
                        dy = dx + dy * dy;
                        if (!(dy < 1.0) || level.isOutsideBuildHeight(py)) continue;
                        int row = ((px - x) * height + py - y) * width - z, part = Integer.MIN_VALUE;
                        LevelChunkSection section = null;
                        // (The balls overlap: only the ends of the row are measured, and what an earlier ball took is jumped over.)
                        int from = z0, to = z1;
                        while (from <= to && !(dy + square((from + 0.5 - cz) / r) < 1.0)) from++;
                        while (to >= from && !(dy + square((to + 0.5 - cz) / r) < 1.0)) to--;
                        for (int pz = seen.nextClearBit(row + from) - row; pz <= to; pz = seen.nextClearBit(row + pz + 1) - row) {
                            seen.set(row + pz);
                            pos.set(px, py, pz);
                            if (pz >> 4 != part) {
                                part = pz >> 4;
                                int p = px >> 4 & 3 | (part & 3) << 2 | (py >> 4 & 3) << 4;
                                if ((known & 1L << p) == 0) {
                                    known |= 1L << p;
                                    parts[p] = level.ensureCanWrite(pos) ? sections.getSection(pos) : null;
                                }
                                section = parts[p];
                            }
                            if (section == null) continue;
                            BlockState here = section.getBlockState(px & 15, py & 15, pz & 15);
                            if (here != last) {
                                last = here;
                                fits = 0;
                                for (int t = 0; t < targets.size(); t++) if (targets.get(t).target.test(here, random)) fits |= 1 << t;
                            }
                            for (int left = fits; left != 0; left &= left - 1) {
                                if (shouldSkipAirCheck(random, config.discardChanceOnAirExposure) || !isAdjacentToAir(sections::getBlockState, pos)) {
                                    section.setBlockState(px & 15, py & 15, pz & 15, targets.get(Integer.numberOfTrailingZeros(left)).state, false);
                                    placed = true;
                                    break;
                                }
                            }
                        }
                    }
                }
            }
        }
        return placed;
    }

    private static double square(double a) {
        return a * a;
    }

    /** The balls a vein is made of (x, y, z, radius); one that lies within another gets a radius below nought. */
    private static double[] balls(RandomSource random, int size, double minX, double maxX, double minZ, double maxZ, double minY, double maxY) {
        double[] ball = new double[size * 4];
        for (int i = 0; i < size; i++) {
            float along = (float) i / (float) size;
            ball[i * 4] = Mth.lerp((double) along, minX, maxX);
            ball[i * 4 + 1] = Mth.lerp((double) along, minY, maxY);
            ball[i * 4 + 2] = Mth.lerp((double) along, minZ, maxZ);
            double thick = random.nextDouble() * (double) size / 16.0;
            ball[i * 4 + 3] = ((double) (Mth.sin((float) Math.PI * along) + 1.0F) * thick + 1.0) / 2.0;
        }
        for (int a = 0; a < ball.length - 4; a += 4) {
            for (int b = a + 4; b < ball.length && ball[a + 3] > 0.0; b += 4) {
                if (ball[b + 3] <= 0.0) continue;
                double dx = ball[a] - ball[b], dy = ball[a + 1] - ball[b + 1], dz = ball[a + 2] - ball[b + 2], dr = ball[a + 3] - ball[b + 3];
                if (dr * dr > dx * dx + dy * dy + dz * dz) ball[(dr > 0.0 ? b : a) + 3] = -1.0;
            }
        }
        return ball;
    }
}
