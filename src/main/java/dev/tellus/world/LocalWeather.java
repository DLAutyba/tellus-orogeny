package dev.tellus.world;

import dev.tellus.Tellus;
import dev.tellus.engine.Rains;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.Util;
import net.minecraft.network.protocol.game.ClientboundGameEventPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.storage.ServerLevelData;
import net.neoforged.neoforge.event.entity.player.CanContinueSleepingEvent;
import net.neoforged.neoforge.event.entity.player.CanPlayerSleepEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.SleepFinishedTimeEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

/**
 * Weather that differs from country to country in the worlds of the mod (see {@link Rains}): every player has the rain
 * of the place where they are, and fire, crops, cauldrons, snow and lightning go by the rain of theirs (the mixins
 * that call this class).
 *
 * <p>The game's own weather, which is the same all over the world, stays clear meanwhile. It comes only when somebody
 * asks for it: {@code /weather} counts everywhere until its time is over, and so it does for good when the rule
 * {@code doWeatherCycle} is off.
 */
public final class LocalWeather {
    private LocalWeather() {}

    /** How often it rains, in percent of the usual; 0: the game's own weather. */
    private static GameRules.Key<GameRules.IntegerValue> rule;

    public static void addRule() {
        rule = GameRules.register("tellusLocalWeather", GameRules.Category.UPDATES, GameRules.IntegerValue.create(100));
    }

    /** A square of the world this wide (a power of two) has one weather for all that is not a player. */
    private static final int SQUARE = 6;
    /** For so many ticks a square keeps it. */
    private static final int KEEP = 40;

    private static final class Square {
        volatile Rains.Place place;
        volatile long until = Long.MIN_VALUE;
        volatile boolean rain, thunder;
    }

    /** What a player was told last. */
    private static final class Told {
        ServerLevel level;
        float rain, thunder, rainTo, thunderTo;
    }

    /** The weather of one generator. */
    static final class Sky {
        private volatile Rains rains;
        /** How much further the weather is than the time of the game: a night slept through counts. (Not saved.) */
        private volatile long ahead;
        private final Map<Long, Square> squares = new ConcurrentHashMap<>();
        private final Map<UUID, Told> told = new HashMap<>();

        void clear() {
            squares.clear();
        }
    }

    private static Sky sky(ServerLevel level) {
        return level.getChunkSource().getGenerator() instanceof TellusChunkGenerator g ? g.sky : null;
    }

    /** Whether the weather is by country now: no command and no rule stands against it. */
    private static boolean local(ServerLevel level) {
        return level.getGameRules().getInt(rule) > 0 && level.getGameRules().getBoolean(GameRules.RULE_WEATHER_CYCLE)
                && !level.getLevelData().isRaining() && ((ServerLevelData) level.getLevelData()).getClearWeatherTime() <= 0;
    }

    private static double often(ServerLevel level) {
        return Math.min(1000, level.getGameRules().getInt(rule)) / 100.0;
    }

    /** The square of a place. The engine is never asked on the server's own thread: until its answer comes the place is dry. */
    private static Square square(ServerLevel level, Sky sky, int x, int z) {
        long key = dev.tellus.engine.Hash.key(x >> SQUARE, z >> SQUARE);
        Square s = sky.squares.get(key);
        if (s != null) return s;
        // (Only a part goes: with all of it the rain would stop everywhere for a moment.)
        if (sky.squares.size() > 20000) sky.squares.keySet().removeIf(k -> k != key && java.util.concurrent.ThreadLocalRandom.current().nextInt(4) == 0);
        Square made = new Square(), other = sky.squares.putIfAbsent(key, made);
        if (other != null) return other;
        TellusChunkGenerator generator = (TellusChunkGenerator) level.getChunkSource().getGenerator();
        var state = level.getChunkSource().randomState();
        Util.backgroundExecutor().execute(() -> {
            try {
                Rains r = sky.rains;
                if (r == null) synchronized (sky) {
                    if ((r = sky.rains) == null) sky.rains = r = generator.engine(state).rains();
                }
                made.place = r.place(((x >> SQUARE) + 0.5) * (1 << SQUARE), ((z >> SQUARE) + 0.5) * (1 << SQUARE));
            } catch (RuntimeException e) {
                Tellus.LOGGER.warn("No weather at {} {}", x, z, e);
            }
        });
        return made;
    }

    private static Square now(ServerLevel level, Sky sky, int x, int z) {
        Square s = square(level, sky, x, z);
        long time = level.getGameTime() + sky.ahead;
        Rains.Place p = s.place;
        if (p != null && (time >= s.until || time < s.until - KEEP)) {
            Rains r = sky.rains;
            double mx = ((x >> SQUARE) + 0.5) * (1 << SQUARE), mz = ((z >> SQUARE) + 0.5) * (1 << SQUARE), rain = r.rain(p, mx, mz, time, often(level));
            s.rain = rain > 0.2;
            s.thunder = rain > 0.8 && r.thunder(p, mx, mz, time);
            s.until = time + KEEP;
        }
        return s;
    }

    /** Whether it rains (or snows) over a place; {@code world}: what the game itself would say. */
    public static boolean raining(ServerLevel level, int x, int z, boolean world) {
        Sky sky = sky(level);
        return sky == null || !local(level) ? world : now(level, sky, x, z).rain;
    }

