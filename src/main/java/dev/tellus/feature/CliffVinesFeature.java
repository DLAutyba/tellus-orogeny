package dev.tellus.feature;

import dev.tellus.world.TellusChunkGenerator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Direction.Plane;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap.Types;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;

public class CliffVinesFeature extends Feature<NoneFeatureConfiguration> {
   public CliffVinesFeature() {
      super(NoneFeatureConfiguration.CODEC);
   }

   public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> ctx) {
      if (!(ctx.chunkGenerator() instanceof TellusChunkGenerator)) return false;
      WorldGenLevel level = ctx.level();
      RandomSource rnd = ctx.random();
      BlockPos origin = ctx.origin();
      boolean any = false;

      for(int t = 0; t < 24; ++t) {
         int x = origin.getX() + rnd.nextInt(16);
         int z = origin.getZ() + rnd.nextInt(16);
         int h = level.getHeight(Types.WORLD_SURFACE_WG, x, z);

         for(Direction d : Plane.HORIZONTAL) {
            int nx = x + d.getStepX();
            int nz = z + d.getStepZ();
            int hn = level.getHeight(Types.WORLD_SURFACE_WG, nx, nz);
            int drop = h - hn;
            if (drop >= 6) {
               int depth = 3 + rnd.nextInt(Math.min(10, drop - 1));
               BlockState vine = (BlockState)Blocks.VINE.defaultBlockState().setValue(VineBlock.getPropertyForFace(d.getOpposite()), true);

               for(int k = 2; k <= depth + 1; ++k) {
                  BlockPos p = new BlockPos(nx, h - k, nz);
                  BlockPos wall = new BlockPos(x, h - k, z);
                  if (!level.getBlockState(p).isAir() || !level.getBlockState(wall).isFaceSturdy(level, wall, d)) {
                     break;
                  }

                  level.setBlock(p, vine, 2);
                  any = true;
               }
            }
         }
      }

      return any;
   }
}
