package dev.tellus.world;

import dev.tellus.Tellus;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.saveddata.SavedData;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Pregeneration: when a Tellus world first starts, the chunks around spawn are generated in the
 * background, nearest first, while the player can already play. Progress is saved, so it goes on
 * after a restart; once done it never runs again. The radius is chosen on the settings screen.
 */
public final class Pregen {
    private static final TicketType<ChunkPos> TICKET = TicketType.create("tellus_orogeny_pregen", Comparator.comparingLong(ChunkPos::toLong));
    /** Ticks of 50 ms: slower than this, the server is busy and no new chunks are asked for. */
    private static final long BUSY_TICK_NANOS = 45_000_000L;
    private static Task task;

    private Pregen() {}

    public static void onServerStarted(ServerStartedEvent event) {
        ServerLevel level = event.getServer().overworld();
        if (!(level.getChunkSource().getGenerator() instanceof TellusChunkGenerator gen) || gen.pregenRadius() <= 0) return;
        State state = level.getDataStorage().computeIfAbsent(new SavedData.Factory<>(State::new, State::load), "tellus_orogeny_pregen");
        int r = gen.pregenRadius();
        long total = (2L * r + 1) * (2L * r + 1);
        if (state.next >= total) return;
        task = new Task(level, state, new ChunkPos(level.getSharedSpawnPos()), total);
        Tellus.LOGGER.info("Tellus pregeneration: {} chunks around {} (from {})", total, task.center, state.next);
    }

    public static void onServerTick(ServerTickEvent.Post event) {
        // (Left over from a world that crashed: not in the next one.)
        if (task != null && task.level.getServer() != event.getServer()) task = null;
        if (task != null && task.tick(event.getServer())) task = null;
    }

    public static void onServerStopping(ServerStoppingEvent event) {
        if (task != null) task.stop();
        task = null;
    }

    private static final class Task {
        final ServerLevel level;
        final State state;
        final ChunkPos center;
        final long total;
        final int maxInFlight = Math.max(4, Math.min(32, Runtime.getRuntime().availableProcessors() * 2));
        final Map<Long, ChunkPos> inFlight = new HashMap<>();
        final ConcurrentLinkedQueue<Long> finished = new ConcurrentLinkedQueue<>();
        long next, done, doneAtStart;
        long startNanos = System.nanoTime();
        int ticks;

        Task(ServerLevel level, State state, ChunkPos center, long total) {
            this.level = level;
            this.state = state;
            this.center = center;
            this.total = total;
            this.next = state.next;
            this.done = state.next;
            this.doneAtStart = state.next;
        }

        /** True when finished. */
        boolean tick(MinecraftServer server) {
            ServerChunkCache chunks = level.getChunkSource();
            Long idx;
            while ((idx = finished.poll()) != null) {
                ChunkPos pos = inFlight.remove(idx);
                if (pos != null) chunks.removeRegionTicket(TICKET, pos, 0, pos);
                done++;
            }
            boolean busy = server.getAverageTickTimeNanos() > BUSY_TICK_NANOS;
            while (!busy && inFlight.size() < maxInFlight && next < total) {
                int[] o = SpiralOrder.at(next);
                ChunkPos pos = new ChunkPos(center.x + o[0], center.z + o[1]);
                long i = next++;
                inFlight.put(i, pos);
                chunks.addRegionTicket(TICKET, pos, 0, pos);
                chunks.getChunkFuture(pos.x, pos.z, ChunkStatus.FULL, true).whenComplete((r, t) -> finished.add(i));
            }
            if (++ticks % 20 == 0) save();
            boolean end = next >= total && inFlight.isEmpty();
            if (ticks % 100 == 0 || end) report(server, end);
            if (end) {
                state.next = total;
                state.setDirty();
                Tellus.LOGGER.info("Tellus pregeneration done: {} chunks", total);
            }
            return end;
        }

        void save() {
            long resume = next;
            for (long i : inFlight.keySet()) resume = Math.min(resume, i);
            state.next = resume;
            state.setDirty();
        }

        void report(MinecraftServer server, boolean end) {
            Component msg;
            if (end) {
                msg = Component.translatable("tellus_orogeny.pregen.done", total);
            } else {
                double secs = Math.max(1e-3, (System.nanoTime() - startNanos) / 1e9);
                long rate = Math.round((done - doneAtStart) / secs);
                msg = Component.translatable("tellus_orogeny.pregen.progress", done * 100 / total, done, total, rate);
            }
            for (ServerPlayer p : server.getPlayerList().getPlayers()) p.displayClientMessage(msg, true);
            if (ticks % 1200 == 0) Tellus.LOGGER.info("Tellus pregeneration: {}/{} chunks", done, total);
        }

        void stop() {
            save();
            ServerChunkCache chunks = level.getChunkSource();
            for (ChunkPos pos : inFlight.values()) chunks.removeRegionTicket(TICKET, pos, 0, pos);
            inFlight.clear();
        }
    }

    /** How far the pregeneration got, kept with the world. */
    static final class State extends SavedData {
        long next;

        static State load(CompoundTag tag, HolderLookup.Provider registries) {
            State s = new State();
            s.next = tag.getLong("next");
            return s;
        }

        @Override
        public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
            tag.putLong("next", next);
            return tag;
        }
    }
}
