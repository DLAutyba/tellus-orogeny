package dev.tellus.feature;

import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap.Types;
import net.minecraft.world.level.material.Fluids;

final class WaterfallsOrig {
   private static final int[][] SIDES = new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

   static boolean place(WorldGenLevel var0, int var1, int var2) {
      Random var3 = new Random(var0.getSeed() ^ (long)var1 * 7146057691288625177L ^ (long)var2 * -7046029254386353131L);
      if (var3.nextInt(5) != 0) {
         return false;
      } else {
         for(int var4 = 0; var4 < 24; ++var4) {
            int var5 = var1 * 16 + 3 + var3.nextInt(10);
            int var6 = var2 * 16 + 3 + var3.nextInt(10);
            int var7 = height(var0, var5, var6);
            if (var7 >= 90) {
               for(int[] var11 : SIDES) {
                  int var12 = height(var0, var5 + var11[0], var6 + var11[1]);
                  int var13 = var7 - 3;
                  if (var13 - var12 >= 10 && flatLanding(var0, var5 + var11[0], var6 + var11[1], var11, var12) && enclosed(var0, var5, var13, var6, var11)) {
                     BlockPos var14 = new BlockPos(var5, var13, var6);
                     var0.setBlock(var14, Blocks.WATER.defaultBlockState(), 2);
                     var0.scheduleTick(var14, Fluids.WATER, 0);
                     return true;
                  }
               }
            }
         }

         return false;
      }
   }

   private static int height(WorldGenLevel var0, int var1, int var2) {
      return var0.getHeight(Types.WORLD_SURFACE_WG, var1, var2);
   }

   private static boolean flatLanding(WorldGenLevel var0, int var1, int var2, int[] var3, int var4) {
      for(int var5 = 1; var5 <= 6; ++var5) {
         if (height(var0, var1 + var3[0] * var5, var2 + var3[1] * var5) < var4 || height(var0, var1 + var3[1] * var5, var2 + var3[0] * var5) < var4 || height(var0, var1 - var3[1] * var5, var2 - var3[0] * var5) < var4) {
            return false;
         }
      }

      return true;
   }

   private static boolean enclosed(WorldGenLevel var0, int var1, int var2, int var3, int[] var4) {
      if (rock(var0, var1, var2, var3) && rock(var0, var1, var2 + 1, var3) && rock(var0, var1, var2 - 1, var3)) {
         for(int[] var8 : SIDES) {
            boolean var9 = var0.getBlockState(new BlockPos(var1 + var8[0], var2, var3 + var8[1])).isAir();
            if (var9 != (var8 == var4)) {
               return false;
            }
         }

         return true;
      } else {
         return false;
      }
   }

   private static boolean rock(WorldGenLevel var0, int var1, int var2, int var3) {
      BlockState var4 = var0.getBlockState(new BlockPos(var1, var2, var3));
      return !var4.isAir() && !var4.canBeReplaced() && var4.getFluidState().isEmpty();
   }
}
