package dev.tellus.feature;

import java.util.Arrays;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Direction.Plane;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.TallSeagrassBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.Heightmap.Types;
import net.minecraft.world.level.material.Fluids;

final class RiverWater {
   static final double MAIN_BAND = 0.05;
   static final double TRIB_BAND = 0.04;
   static final double BASIN_K = (double)7.0F;
   static final double BASIN_W = (double)0.5F;
   static final double TRIB_FADE = (double)70.0F;
   static final double TRIB_MIN_GATE = (double)0.5F;
   static final double SEA_BED = (double)62.0F;
   static final int MAX_FILL = 10;
   static final double COARSE_MARGIN = 0.03;
   static final int MARGIN = 6;
   static final double MAX_CENTRE_DIST = (double)24.0F;
   static final double STEEP_TRICKLE = 0.3;
   static final double STEEP_DRY = 0.6;
   static final int NONE = Integer.MIN_VALUE;

   private RiverWater() {
   }

   static double clamp01(double var0) {
      return var0 < (double)0.0F ? (double)0.0F : (var0 > (double)1.0F ? (double)1.0F : var0);
   }

   static double gate(double var0) {
      return clamp01((double)7.0F * ((double)0.5F - var0));
   }

   static int mainTop(double var0) {
      if (var0 < (double)62.0F) {
         return Integer.MIN_VALUE;
      } else {
         double var2 = (double)1.0F + (double)2.0F * clamp01((var0 - (double)62.0F) / (double)3.0F);
         int var4 = (int)Math.floor(var0 + var2);
         return var4 >= 63 ? var4 : Integer.MIN_VALUE;
      }
   }

   static int tribTop(double var0, double var2) {
      if (var0 < (double)0.5F) {
         return Integer.MIN_VALUE;
      } else {
         double var4 = var2 + (double)1.0F + (double)70.0F * ((double)1.0F - var0);
         if (var4 < (double)62.0F) {
            return Integer.MIN_VALUE;
         } else {
            double var6 = clamp01((var0 - (double)0.5F) / 0.4);
            int var8 = (int)Math.floor(var4 + (double)1.0F + (double)2.0F * var6);
            return var8 >= 63 ? var8 : Integer.MIN_VALUE;
         }
      }
   }

   static boolean fillable(int var0, int var1, double var2) {
      if (var1 == Integer.MIN_VALUE) {
         return false;
      } else if (var0 > var1) {
         return false;
      } else if (var1 - var0 + 1 > 10) {
         return false;
      } else {
         return var0 - 1 >= (int)Math.floor(var2) - 4;
      }
   }

   static double bilinear(double[][] var0, int var1, int var2) {
      int var3 = var1 >> 2;
      int var4 = var2 >> 2;
      double var5 = (double)(var1 & 3) / (double)4.0F;
      double var7 = (double)(var2 & 3) / (double)4.0F;
      double var9 = var0[var3][var4] * ((double)1.0F - var5) + var0[var3 + 1][var4] * var5;
      double var11 = var0[var3][var4 + 1] * ((double)1.0F - var5) + var0[var3 + 1][var4 + 1] * var5;
      return var9 * ((double)1.0F - var7) + var11 * var7;
   }

   static int hash(int var0, int var1) {
      long var2 = (long)var0 * 341873128712L + (long)var1 * 132897987541L;
      var2 ^= var2 >>> 29;
      var2 *= -4658895280553007687L;
      var2 ^= var2 >>> 32;
      return (int)(var2 & 2147483647L);
   }

   private static boolean soilLike(BlockState var0) {
      return var0.is(Blocks.GRASS_BLOCK) || var0.is(Blocks.DIRT) || var0.is(Blocks.COARSE_DIRT) || var0.is(Blocks.PODZOL) || var0.is(Blocks.MYCELIUM) || var0.is(Blocks.ROOTED_DIRT) || var0.is(Blocks.SNOW_BLOCK) || var0.is(Blocks.MUD);
   }

   private static DensityFunction.SinglePointContext ctx(double var0, double var2) {
      return new DensityFunction.SinglePointContext((int)Math.floor(var0), 0, (int)Math.floor(var2));
   }

   private static double at(DensityFunction var0, double var1, double var3) {
      return var0.compute(ctx(var1, var3));
   }

   static double centreBed(DensityFunction var0, DensityFunction var1, int var2, int var3, double var4) {
      double var6 = (at(var0, (double)(var2 + 2), (double)var3) - at(var0, (double)(var2 - 2), (double)var3)) / (double)4.0F;
      double var8 = (at(var0, (double)var2, (double)(var3 + 2)) - at(var0, (double)var2, (double)(var3 - 2))) / (double)4.0F;
      double var10 = var6 * var6 + var8 * var8;
      if (var10 < 1.0E-12) {
         return at(var1, (double)var2, (double)var3);
      } else {
         double var12 = var4 / Math.sqrt(var10);
         if (var12 > (double)24.0F) {
            var12 = (double)24.0F;
         }

         double var14 = (double)1.0F / Math.sqrt(var10);
         return at(var1, (double)var2 - var6 * var14 * var12, (double)var3 - var8 * var14 * var12);
      }
   }

