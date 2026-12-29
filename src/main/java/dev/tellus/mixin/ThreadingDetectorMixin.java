package dev.tellus.mixin;

import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;
import java.util.concurrent.locks.Lock;
import net.minecraft.util.ThreadingDetector;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Every section of every chunk carries two of these guards, and the game gives each a semaphore and a lock of its own: 120 bytes,
 * hundreds of megabytes at a large view distance, more so in a tall world. Here the guard only remembers which thread is inside.
 * Two threads at once still end in the same error with both their traces.
 */
@Mixin(value = ThreadingDetector.class, priority = 1500)
abstract class ThreadingDetectorMixin {
    @Shadow @Final private String name;
    @Shadow @Final @Mutable private Semaphore lock;
    @Shadow @Final @Mutable private Lock stackTraceLock;
    /** Of the game: the thread that came too late. Here: the one that is inside, or null. */
    @Shadow private volatile Thread threadThatFailedToAcquire;
    @Unique private static final AtomicReferenceFieldUpdater<ThreadingDetector, Thread> tellus$INSIDE =
            AtomicReferenceFieldUpdater.newUpdater(ThreadingDetector.class, Thread.class, "threadThatFailedToAcquire");

    @Inject(method = "<init>", at = @At("RETURN"))
    private void tellus$light(String name, CallbackInfo info) {
        lock = null;
        stackTraceLock = null;
    }

    @Inject(method = "checkAndLock", at = @At("HEAD"), cancellable = true)
    private void tellus$enter(CallbackInfo info) {
        Thread now = Thread.currentThread();
        if (!tellus$INSIDE.compareAndSet((ThreadingDetector) (Object) this, null, now)) {
            throw ThreadingDetector.makeThreadingException(name, threadThatFailedToAcquire);
        }
        info.cancel();
    }

    @Inject(method = "checkAndUnlock", at = @At("HEAD"), cancellable = true)
    private void tellus$leave(CallbackInfo info) {
        threadThatFailedToAcquire = null;
        info.cancel();
    }
}