    public static boolean thundering(ServerLevel level, int x, int z, boolean world) {
        Sky sky = sky(level);
        return sky == null || !local(level) ? world : now(level, sky, x, z).thunder;
    }

    static void beforeLevelTick(LevelTickEvent.Pre event) {
        if (!(event.getLevel() instanceof ServerLevel level) || sky(level) == null || !local(level)) return;
        // (So the rain of the whole world never begins by itself.)
        ServerLevelData data = (ServerLevelData) level.getLevelData();
        if (data.getRainTime() <= 1) data.setRainTime(12000);
    }

    static void afterLevelTick(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        Sky sky = sky(level);
        if (sky == null) return;
        boolean local = local(level);
        long time = level.getGameTime();
        // (While the weather of the world changes, the game tells it to everyone here in each tick.)
        boolean spoken = level.getRainLevel(0) != level.getRainLevel(1) || level.getThunderLevel(0) != level.getThunderLevel(1);
        for (ServerPlayer player : level.players()) {
            Told t = sky.told.computeIfAbsent(player.getUUID(), id -> new Told());
            boolean fresh = t.level != level;
            if (fresh || !local || (time + player.getId()) % 20 == 0) {
                double rain = level.getLevelData().isRaining() ? 1 : 0;
                boolean thunder = level.getLevelData().isThundering();
                if (local) {
                    int x = player.getBlockX(), z = player.getBlockZ();
                    Rains.Place p = square(level, sky, x, z).place;
                    rain = p == null ? 0 : sky.rains.rain(p, x, z, time + sky.ahead, often(level));
                    thunder = rain > 0.8 && sky.rains.thunder(p, x, z, time + sky.ahead);
                }
                t.rainTo = (float) rain;
                t.thunderTo = thunder ? 1 : 0;
            }
            float rain = fresh ? t.rainTo : Mth.approach(t.rain, t.rainTo, 0.01F), thunder = fresh ? t.thunderTo : Mth.approach(t.thunder, t.thunderTo, 0.01F);
            boolean again = fresh || spoken || (time + player.getId()) % 100 == 0;
            if (again || rain != t.rain) player.connection.send(new ClientboundGameEventPacket(ClientboundGameEventPacket.RAIN_LEVEL_CHANGE, rain));
            if (again || thunder != t.thunder) player.connection.send(new ClientboundGameEventPacket(ClientboundGameEventPacket.THUNDER_LEVEL_CHANGE, thunder));
            t.level = level;
            t.rain = rain;
            t.thunder = thunder;
        }
    }

    /** Forget what a player knew: their game begins with the weather of the world again. */
    private static void forget(ServerPlayer player) {
        for (ServerLevel level : player.server.getAllLevels()) {
            Sky sky = sky(level);
            if (sky != null) sky.told.remove(player.getUUID());
        }
    }

    /** In a thunderstorm one can sleep by day, too: the game asks only for the weather of the whole world. */
    static void onSleep(CanPlayerSleepEvent event) {
        ServerPlayer p = event.getEntity();
        if (event.getProblem() != Player.BedSleepingProblem.NOT_POSSIBLE_NOW || !stormOver(p)) return;
        // (The last of the game's own questions, which it did not come to.)
        var at = net.minecraft.world.phys.Vec3.atBottomCenterOf(event.getPos());
        boolean watched = !p.isCreative() && !p.level().getEntitiesOfClass(Monster.class, new net.minecraft.world.phys.AABB(at, at).inflate(8, 5, 8), m -> m.isPreventingPlayerRest(p)).isEmpty();
        event.setProblem(watched ? Player.BedSleepingProblem.NOT_SAFE : null);
    }

    static void onStillAsleep(CanContinueSleepingEvent event) {
        if (event.getProblem() == Player.BedSleepingProblem.NOT_POSSIBLE_NOW && event.getEntity() instanceof ServerPlayer p && stormOver(p)) event.setContinueSleeping(true);
    }

    private static boolean stormOver(ServerPlayer p) {
        return thundering(p.serverLevel(), p.getBlockX(), p.getBlockZ(), false);
    }

    static void onSlept(SleepFinishedTimeEvent event) {
        if (event.getLevel() instanceof ServerLevel level && sky(level) != null) sky(level).ahead += Math.max(0, event.getNewTime() - level.getDayTime());
    }

    static void onLeave(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer p) forget(p);
    }

    static void onRespawn(PlayerEvent.PlayerRespawnEvent event) {
        if (event.getEntity() instanceof ServerPlayer p) forget(p);
    }

    static void onChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer p) forget(p);
    }

    public static void listen(net.neoforged.bus.api.IEventBus bus) {
        bus.addListener(LocalWeather::beforeLevelTick);
        bus.addListener(LocalWeather::afterLevelTick);
        bus.addListener(LocalWeather::onSleep);
        bus.addListener(LocalWeather::onStillAsleep);
        bus.addListener(LocalWeather::onSlept);
        bus.addListener(LocalWeather::onLeave);
        bus.addListener(LocalWeather::onRespawn);
        bus.addListener(LocalWeather::onChangedDimension);
    }
}
