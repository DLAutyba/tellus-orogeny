package dev.tellus.engine;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * Tiles that take long to make and that several threads need at once. The first thread that asks
 * for one makes it; whoever asks meanwhile takes a hand instead of making the same again, and a few
 * quiet helpers join in. (Before, eight threads that came into a new country made its rivers eight
 * times over, and all of them waited for as long as one alone.)
 *
 * <p>What comes out does not depend on who did what: the parts of a loop write each its own places
 * and read nothing that another part writes.
 *
 * <p>Nobody can wait in a circle: while a tile is made, only tiles of kinds further down are asked
 * for. Rivers ask the climate and the big shapes, erosion the big shapes, and those ask nobody.
 */
final class Teams<T> {
    private static final int CORES = Runtime.getRuntime().availableProcessors();
    /** Threads that help besides those that need the tile: three on four cores, five from eight on. */
    private static final int HELPERS = Math.min(5, Math.min(CORES - 1, CORES / 2 + 1));
    private static final ThreadPoolExecutor POOL = pool();

    /** Makes a tile and puts it where the finished ones are kept. */
    interface Maker<T> {
        T make(Team<T> team);
    }

    /** Works on the rows from {@code from} to {@code to} - 1. */
    interface Strip {
        void work(int from, int to);
    }

    private final ConcurrentHashMap<Long, Team<T>> making = new ConcurrentHashMap<>();

    /** The tile of this key, for a thread that did not find it; {@code found} looks once more (null: still not there). */
    T get(long key, Supplier<T> found, Maker<T> maker) {
        Team<T> mine = new Team<>(), other = making.putIfAbsent(key, mine);
        if (other != null) return other.result();
        try {
            T tile = found.get(); // it may have been finished a moment ago
            if (tile == null) tile = maker.make(mine);
            mine.finish(tile, null);
            return tile;
        } catch (RuntimeException | Error e) {
            mine.finish(null, e);
            throw e;
        } finally {
            making.remove(key, mine);
        }
    }

    /** The threads at work on one tile. */
    static final class Team<T> {
        private Loop loop;
        private T result;
        private Throwable failed;
        private boolean ready;

        /** For the thread that makes the tile: does parts 0 to n - 1 of the job, together with everybody who waits for the tile. */
        void each(int n, IntConsumer job) {
            Loop l = new Loop(n, job);
            synchronized (this) {
                loop = l;
                notifyAll();
            }
            for (int q = Math.min(HELPERS, n - 1); q > 0; q--) POOL.execute(l);
            l.run();
            l.finish();
        }

        /** The same for n rows, handed out in strips. */
        void rows(int n, int strips, Strip job) {
            each(strips, q -> job.work(n * q / strips, n * (q + 1) / strips));
        }

        private synchronized void finish(T tile, Throwable e) {
            result = tile;
            failed = e;
            ready = true;
            notifyAll();
        }

        /** For everybody else: helps as long as there is something to do. */
        private T result() {
            while (true) {
                Loop l;
                synchronized (this) {
                    pause(this, () -> ready || loop != null && loop.next.get() < loop.parts);
                    if (failed != null) throw new IllegalStateException("The thread that made this tile failed", failed);
                    if (ready) return result;
                    l = loop;
                }
                l.run();
            }
        }
    }

    private static final class Loop implements Runnable {
        final int parts;
        /** (Let go of when all is done: a helper may find this loop in its queue much later, and it held on to all the land the job knew.) */
        private IntConsumer job;
        final AtomicInteger next = new AtomicInteger();
        private int done;
        private Throwable failed;

        Loop(int parts, IntConsumer job) {
            this.parts = parts;
            this.job = job;
        }

        /** Takes parts until none is left. */
        @Override
        public void run() {
            for (int part; (part = next.getAndIncrement()) < parts; ) {
                Throwable bad = null;
                try {
                    job.accept(part);
                } catch (Throwable e) {
                    bad = e;
                }
                synchronized (this) {
                    if (bad != null) failed = bad;
                    if (++done == parts) notifyAll();
                }
            }
        }

        /** Waits for the parts that others have taken. */
        synchronized void finish() {
            pause(this, () -> done == parts);
            job = null;
            if (failed != null) throw new IllegalStateException("A part of a tile failed", failed);
        }
    }

    /** Waits, holding the lock, until something is true. A server that is stopping may interrupt us: the tile is finished all the same. */
    private static void pause(Object lock, java.util.function.BooleanSupplier until) {
        boolean interrupted = false;
        while (!until.getAsBoolean()) {
            try {
                lock.wait();
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    private static ThreadPoolExecutor pool() {
        int n = Math.max(1, HELPERS);
        ThreadPoolExecutor pool = new ThreadPoolExecutor(n, n, 10, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), job -> {
            Thread t = new Thread(job, "Tellus helper");
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY - 1);
            return t;
        });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }
}
