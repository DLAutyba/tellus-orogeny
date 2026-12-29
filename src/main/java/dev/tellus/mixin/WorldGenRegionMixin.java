package dev.tellus.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Every block that is read or set while a chunk is decorated asks anew for its chunk, nearly always the same as a moment
 * before. A region is used by one thread, for one step of one chunk, and its chunks do not change meanwhile; it is dropped
 * right after, and what is remembered here goes with it.
 */
@Mixin(WorldGenRegion.class)
abstract class WorldGenRegionMixin {
    /** The chunk in the middle and the eight around it, each once it was asked for. */
    @Unique
    private ChunkAccess[] tellus$near;
    @Unique
    private int tellus$x, tellus$z;

    @WrapMethod(method = "getChunk(II)Lnet/minecraft/world/level/chunk/ChunkAccess;")
    private ChunkAccess tellus$sameAsBefore(int x, int z, Operation<ChunkAccess> original) {
        ChunkAccess[] near = tellus$near;
        if (near == null) {
            ChunkPos middle = ((WorldGenRegion) (Object) this).getCenter();
            tellus$x = middle.x - 1;
            tellus$z = middle.z - 1;
            tellus$near = near = new ChunkAccess[9];
        }
        int i = x - tellus$x, j = z - tellus$z;
        if (i < 0 || j < 0 || i > 2 || j > 2) return original.call(x, z);
        ChunkAccess chunk = near[j * 3 + i];
        return chunk != null ? chunk : (near[j * 3 + i] = original.call(x, z));
    }
}
