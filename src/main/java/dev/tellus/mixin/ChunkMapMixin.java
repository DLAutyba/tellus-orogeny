package dev.tellus.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalIntRef;
import java.util.Queue;
import net.minecraft.server.level.ChunkMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Mends a fault of the game: a world that never closed. A chunk still in work puts itself back into the queue of
 * chunks to unload, and while closing the game empties that queue without a limit of time. So the main thread went
 * round for ever over a chunk that only the main thread could have finished. Now one pass takes only what waited in
 * the queue when it began; the rest has its turn after the other work.
 *
 * <p>Like the others it is optional (see the config): where another mod has replaced this code, it does nothing.
 */
@Mixin(ChunkMap.class)
abstract class ChunkMapMixin {
    @WrapOperation(method = "processUnloads", at = @At(value = "INVOKE", target = "Ljava/util/Queue;poll()Ljava/lang/Object;"))
    private Object tellus$onlyWhatWaited(Queue<?> queue, Operation<Object> poll, @Share("left") LocalIntRef left) {
        // (0 at first; then one more than may still be taken.)
        if (left.get() == 0) left.set(queue.size() + 1);
        if (left.get() == 1) return null;
        left.set(left.get() - 1);
        return poll.call(queue);
    }
}
