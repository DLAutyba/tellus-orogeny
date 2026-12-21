package dev.tellus.feature;

import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.FutureTask;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.Heightmap.Types;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;

public class GorgeBridgeFeature extends Feature<NoneFeatureConfiguration> {
   private static final int CELL = 160;
   private static final int STEP = 4;
   private static final int SAMPLES = 37;
   private static final int MAX_SPAN = 96;
   private static final int MIN_SPAN = 16;
   private static final int PIER = 64;
   private static final int MAX_DROP = 56;
   private static final int MAX_STAIRS = 32;
   private static final int POST_MAX = 24;
   private static final int MIN_DEPTH = Integer.getInteger("tellus.bridgeMinDepth", 30);
   private static final int V_SPACING = 34;
   private static final int V_SEPARATION = 8;
   private static final int V_SALT = 10387312;
   private static final int V_NEAR = 10;
   private static final ConcurrentHashMap<List<Object>, FutureTask<Optional<Plan>>> PLANS = new ConcurrentHashMap();

   public GorgeBridgeFeature() {
      super(NoneFeatureConfiguration.CODEC);
   }

   public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> var1) {
      WorldGenLevel var2 = var1.level();
      int var3 = var1.origin().getX() >> 4;
      int var4 = var1.origin().getZ() >> 4;
      int var5 = Math.floorDiv(var3 * 16, 160);
      int var6 = Math.floorDiv(var4 * 16, 160);
      ServerLevel var7 = var2.getLevel();
      ChunkGenerator var8 = var7.getChunkSource().getGenerator();
      List var9 = List.of(var8, var2.getSeed(), var5, var6);
      FutureTask var10 = new FutureTask(() -> Optional.ofNullable(this.plan(var7, var8, var2.getSeed(), var5, var6)));
      FutureTask var11 = (FutureTask)PLANS.putIfAbsent(var9, var10);
      if (var11 == null) {
         if (PLANS.size() > 4096) {
            PLANS.clear();
            PLANS.put(var9, var10);
         }

         var10.run();
      }

      Optional var12;
      try {
         var12 = (Optional)(var11 == null ? var10 : var11).get();
      } catch (Exception var16) {
         var12 = Optional.empty();
      }

      boolean var13 = var12.isPresent() && this.build(var2, (Plan)var12.get(), var3, var4);
      boolean var14 = MountainLakes.place(var2, var7, var8, var3, var4);
      boolean var15 = Waterfalls.place(var2, var3, var4);
      return var13 || var14 || var15;
   }

   static int surface(RandomState var0, int var1, int var2) {
      double var3 = var0.router().initialDensityWithoutJaggedness().compute(new DensityFunction.SinglePointContext(var1, 0, var2));
      return (int)Math.floor((var3 - (double)0.390625F) / (double)0.03125F);
   }

   static boolean mountainous(RandomState var0, int var1, int var2) {
      DensityFunction var3 = var0.router().erosion();

      for(int var4 = 0; var4 < 4; ++var4) {
         for(int var5 = 0; var5 < 4; ++var5) {
            if (var3.compute(new DensityFunction.SinglePointContext(var1 + 20 + var4 * 40, 0, var2 + 20 + var5 * 40)) < -0.2) {
               return true;
            }
         }
      }

      return false;
   }

   private static long mix(long var0, long var2, long var4) {
      long var6 = var0 ^ var2 * -7046029254386353131L ^ var4 * -4417276706812531889L;
      var6 = (var6 ^ var6 >>> 30) * -4658895280553007687L;
      var6 = (var6 ^ var6 >>> 27) * -7723592293110705685L;
      return var6 ^ var6 >>> 31;
   }

   private static int roll(Plan var0, int var1, int var2, int var3, int var4) {
      return (int)Math.floorMod(mix(var0.salt, (long)var1 * 31L + (long)var2, (long)var3), (long)var4);
   }

   private Plan plan(ServerLevel var1, ChunkGenerator var2, long var3, int var5, int var6) {
      RandomState var7 = var1.getChunkSource().randomState();
      if (!mountainous(var7, var5 * 160, var6 * 160)) {
         return null;
      } else {
         Terrain var8 = (var1x, var2x) -> surface(var7, var1x, var2x);
         Random var9 = new Random(mix(var3 ^ 1592636445L, (long)var5, (long)var6));
         boolean var10 = var9.nextBoolean();

         for(int var11 = 0; var11 < 2; ++var11) {
            boolean var12 = var10 ^ var11 == 1;

            for(int var13 = 1; var13 <= 3; ++var13) {
               int var14 = var13 * 160 / 4 + var9.nextInt(25) - 12;
               int var15 = var5 * 160 + (var12 ? 8 : var14);
               int var16 = var6 * 160 + (var12 ? var14 : 8);
               if (this.hasRelief(var8, var12, var15, var16)) {
                  Plan var17 = this.scan(var8, var12, var15, var16, var9);
                  if (var17 != null) {
                     return this.dress(var1, var2, var7, var3, var17);
                  }
               }
            }
         }

         return null;
      }
   }

   private boolean hasRelief(Terrain var1, boolean var2, int var3, int var4) {
      int var5 = Integer.MAX_VALUE;
      int var6 = Integer.MIN_VALUE;

      for(int var7 = 0; var7 <= 144; var7 += 16) {
         int var8 = this.along(var1, var2, var3, var4, var7);
         var5 = Math.min(var5, var8);
         var6 = Math.max(var6, var8);
      }

      return var6 - var5 >= MIN_DEPTH;
   }

   private Plan scan(Terrain var1, boolean var2, int var3, int var4, Random var5) {
      int[] var6 = new int[37];
      int var7 = 0;

      for(int var8 = 0; var8 < 37; ++var8) {
         var6[var8] = var1.height(var2 ? var3 + var8 * 4 : var3, var2 ? var4 : var4 + var8 * 4);
         if (var6[var8] < var6[var7]) {
            var7 = var8;
         }
      }

      int var19 = Integer.MIN_VALUE;

      for(int var9 = 0; var9 < var7; ++var9) {
         var19 = Math.max(var19, var6[var9]);
      }

      for(int var20 = Math.min(var19, var6[var7] + Math.max(56, MIN_DEPTH)); var20 - var6[var7] >= MIN_DEPTH && var20 >= 66; var20 -= 2) {
         int var10 = var7;

         int var11;
         for(var11 = var7; var10 > 0 && var6[var10] < var20; --var10) {
         }

         while(var11 < 36 && var6[var11] < var20) {
            ++var11;
         }

         if (var6[var10] >= var20 && var6[var11] >= var20 && (var11 - var10) * 4 <= 96) {
            int var12 = var10 * 4;

            int var13;
            for(var13 = var11 * 4; var12 < var10 * 4 + 4 - 1 && this.along(var1, var2, var3, var4, var12 + 1) >= var20; ++var12) {
            }

            while(var13 > var11 * 4 - 4 + 1 && this.along(var1, var2, var3, var4, var13 - 1) >= var20) {
               --var13;
            }

            if (var13 - var12 < 16) {
               return null;
            }

            for(int var14 = 4; var14 <= 8; var14 += 4) {
               if (this.along(var1, var2, var3, var4, var12 - var14) < var20 - 3 || this.along(var1, var2, var3, var4, var13 + var14) < var20 - 3) {
                  return null;
               }
            }

            int var21 = this.stairs(var1, var2, var3, var4, var12, -1, var20);
            int var15 = this.stairs(var1, var2, var3, var4, var13, 1, var20);
            if (var21 >= 0 && var15 >= 0) {
               for(int var16 = -16; var16 <= 16; var16 += 32) {
                  int var17 = var2 ? var3 + var7 * 4 : var3 + var16;
                  int var18 = var2 ? var4 + var16 : var4 + var7 * 4;
                  if (var1.height(var17, var18) > var20 - MIN_DEPTH / 2) {
                     return null;
                  }
               }

               return new Plan(var2, var2 ? var3 + var12 : var3, var2 ? var4 : var4 + var12, var20, var13 - var12, 0, var5.nextLong(), (Wood)null, var21, var15);
            }
         }
      }

      return null;
   }

   private int along(Terrain var1, boolean var2, int var3, int var4, int var5) {
      return var1.height(var2 ? var3 + var5 : var3, var2 ? var4 : var4 + var5);
   }

   private int stairs(Terrain var1, boolean var2, int var3, int var4, int var5, int var6, int var7) {
      for(int var8 = 1; var8 <= 32; ++var8) {
         int var9 = var5 + var6 * var8;
         if (var9 < -8 || var9 > 151) {
            return -1;
         }

         if (this.along(var1, var2, var3, var4, var9) <= var7 + var8 + 1) {
            return var8;
         }
      }

      return -1;
   }

   private Plan dress(ServerLevel var1, ChunkGenerator var2, RandomState var3, long var4, Plan var6) {
      int var7 = var6.x + (var6.alongX ? var6.span / 2 : 0);
      int var8 = var6.z + (var6.alongX ? 0 : var6.span / 2);
      Wood var9 = wood(biome(var2, var3, var7, var6.y, var8));
      int var10 = (int)Math.floorMod(var6.salt, 100L);
      int var11 = var10 < 25 ? 0 : (var10 < 65 ? 1 : (var10 < 90 ? 2 : 3));
      if (villageNear(var1, var2, var3, var4, var7 >> 4, var8 >> 4)) {
         var11 = -1;
      }

      return new Plan(var6.alongX, var6.x, var6.z, var6.y, var6.span, var11, var6.salt, var9, var6.stairA, var6.stairB);
   }

   private static String biome(ChunkGenerator var0, RandomState var1, int var2, int var3, int var4) {
      return var0.getBiomeSource().getNoiseBiome(var2 >> 2, var3 >> 2, var4 >> 2, var1.sampler()).getRegisteredName();
   }

   private static boolean villageNear(ServerLevel var0, ChunkGenerator var1, RandomState var2, long var3, int var5, int var6) {
      for(int var7 = Math.floorDiv(var5 - 10, 34); var7 <= Math.floorDiv(var5 + 10, 34); ++var7) {
         for(int var8 = Math.floorDiv(var6 - 10, 34); var8 <= Math.floorDiv(var6 + 10, 34); ++var8) {
            Random var9 = new Random((long)var7 * 341873128712L + (long)var8 * 132897987541L + var3 + 10387312L);
            int var10 = var7 * 34 + var9.nextInt(26);
            int var11 = var8 * 34 + var9.nextInt(26);
            if (Math.abs(var10 - var5) <= 10 && Math.abs(var11 - var6) <= 10) {
               int var12 = var10 * 16 + 8;
               int var13 = var11 * 16 + 8;
               int var14 = surface(var2, var12, var13);
               switch (biome(var1, var2, var12, var14, var13)) {
                  case "minecraft:plains":
                  case "minecraft:meadow":
                  case "minecraft:desert":
                  case "minecraft:savanna":
                  case "minecraft:snowy_plains":
                  case "minecraft:taiga":
                     return true;
               }
            }
         }
      }

      return false;
   }

   private static Wood wood(String var0) {
      if (var0.contains("cherry")) {
         return new Wood(Blocks.CHERRY_PLANKS, Blocks.CHERRY_SLAB, Blocks.CHERRY_FENCE, Blocks.CHERRY_LOG, Blocks.CHERRY_LEAVES, Blocks.CHERRY_STAIRS);
      } else if (var0.contains("mangrove")) {
         return new Wood(Blocks.MANGROVE_PLANKS, Blocks.MANGROVE_SLAB, Blocks.MANGROVE_FENCE, Blocks.MANGROVE_LOG, Blocks.MANGROVE_LEAVES, Blocks.MANGROVE_STAIRS);
      } else if (!var0.contains("dark_forest") && !var0.contains("swamp")) {
         if (var0.contains("jungle")) {
            return new Wood(Blocks.JUNGLE_PLANKS, Blocks.JUNGLE_SLAB, Blocks.JUNGLE_FENCE, Blocks.JUNGLE_LOG, Blocks.JUNGLE_LEAVES, Blocks.JUNGLE_STAIRS);
         } else if (!var0.contains("savanna") && !var0.contains("desert") && !var0.contains("badlands")) {
            if (var0.contains("birch")) {
               return new Wood(Blocks.BIRCH_PLANKS, Blocks.BIRCH_SLAB, Blocks.BIRCH_FENCE, Blocks.BIRCH_LOG, Blocks.BIRCH_LEAVES, Blocks.BIRCH_STAIRS);
            } else {
               return !var0.contains("taiga") && !var0.contains("snowy") && !var0.contains("frozen") && !var0.contains("grove") && !var0.contains("peaks") && !var0.contains("windswept") ? new Wood(Blocks.OAK_PLANKS, Blocks.OAK_SLAB, Blocks.OAK_FENCE, Blocks.OAK_LOG, Blocks.OAK_LEAVES, Blocks.OAK_STAIRS) : new Wood(Blocks.SPRUCE_PLANKS, Blocks.SPRUCE_SLAB, Blocks.SPRUCE_FENCE, Blocks.SPRUCE_LOG, Blocks.SPRUCE_LEAVES, Blocks.SPRUCE_STAIRS);
            }
         } else {
            return new Wood(Blocks.ACACIA_PLANKS, Blocks.ACACIA_SLAB, Blocks.ACACIA_FENCE, Blocks.ACACIA_LOG, Blocks.ACACIA_LEAVES, Blocks.ACACIA_STAIRS);
         }
      } else {
         return new Wood(Blocks.DARK_OAK_PLANKS, Blocks.DARK_OAK_SLAB, Blocks.DARK_OAK_FENCE, Blocks.DARK_OAK_LOG, Blocks.DARK_OAK_LEAVES, Blocks.DARK_OAK_STAIRS);
      }
   }

   private static boolean deck(Plan var0, int var1, int var2) {
      if (var1 >= 0 && var1 <= var0.span) {
         if (var0.state > 0 && var1 >= 2 && var1 <= var0.span - 2) {
            if (var0.state == 1) {
               return var2 == 0 || roll(var0, var1, var2, 1, 100) >= 18;
            } else if (var0.state == 2) {
               int var3 = var0.span / 2 + roll(var0, 0, 0, 2, 3) - 1;
               int var4 = 2 + roll(var0, 0, 0, 3, Math.max(1, Math.min(8, var0.span / 8)));
               return var1 < var3 - var4 - roll(var0, 0, var2, 4, 3) || var1 > var3 + var4 + roll(var0, 0, var2, 5, 3);
            } else {
               return var1 < 3 + roll(var0, 0, var2, 6, var0.span / 5 + 1) || var1 > var0.span - 3 - roll(var0, 0, var2, 7, var0.span / 5 + 1);
            }
         } else {
            return true;
         }
      } else {
         return false;
      }
   }

   private static boolean rail(Plan var0, int var1, int var2) {
      if (!deck(var0, var1, var2)) {
         return false;
      } else {
         int var3 = var0.state < 0 ? 100 : (new int[]{90, 70, 55, 30})[var0.state];
         return var1 == 0 || var1 == var0.span || roll(var0, var1, var2, 8, 100) < var3;
      }
   }

   private static boolean free(WorldGenLevel var0, BlockPos var1) {
      BlockState var2 = var0.getBlockState(var1);
      return var2.isAir() || var2.canBeReplaced();
   }

   private static boolean dry(WorldGenLevel var0, BlockPos var1) {
      return free(var0, var1) && var0.getBlockState(var1).getFluidState().isEmpty();
   }

   private boolean build(WorldGenLevel var1, Plan var2, int var3, int var4) {
      boolean var5 = false;

      for(int var6 = -var2.stairA; var6 <= var2.span + var2.stairB; ++var6) {
         for(int var7 = -1; var7 <= 1; ++var7) {
            int var8 = var2.alongX ? var2.x + var6 : var2.x + var7;
            int var9 = var2.alongX ? var2.z + var7 : var2.z + var6;
            if (var8 >> 4 == var3 && var9 >> 4 == var4) {
               if (var6 >= 0 && var6 <= var2.span) {
                  this.column(var1, var2, var6, var7, var8, var9);
               } else {
                  this.stair(var1, var2, var6, var8, var9);
               }

               var5 = true;
            }
         }
      }

      return var5;
   }

   private void column(WorldGenLevel var1, Plan var2, int var3, int var4, int var5, int var6) {
      Wood var7 = var2.wood;
      boolean var8 = var2.state < 0;
      boolean var9 = var3 == 0 || var3 == var2.span;
      boolean var10 = deck(var2, var3, var4);
      BlockPos var11 = new BlockPos(var5, var2.y, var6);
      if (var10 && (var9 || free(var1, var11))) {
         int var12 = roll(var2, var3, var4, 9, 100);
         boolean var13 = !var8 && !var9 && var12 < (var2.state == 0 ? 3 : 12);
         var1.setBlock(var11, var13 ? (BlockState)var7.slab.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP) : var7.planks.defaultBlockState(), 2);
         BlockPos var14 = new BlockPos(var5, var2.y - 1, var6);
         if (!var8 && !var13 && dry(var1, var14)) {
            int var15 = roll(var2, var3, var4, 10, 100);
            if (var15 < 7) {
               var1.setBlock(var14, (var15 < 6 ? Blocks.HANGING_ROOTS : Blocks.COBWEB).defaultBlockState(), 2);
            }
         }
      } else if (!var10 && var2.state >= 2 && roll(var2, var3, var4, 11, 100) < 20) {
         this.rubble(var1, var2, var3, var4, var5, var6);
      }

      if (var4 != 0) {
         this.side(var1, var2, var3, var4, var5, var6, var9, var10);
      }

      if (var4 != 0) {
         this.brace(var1, var2, var3, var5, var6);
         if ((var3 % 12 == 0 || var9) && var10) {
            this.post(var1, var2, var5, var6);
         }
      }

   }

   private void brace(WorldGenLevel var1, Plan var2, int var3, int var4, int var5) {
      int var6 = Math.min(20, var2.span / 3);
      int var7 = Math.min(var3, var2.span - var3);
      if (var7 <= var6) {
         int var8 = var2.y - 1 - (var6 - var7);

         for(int var9 = var8; var9 >= var8 - 1; --var9) {
            BlockPos var10 = new BlockPos(var4, var9, var5);
            if (free(var1, var10)) {
               var1.setBlock(var10, var2.wood.log.defaultBlockState(), 2);
            }
         }

      }
   }

   private void post(WorldGenLevel var1, Plan var2, int var3, int var4) {
      int var5;
      for(var5 = 0; var5 <= 24 && free(var1, new BlockPos(var3, var2.y - 1 - var5, var4)); ++var5) {
      }

      if (var5 <= 24) {
         for(int var6 = 0; var6 < var5; ++var6) {
            var1.setBlock(new BlockPos(var3, var2.y - 1 - var6, var4), var2.wood.log.defaultBlockState(), 2);
         }
      }

   }

   private void stair(WorldGenLevel var1, Plan var2, int var3, int var4, int var5) {
      int var6 = var3 < 0 ? -var3 : var3 - var2.span;
      int var7 = var2.y + var6;
      if (var1.getHeight(Types.WORLD_SURFACE_WG, var4, var5) >= var7) {
         Direction var8 = var2.alongX ? (var3 < 0 ? Direction.WEST : Direction.EAST) : (var3 < 0 ? Direction.NORTH : Direction.SOUTH);
         var1.setBlock(new BlockPos(var4, var7, var5), (BlockState)var2.wood.stairs.defaultBlockState().setValue(StairBlock.FACING, var8), 2);

         for(int var9 = 1; var9 <= 3; ++var9) {
            BlockPos var10 = new BlockPos(var4, var7 + var9, var5);
            if (!var1.getBlockState(var10).isAir()) {
               var1.setBlock(var10, Blocks.AIR.defaultBlockState(), 2);
            }
         }

         for(int var11 = 1; var11 <= 4 && free(var1, new BlockPos(var4, var7 - var11, var5)); ++var11) {
            var1.setBlock(new BlockPos(var4, var7 - var11, var5), var2.wood.planks.defaultBlockState(), 2);
         }

      }
   }

   private void side(WorldGenLevel var1, Plan var2, int var3, int var4, int var5, int var6, boolean var7, boolean var8) {
      Wood var9 = var2.wood;
      boolean var10 = var2.state < 0;
      BlockPos var11 = new BlockPos(var5, var2.y + 1, var6);
      BlockPos var12 = new BlockPos(var5, var2.y + 2, var6);
      if (rail(var2, var3, var4) && free(var1, var11)) {
         BlockState var15 = var9.fence.defaultBlockState();
         if (rail(var2, var3 - 1, var4)) {
            var15 = (BlockState)var15.setValue(var2.alongX ? FenceBlock.WEST : FenceBlock.NORTH, true);
         }

         if (rail(var2, var3 + 1, var4)) {
            var15 = (BlockState)var15.setValue(var2.alongX ? FenceBlock.EAST : FenceBlock.SOUTH, true);
         }

         var1.setBlock(var11, var15, 2);
         if (!free(var1, var12)) {
            return;
         }

         int var14 = var10 ? 100 : (new int[]{55, 25, 10, 0})[var2.state];
         if ((var7 || var10 && var3 % 12 == 0) && roll(var2, var3, var4, 12, 100) < var14) {
            var1.setBlock(var12, Blocks.LANTERN.defaultBlockState(), 2);
         } else if (!var10 && roll(var2, var3, var4, 13, 100) < 7) {
            var1.setBlock(var12, (BlockState)var9.leaves.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true), 2);
         }
      } else if (var8 && !var10 && dry(var1, var11)) {
         int var13 = roll(var2, var3, var4, 14, 100);
         if (var13 < 8) {
            var1.setBlock(var11, Blocks.COBWEB.defaultBlockState(), 2);
         } else if (var13 < 55 && !var1.getBlockState(new BlockPos(var5, var2.y, var6)).canBeReplaced()) {
            var1.setBlock(var11, Blocks.MOSS_CARPET.defaultBlockState(), 2);
         }
      }

   }

   private void rubble(WorldGenLevel var1, Plan var2, int var3, int var4, int var5, int var6) {
      for(int var7 = 1; var7 < 64; ++var7) {
         BlockPos var8 = new BlockPos(var5, var2.y - var7, var6);
         if (!dry(var1, var8)) {
            return;
         }

         if (!free(var1, new BlockPos(var5, var2.y - var7 - 1, var6))) {
            var1.setBlock(var8, var2.wood.slab.defaultBlockState(), 2);
            return;
         }
      }

   }

   static record Wood(Block planks, Block slab, Block fence, Block log, Block leaves, Block stairs) {
   }

   static record Plan(boolean alongX, int x, int z, int y, int span, int state, long salt, Wood wood, int stairA, int stairB) {
   }

   private interface Terrain {
      int height(int var1, int var2);
   }
}
