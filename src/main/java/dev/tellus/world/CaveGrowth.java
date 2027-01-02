package dev.tellus.world;

import dev.tellus.engine.Biomes;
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
            MOSSY = Blocks.MOSSY_COBBLESTONE.defaultBlockState(), COBBLE = Blocks.COBBLESTONE.defaultBlockState(),
            ANDESITE = Blocks.ANDESITE.defaultBlockState(), ROOTS = Blocks.HANGING_ROOTS.defaultBlockState(),
            LICHEN = Blocks.GLOW_LICHEN.defaultBlockState().setValue(MultifaceBlock.getFaceProperty(Direction.UP), true);

    /**
     * One column of the cave: Y of its floor, of the water over it (none when not above the floor) and of its highest open
     * block, under solid rock. {@code in}: blocks from the nearest daylight. Under a snowy country nothing green grows.
     */
    static void dress(ChunkAccess chunk, int lx, int lz, int floor, int water, int top, int in, int biome) {
        boolean cold = Biomes.snowy(biome);
        int x = chunk.getPos().getMinBlockX() + lx, z = chunk.getPos().getMinBlockZ() + lz, low = Math.max(floor, water), room = top - low;
        long own = Hash.cell(0xCA0E0L, x, z);
        double u = Hash.unit(own), v = Hash.unit(Hash.mix(own + 1)), w = Hash.unit(Hash.mix(own + 2));
        boolean dry = water <= floor, green = false;
        if (room >= 9) {
            great(chunk, lx, lz, x, z, floor, top, in, cold, dry, room, own, glow(biome));
            return;
        }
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

    /** How often something shines in a high passage: mostly it is nearly dark, under wet woods nearly light. */
    private static double glow(int biome) {
        return switch (biome) {
            case Biomes.JUNGLE, Biomes.BAMBOO, Biomes.SPARSE_JUNGLE, Biomes.MANGROVE, Biomes.SWAMP, Biomes.DARK_FOREST, Biomes.FLOWER_FOREST, Biomes.CHERRY,
                 Biomes.JUNGLE_RIVER, Biomes.DARK_RIVER, Biomes.WET_MEADOW -> 0.75;
            case Biomes.DESERT, Biomes.SEMI_DESERT, Biomes.BADLANDS, Biomes.STEPPE, Biomes.SAVANNA, Biomes.DRY_RIVER, Biomes.STONY_PEAKS -> 0.08;
            default -> Biomes.snowy(biome) ? 0.08 : 0.17;
        };
    }

    /** The same in a high passage, as under a mountain: there the little things of a low one were lost. */
    private static void great(ChunkAccess chunk, int lx, int lz, int x, int z, int floor, int top, int in, boolean cold, boolean dry, int room, long own, double glow) {
        double u = Hash.unit(own), v = Hash.unit(Hash.mix(own + 1)), w = Hash.unit(Hash.mix(own + 2));
        double rocks = Surface.blob(0xCA0E5L, x / 3.2, z / 3.2), teeth = Surface.blob(0xCA0E2L, x / 7.0, z / 7.0);
        boolean free = dry;
        if (dry && in > 1 && rocks > 0.74) {
            // Blocks that fell from the roof, mossy where light comes in. (On the banks only, never in the river.)
            int n = rocks > 0.84 ? 2 : 1;
            for (int i = 1; i <= n; i++) TellusChunkGenerator.setBlock(chunk, lx, floor + i, lz, !cold && in < 18 && v < 0.5 ? MOSSY : u < 0.5 ? COBBLE : ANDESITE);
            if (!cold && in < 18 && w < 0.35) TellusChunkGenerator.setBlock(chunk, lx, floor + n + 1, lz, CARPET);
            free = false;
        } else if (dry && !cold && Surface.blob(0xCA0E1L, x / 6.0, z / 6.0) + 0.04 * (u - 0.5) > 0.4 + 0.022 * in) {
            boolean plant = v < 0.24;
            if (plant) TellusChunkGenerator.setBlock(chunk, lx, floor, lz, MOSS);
            TellusChunkGenerator.setBlock(chunk, lx, floor + 1, lz, !plant ? CARPET : v < 0.1 ? GRASS : FERN);
            free = false;
        }
        long spot = Hash.cell(0xCA0E7L, x >> 3, z >> 3);
        if (in > 5 && (spot & 7) == (x & 7) && (spot >>> 3 & 7) == (z & 7) && Hash.unit(Hash.mix(spot)) < glow) {
            // A little light: vines full of berries, where it is too cold or dry for them lichen.
            if (cold || glow < 0.1) TellusChunkGenerator.setBlock(chunk, lx, top, lz, LICHEN);
            else {
                int n = 3 + (int) (v * Math.min(4, room - 6));
                for (int i = 0; i < n; i++) TellusChunkGenerator.setBlock(chunk, lx, top - i, lz, (i == n - 1 ? VINE_END : VINE).setValue(CaveVines.BERRIES, i > 0));
            }
        } else if (!cold && in < 16 && w < 0.5 - 0.022 * in && Surface.blob(0xCA0E3L, x / 5.0, z / 5.0) > 0.36 + 0.02 * in) {
            // A curtain of vines at the mouth, shorter further in.
            int n = 1 + (int) (v * Math.min(in < 6 ? 7 : 4, room - 5));
            for (int i = 0; i < n; i++) TellusChunkGenerator.setBlock(chunk, lx, top - i, lz, (i == n - 1 ? VINE_END : VINE).setValue(CaveVines.BERRIES, (own >>> 40 + i & 7) == 0));
        } else if (!cold && in < 10 && w > 0.86) {
            TellusChunkGenerator.setBlock(chunk, lx, top, lz, ROOTS);
        } else if (in > 4 && teeth > 0.6 && w < 0.3 + 1.2 * (teeth - 0.6)) {
            // Groups of stalactites, the longest in the middle of a group.
            int n = 1 + (int) (v * Math.min(8, room / 2.4) * Math.min(1, 0.35 + 3 * (teeth - 0.6)));
            drip(chunk, lx, top, lz, Direction.DOWN, n);
            if (free && u < 0.6 && room - n > 4) drip(chunk, lx, floor + 1, lz, Direction.UP, 1 + n / 3);
        } else if (in > 5 && w > 0.9 && Surface.blob(0xCA0E6L, x / 6.0, z / 6.0) > 0.5) {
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
