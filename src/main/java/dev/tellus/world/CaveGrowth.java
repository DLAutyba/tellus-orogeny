package dev.tellus.world;

import dev.tellus.engine.Hash;
import dev.tellus.engine.Surface;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CaveVines;
import net.minecraft.world.level.block.GrowingPlantHeadBlock;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.PointedDripstoneBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DripstoneThickness;
import net.minecraft.world.level.chunk.ChunkAccess;

/**
 * What grows and hangs in a cave with water in it. As far as daylight reaches: moss with a little grass and fern, and
 * vines from the roof. Further in only bare rock, with dripstone in a few groups and now and then a glowing lichen.
 */
final class CaveGrowth {
    private CaveGrowth() {}

    private static final BlockState MOSS = Blocks.MOSS_BLOCK.defaultBlockState(), CARPET = Blocks.MOSS_CARPET.defaultBlockState(),
            GRASS = Blocks.SHORT_GRASS.defaultBlockState(), FERN = Blocks.FERN.defaultBlockState(),
            VINE = Blocks.CAVE_VINES_PLANT.defaultBlockState(), VINE_END = Blocks.CAVE_VINES.defaultBlockState().setValue(GrowingPlantHeadBlock.AGE, 25),
            LICHEN = Blocks.GLOW_LICHEN.defaultBlockState().setValue(MultifaceBlock.getFaceProperty(Direction.UP), true);

    /**
     * One column of the cave: Y of its floor, of the water over it (none when not above the floor) and of its highest open
     * block, under solid rock. {@code in}: blocks from the nearest daylight. {@code cold}: under a snowy country nothing green grows.
     */
    static void dress(ChunkAccess chunk, int lx, int lz, int floor, int water, int top, int in, boolean cold) {
        int x = chunk.getPos().getMinBlockX() + lx, z = chunk.getPos().getMinBlockZ() + lz, low = Math.max(floor, water), room = top - low;
        long own = Hash.cell(0xCA0E0L, x, z);
        double u = Hash.unit(own), v = Hash.unit(Hash.mix(own + 1)), w = Hash.unit(Hash.mix(own + 2));
        boolean dry = water <= floor, green = false;
        if (dry && !cold && room >= 2 && Surface.blob(0xCA0E1L, x / 6.0, z / 6.0) + 0.04 * (u - 0.5) > 0.47 + 0.03 * in) {
            green = true;
            // (Mostly a carpet on the stone: whole blocks of moss stood about by the water like boxes.)
            boolean plant = v < 0.16;
            if (plant) TellusChunkGenerator.setBlock(chunk, lx, floor, lz, MOSS);
            TellusChunkGenerator.setBlock(chunk, lx, floor + 1, lz, !plant ? CARPET : v < 0.12 ? GRASS : FERN);
        }
        if (room < 4) return;
        if (!cold && in < 14 && w < 0.2 && Surface.blob(0xCA0E3L, x / 5.0, z / 5.0) > 0.6 + 0.015 * in) {
            int n = 1 + (int) (v * Math.min(4, room - 2));
            for (int i = 0; i < n; i++) TellusChunkGenerator.setBlock(chunk, lx, top - i, lz, (i == n - 1 ? VINE_END : VINE).setValue(CaveVines.BERRIES, (own >>> 40 + i & 7) == 0));
        } else if (in > 4 && w < 0.42 && Surface.blob(0xCA0E2L, x / 6.5, z / 6.5) > 0.66) {
            int n = 1 + (int) (v * v * Math.min(4, room / 2.0));
            drip(chunk, lx, top, lz, Direction.DOWN, n);
            // (Where the drops strike the ground another one grows towards it.)
            if (dry && !green && u < 0.55 && room - n > 3) drip(chunk, lx, floor + 1, lz, Direction.UP, 1 + (n > 2 ? 1 : 0));
        } else if (in > 6 && w > 0.975) {
            TellusChunkGenerator.setBlock(chunk, lx, top, lz, LICHEN);
        }
    }

    private static void drip(ChunkAccess chunk, int lx, int y, int lz, Direction way, int n) {
        for (int i = 0; i < n; i++) {
            DripstoneThickness part = i == n - 1 ? DripstoneThickness.TIP : i == n - 2 ? DripstoneThickness.FRUSTUM : i == 0 ? DripstoneThickness.BASE : DripstoneThickness.MIDDLE;
            TellusChunkGenerator.setBlock(chunk, lx, y + i * way.getStepY(), lz, Blocks.POINTED_DRIPSTONE.defaultBlockState()
                    .setValue(PointedDripstoneBlock.TIP_DIRECTION, way).setValue(PointedDripstoneBlock.THICKNESS, part));
        }
    }
}
