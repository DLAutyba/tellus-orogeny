package dev.tellus.feature;

import net.minecraft.world.level.WorldGenLevel;

final class Waterfalls {
   private Waterfalls() {
   }

   static boolean place(WorldGenLevel var0, int var1, int var2) {
      boolean var3 = WaterfallsOrig.place(var0, var1, var2);
      boolean var4 = false;

      try {
         var4 = RiverWater.place(var0, var1, var2);
      } catch (Throwable var6) {
      }

      return var3 || var4;
   }
}
