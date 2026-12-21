package dev.tellus.feature;

import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.FutureTask;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;

final class MountainLakes {
   private static final int CELL = 128;
   private static final int MIN_Y = 92;
   private static final int MAX_RELIEF = 5;
   private static final ConcurrentHashMap<List<Object>, FutureTask<Optional<Lake>>> LAKES = new ConcurrentHashMap();

   static boolean place(WorldGenLevel var0, ServerLevel var1, ChunkGenerator var2, int var3, int var4) {
      int var5 = Math.floorDiv(var3 * 16, 128);
      int var6 = Math.floorDiv(var4 * 16, 128);
      List var7 = List.of(var2, var0.getSeed(), var5, var6);
      FutureTask var8 = new FutureTask(() -> Optional.ofNullable(plan(var1, var2, var0.getSeed(), var5, var6)));
      FutureTask var9 = (FutureTask)LAKES.putIfAbsent(var7, var8);
      if (var9 == null) {
         if (LAKES.size() > 4096) {
            LAKES.clear();
            LAKES.put(var7, var8);
         }

         var8.run();
      }

      Optional var10;
      try {
         var10 = (Optional)(var9 == null ? var8 : var9).get();
      } catch (Exception var25) {
         var10 = Optional.empty();
      }

      if (var10.isEmpty()) {
         return false;
      } else {
         Lake var11 = (Lake)var10.get();
         boolean var12 = false;

         for(int var13 = var3 * 16; var13 < var3 * 16 + 16; ++var13) {
            for(int var14 = var4 * 16; var14 < var4 * 16 + 16; ++var14) {
               double var15 = (double)(var13 - var11.x);
               double var17 = (double)(var14 - var11.z);
               double var19 = Math.sqrt(var15 * var15 + var17 * var17);
               if (!(var19 > (double)(var11.radius + 2))) {
                  double var21 = Math.atan2(var17, var15);
                  double var23 = (double)var11.radius * (0.82 + 0.12 * Math.sin((double)3.0F * var21 + var11.phase) + 0.06 * Math.sin((double)5.0F * var21 - var11.phase));
                  if (var19 <= var23) {
                     water(var0, var11, var13, var14, var19 / var23);
                  } else {
                     shore(var0, var11, var13, var14);
                  }

                  var12 = true;
               }
            }
         }

         return var12;
      }
   }

   private static Lake plan(ServerLevel var0, ChunkGenerator var1, long var2, int var4, int var5) {
      RandomState var6 = var0.getChunkSource().randomState();
      Random var7 = new Random(var2 ^ (long)var4 * -7046029254386353131L ^ (long)var5 * -4417276706812531889L);
      boolean var8 = var7.nextInt(100) < 30;

      for(int var9 = 0; var9 < 5; ++var9) {
         int var10 = var8 && var9 < 3 ? 14 + var7.nextInt(9) : 5 + var7.nextInt(5);
         int var11 = var10 + 3;
         int var12 = var4 * 128 + var11 + var7.nextInt(128 - 2 * var11);
         int var13 = var5 * 128 + var11 + var7.nextInt(128 - 2 * var11);
         if (GorgeBridgeFeature.mountainous(var6, var12 - 24, var13 - 24)) {
            int var14 = GorgeBridgeFeature.surface(var6, var12, var13);
            if (var14 >= 92) {
               int var15 = var14;
               int var16 = var14;

               for(int var17 = 0; var17 < 2 && var16 - var15 <= 5; ++var17) {
                  double var18 = var17 == 0 ? (double)(var10 + 2) : (double)var10 * (double)0.5F;
                  int var20 = var17 == 0 ? Math.max(16, (int)((Math.PI * 2D) * var18 / (double)3.0F)) : 8;

                  for(int var21 = 0; var21 < var20 && var16 - var15 <= 5; ++var21) {
                     double var22 = (Math.PI * 2D) * (double)var21 / (double)var20;
                     int var24 = GorgeBridgeFeature.surface(var6, var12 + (int)Math.round(var18 * Math.cos(var22)), var13 + (int)Math.round(var18 * Math.sin(var22)));
                     var15 = Math.min(var15, var24);
                     var16 = Math.max(var16, var24);
                  }
               }

               if (var16 - var15 <= 5 && var15 >= 92) {
                  return new Lake(var12, var13, var15 - 1, var10, var10 > 12 ? 5 + var7.nextInt(3) : 2 + var7.nextInt(2), var7.nextDouble() * 6.28);
               }
            }
         }
      }

      return null;
   }

   private static boolean open(WorldGenLevel var0, BlockPos var1) {
      BlockState var2 = var0.getBlockState(var1);
      return var2.isAir() || var2.canBeReplaced();
   }

   private static void water(WorldGenLevel var0, Lake var1, int var2, int var3, double var4) {
      int var6 = 1 + (int)Math.round((double)(var1.depth - 1) * ((double)1.0F - var4 * var4));

      for(int var7 = var1.level + 8; var7 > var1.level; --var7) {
         BlockPos var8 = new BlockPos(var2, var7, var3);
         if (!var0.getBlockState(var8).isAir()) {
            var0.setBlock(var8, Blocks.AIR.defaultBlockState(), 2);
         }
      }

      for(int var9 = var1.level; var9 > var1.level - var6; --var9) {
         var0.setBlock(new BlockPos(var2, var9, var3), Blocks.WATER.defaultBlockState(), 2);
      }

      int var10 = var1.level - var6;
      var0.setBlock(new BlockPos(var2, var10, var3), (Math.floorMod(var2 * 31 + var3 * 17, 5) < 2 ? Blocks.STONE : Blocks.GRAVEL).defaultBlockState(), 2);

      for(int var11 = var10 - 1; var11 > var10 - 4 && open(var0, new BlockPos(var2, var11, var3)); --var11) {
         var0.setBlock(new BlockPos(var2, var11, var3), Blocks.STONE.defaultBlockState(), 2);
      }

   }

   private static void shore(WorldGenLevel var0, Lake var1, int var2, int var3) {
      for(int var4 = var1.level; var4 > var1.level - 8; --var4) {
         BlockPos var5 = new BlockPos(var2, var4, var3);
         if (open(var0, var5)) {
            var0.setBlock(var5, (var4 == var1.level ? Blocks.GRASS_BLOCK : Blocks.DIRT).defaultBlockState(), 2);
         } else if (var4 < var1.level - var1.depth) {
            return;
         }
      }

   }

   static record Lake(int x, int z, int level, int radius, int depth, double phase) {
   }
}