   static int limit(int[] var0, int[] var1, int[] var2, int var3) {
      if (var0[var3] != Integer.MIN_VALUE) {
         return var0[var3] + 1;
      } else {
         return var1[var3] != Integer.MIN_VALUE ? var1[var3] + 1 : var2[var3] - 1;
      }
   }

   static double slope(double[] var0, int var1, int var2, int var3, int var4, int var5) {
      int var6 = Math.max(0, var2 - var4);
      int var7 = Math.min(var1 - 1, var2 + var4);
      int var8 = Math.max(0, var3 - var5);
      int var9 = Math.min(var1 - 1, var3 + var5);
      double var10 = var0[var6 * var1 + var8];
      double var12 = var0[var7 * var1 + var9];
      if (!Double.isNaN(var10) && !Double.isNaN(var12)) {
         int var14 = Math.max(1, var7 - var6 + (var9 - var8));
         return Math.abs(var12 - var10) / (double)var14;
      } else {
         return (double)0.0F;
      }
   }

   static void settle(int[] var0, int[] var1, int[] var2, double[] var3, int var4) {
      for(int var5 = 0; var5 < var4; ++var5) {
         for(int var6 = 0; var6 < var4; ++var6) {
            int var7 = var5 * var4 + var6;
            if (var0[var7] != Integer.MIN_VALUE) {
               double var8 = Math.max(slope(var3, var4, var5, var6, 1, 0), slope(var3, var4, var5, var6, 0, 1));
               if (var8 > 0.6) {
                  var0[var7] = Integer.MIN_VALUE;
               } else if (var8 > 0.3) {
                  var0[var7] = Math.min(var0[var7], (int)Math.floor(var3[var7]) + 1);
               }

               if (var0[var7] != Integer.MIN_VALUE && var0[var7] < var2[var7]) {
                  var0[var7] = Integer.MIN_VALUE;
               }
            }
         }
      }

      for(int var11 = 0; var11 < 24; ++var11) {
         boolean var12 = false;

         for(int var13 = 0; var13 < var4; ++var13) {
            for(int var14 = 0; var14 < var4; ++var14) {
               int var9 = var13 * var4 + var14;
               if (var0[var9] != Integer.MIN_VALUE) {
                  int var10 = var0[var9];
                  if (var13 > 0) {
                     var10 = Math.min(var10, limit(var0, var1, var2, var9 - var4));
                  }

                  if (var13 < var4 - 1) {
                     var10 = Math.min(var10, limit(var0, var1, var2, var9 + var4));
                  }

                  if (var14 > 0) {
                     var10 = Math.min(var10, limit(var0, var1, var2, var9 - 1));
                  }

                  if (var14 < var4 - 1) {
                     var10 = Math.min(var10, limit(var0, var1, var2, var9 + 1));
                  }

                  if (var10 < var0[var9]) {
                     var0[var9] = var10 < var2[var9] ? Integer.MIN_VALUE : var10;
                     var12 = true;
                  }
               }
            }
         }

         if (!var12) {
            break;
         }
      }

   }

