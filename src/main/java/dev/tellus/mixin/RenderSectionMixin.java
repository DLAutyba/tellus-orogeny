package dev.tellus.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexBuffer;
import java.util.List;
import java.util.Map;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.chunk.RenderChunkRegion;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The game makes five buffers on the video card for every section in view, also for those of nothing but air, which are most of
 * them in a tall world. Here a section gets its buffers when it first has something to draw.
 */
@Mixin(SectionRenderDispatcher.RenderSection.class)
abstract class RenderSectionMixin {
    @Shadow @Final private Map<RenderType, VertexBuffer> buffers;

    @WrapOperation(method = "<init>", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/RenderType;chunkBufferLayers()Ljava/util/List;"))
    private List<RenderType> tellus$later(Operation<List<RenderType>> layers) {
        return List.of();
    }

    @WrapOperation(method = "createCompileTask", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/chunk/RenderRegionCache;createRegion(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/SectionPos;Z)Lnet/minecraft/client/renderer/chunk/RenderChunkRegion;"))
    private RenderChunkRegion tellus$now(RenderRegionCache cache, Level level, SectionPos at, boolean plain, Operation<RenderChunkRegion> create) {
        RenderChunkRegion region = create.call(cache, level, at, plain);
        if (region != null) tellus$make();
        return region;
    }

    @Inject(method = "getBuffer", at = @At("HEAD"))
    private void tellus$asked(RenderType type, CallbackInfoReturnable<VertexBuffer> info) {
        if (buffers.isEmpty() && RenderSystem.isOnRenderThread()) tellus$make();
    }

    @Unique
    private void tellus$make() {
        if (buffers.isEmpty()) for (RenderType t : RenderType.chunkBufferLayers()) buffers.put(t, new VertexBuffer(VertexBuffer.Usage.STATIC));
    }
}