   static boolean place(WorldGenLevel var0, int var1, int var2) {
      ServerLevel var3 = var0.getLevel();
      RandomState var4 = var3.getChunkSource().randomState();
      NoiseRouter var5 = var4.router();
      DensityFunction var6 = var5.veinToggle();
      DensityFunction var7 = var5.veinRidged();
      DensityFunction var8 = var5.veinGap();
      int var9 = var1 * 16;
      int var10 = var2 * 16;
      int var11 = var9 - 6 - 4;
      int var12 = var10 - 6 - 4;
      double[][] var13 = new double[9][9];
      double[][] var14 = new double[9][9];
      boolean var15 = false;
      boolean var16 = false;
      boolean var17 = false;

      for(int var18 = 0; var18 < 9; ++var18) {
         for(int var19 = 0; var19 < 9; ++var19) {
            DensityFunction.SinglePointContext var20 = ctx((double)(var11 + var18 * 4), (double)(var12 + var19 * 4));
            var13[var18][var19] = var6.compute(var20);
            var14[var18][var19] = var7.compute(var20);
            if (var13[var18][var19] < 0.08) {
               var15 = true;
            }

            if (gate(var13[var18][var19]) >= 0.3) {
               var16 = true;
            }

            if (var14[var18][var19] < 0.07) {
               var17 = true;
            }
         }
      }

      boolean var46 = var16 && var17;
      if (!var15 && !var46) {
         return false;
      } else {
         int[] var47 = new int[784];
         int[] var48 = new int[784];
         int[] var21 = new int[784];
         double[] var22 = new double[784];
         Arrays.fill(var47, Integer.MIN_VALUE);
         Arrays.fill(var21, Integer.MIN_VALUE);
         Arrays.fill(var22, Double.NaN);
         BlockPos.MutableBlockPos var23 = new BlockPos.MutableBlockPos();

         for(int var24 = 0; var24 < 28; ++var24) {
            for(int var25 = 0; var25 < 28; ++var25) {
               int var26 = var9 - 6 + var24;
               int var27 = var10 - 6 + var25;
               int var28 = var24 * 28 + var25;
               int var29 = var0.getHeight(Types.WORLD_SURFACE_WG, var26, var27);
               var48[var28] = var29;
               var23.set(var26, var29 - 1, var27);
               if (!var0.getBlockState(var23).getFluidState().isEmpty()) {
                  var21[var28] = var29 - 1;
               }

               int var30 = var26 - var11;
               int var31 = var27 - var12;
               double var32 = bilinear(var13, var30, var31);
               boolean var34 = var32 < 0.08;
               boolean var35 = var46 && gate(var32) >= 0.3 && bilinear(var14, var30, var31) < 0.07;
               if (var34 || var35) {
                  DensityFunction.SinglePointContext var36 = ctx((double)var26, (double)var27);
                  double var37 = var6.compute(var36);
                  int var39;
                  double var40;
                  if (var37 < 0.05) {
                     var40 = centreBed(var6, var8, var26, var27, var37);
                     var39 = mainTop(var40);
                  } else {
                     double var42 = gate(var37);
                     if (var42 < (double)0.5F) {
                        continue;
                     }

                     double var44 = var7.compute(var36);
                     if (var44 >= 0.04) {
                        continue;
                     }

                     var40 = centreBed(var7, var8, var26, var27, var44);
                     var39 = tribTop(var42, var40);
                  }

                  var22[var28] = var40;
                  if (var21[var28] == Integer.MIN_VALUE && fillable(var29, var39, var40)) {
                     var47[var28] = var39;
                  }
               }
            }
         }

         settle(var47, var21, var48, var22, 28);
         BlockState var49 = Blocks.WATER.defaultBlockState();
         BlockPos.MutableBlockPos var50 = new BlockPos.MutableBlockPos();
         boolean var51 = false;

         for(int var52 = 0; var52 < 16; ++var52) {
            for(int var53 = 0; var53 < 16; ++var53) {
               int var54 = (var52 + 6) * 28 + var53 + 6;
               if (var47[var54] != Integer.MIN_VALUE) {
                  int var55 = var9 + var52;
                  int var56 = var10 + var53;
                  int var57 = var48[var54];
                  int var33 = var47[var54];
                  int var58 = hash(var55, var56);
                  var23.set(var55, var57 - 1, var56);
                  BlockState var59 = var0.getBlockState(var23);
                  if (soilLike(var59)) {
                     int var60 = var58 % 100;
                     var0.setBlock(var23, var60 < 55 ? Blocks.SAND.defaultBlockState() : (var60 < 85 ? Blocks.GRAVEL.defaultBlockState() : Blocks.CLAY.defaultBlockState()), 2);
                  }

                  int var61 = Integer.MIN_VALUE;

                  for(int var62 = var57; var62 <= var33; ++var62) {
                     var23.set(var55, var62, var56);
                     BlockState var38 = var0.getBlockState(var23);
                     if (!var38.isAir() && !var38.canBeReplaced()) {
                        if (var38.getFluidState().isEmpty()) {
                           break;
                        }

                        var61 = var62;
                     } else if (var0.setBlock(var23, var49, 2)) {
                        var51 = true;
                        var61 = var62;
                     }
                  }

                  if (var61 != Integer.MIN_VALUE) {
                     int var63 = var61 - var57 + 1;
                     int var64 = (var58 >> 8) % 100;
                     if (var63 >= 3 && var64 < 4) {
                        var23.set(var55, var57, var56);
                        var0.setBlock(var23, (BlockState)Blocks.TALL_SEAGRASS.defaultBlockState().setValue(TallSeagrassBlock.HALF, DoubleBlockHalf.LOWER), 2);
                        var23.set(var55, var57 + 1, var56);
                        var0.setBlock(var23, (BlockState)Blocks.TALL_SEAGRASS.defaultBlockState().setValue(TallSeagrassBlock.HALF, DoubleBlockHalf.UPPER), 2);
                     } else if (var63 >= 2 && var64 < 18) {
                        var23.set(var55, var57, var56);
                        var0.setBlock(var23, Blocks.SEAGRASS.defaultBlockState(), 2);
                     }

                     for(int var65 = Math.max(var57, var61 - 3); var65 <= var61; ++var65) {
                        var23.set(var55, var65, var56);

                        for(Direction var41 : Plane.HORIZONTAL) {
                           var50.set(var23).move(var41);
                           if (var0.getBlockState(var50).isAir()) {
                              var0.scheduleTick(var23, Fluids.WATER, 5);
                              break;
                           }
                        }
                     }
                  }
               }
            }
         }

         return var51;
      }
   }
}
