package dev.tellus.world;

import dev.tellus.Tellus;
import dev.tellus.engine.TerrainEngine;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.Util;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.tick.EntityTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * The current of the rivers: it carries boats, things and swimmers down the river, the stronger the more power the
 * river has there (see {@link TerrainEngine.Column#power}). The water itself is still water for the game.
 *
 * <p>The engine is asked for a whole chunk at once and never on the server's own thread: in a world just opened its first
 * answer may take a while. Until it comes the water stands still. A player moves on their own computer, so they are
 * told what the current is where they are; without the mod there they only feel nothing of it.
 */
public final class RiverCurrent {
    private RiverCurrent() {}

    /** The strength of the current in percent, 0: none. */
    private static GameRules.Key<GameRules.IntegerValue> rule;

    /** To a player: how the current pushes where they are, in blocks per tick and tick, east and south. */
    public record Push(float x, float z) implements CustomPacketPayload {
        public static final Type<Push> TYPE = new Type<>(Tellus.id("current"));
        public static final StreamCodec<FriendlyByteBuf, Push> CODEC = StreamCodec.composite(
                ByteBufCodecs.FLOAT, Push::x, ByteBufCodecs.FLOAT, Push::z, Push::new);

        @Override
        public Type<Push> type() {
            return TYPE;
        }
    }

    public static void addRule() {
        rule = GameRules.register("tellusRiverCurrent", GameRules.Category.MISC, GameRules.IntegerValue.create(100));
    }

    /** Points of a chunk's field on each side, {@link #STEP} blocks apart. */
    private static final int SIDE = 9, STEP = 2;

    /** The current over a chunk: direction times strength at every point, and the top block of the river there. */
    private record Field(float[] x, float[] z, int[] top) {}

    /** No river in the chunk; and one that is being worked out. */
    private static final Field NONE = new Field(null, null, null), SOON = new Field(null, null, null);

    /** The fields of one generator. */
    static final class Fields {
        private final Map<Long, Field> known = new ConcurrentHashMap<>();

        void clear() {
            known.clear();
        }
    }

    private static Field field(ServerLevel level, TellusChunkGenerator generator, int cx, int cz) {
        Map<Long, Field> known = generator.currents.known;
        long key = ChunkPos.asLong(cx, cz);
        Field f = known.get(key);
        if (f != null) return f;
        // (Only a part goes: with all of it every river would stand still for a moment.)
        if (known.size() > 2000) known.keySet().removeIf(k -> java.util.concurrent.ThreadLocalRandom.current().nextInt(4) == 0);
        f = known.putIfAbsent(key, SOON);
        if (f != null) return f;
        TerrainEngine engine = generator.engine(level.getChunkSource().randomState());
        Util.backgroundExecutor().execute(() -> {
            Field made = NONE;
            try {
                made = make(engine, cx << 4, cz << 4);
            } finally {
                known.put(key, made);
            }
        });
        return SOON;
    }

    private static Field make(TerrainEngine engine, int x0, int z0) {
        Field f = new Field(new float[SIDE * SIDE], new float[SIDE * SIDE], new int[SIDE * SIDE]);
        TerrainEngine.Column c = new TerrainEngine.Column();
        boolean any = false;
        for (int i = 0; i < SIDE; i++) {
            for (int j = 0; j < SIDE; j++) {
                engine.sampleFar(x0 + i * STEP, z0 + j * STEP, c);
                int k = i * SIDE + j;
                // (Also where it goes through a hill.)
                boolean under = c.caveTop != 0 && c.caveWater > c.caveFloor;
                f.top[k] = under ? c.caveWater : c.waterTop;
                if (!under && (c.riverWidth <= 0 || c.lake || c.flood || c.dryBed || c.waterTop <= Math.floor(c.height))) continue;
                f.x[k] = (float) (c.flowX * (0.08 + 0.92 * c.power));
                f.z[k] = (float) (c.flowZ * (0.08 + 0.92 * c.power));
                any = true;
            }
        }
        return any ? f : NONE;
    }

    /** Direction times strength of the current at a place in the water, or null where there is none. */
    private static Vec3 at(ServerLevel level, Entity e) {
        if (!(level.getChunkSource().getGenerator() instanceof TellusChunkGenerator generator)) return null;
        int much = level.getGameRules().getInt(rule);
        if (much <= 0) return null;
        double x = e.getX() - 0.5, z = e.getZ() - 0.5;
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        Field f = field(level, generator, bx >> 4, bz >> 4);
        if (f.x == null) return null;
        double gx = (x - (bx >> 4 << 4)) / STEP, gz = (z - (bz >> 4 << 4)) / STEP;
        int i = Math.min(SIDE - 2, (int) gx), j = Math.min(SIDE - 2, (int) gz), k = i * SIDE + j;
        // (Not in a cave under the river, nor in what a player has built over it.)
        int top = f.top[(int) Math.min(SIDE - 1, Math.round(gx)) * SIDE + (int) Math.min(SIDE - 1, Math.round(gz))];
        if (e.getY() > top + 1.6 || e.getY() < top - 12) return null;
        double u = gx - i, v = gz - j, a = (1 - u) * (1 - v), b = (1 - u) * v, c = u * (1 - v), d = u * v, by = Math.min(much, 1000) / 100.0;
        double px = a * f.x[k] + b * f.x[k + 1] + c * f.x[k + SIDE] + d * f.x[k + SIDE + 1], pz = a * f.z[k] + b * f.z[k + 1] + c * f.z[k + SIDE] + d * f.z[k + SIDE + 1];
        return px == 0 && pz == 0 ? null : new Vec3(px * by, 0, pz * by);
    }

    /** What a boat, and what a swimmer gets of it every tick. (A boat drifts ten times that far in a tick, a swimmer five times.) */
    private static final double BOAT = 0.024, SWIMMER = 0.016;

    public static void onEntityTick(EntityTickEvent.Post event) {
        Entity e = event.getEntity();
        if (!(e.level() instanceof ServerLevel level) || rule == null) return;
        if (e instanceof ServerPlayer player) {
            if (player.tickCount % 4 == 0) tell(level, player);
            return;
        }
        boolean boat = e instanceof Boat;
        if (!boat && !(e instanceof ItemEntity) && !(e instanceof LivingEntity)) return;
        if (!e.isInWater() || e.isPassenger() || boat && e.getControllingPassenger() instanceof Player || !boat && !e.isPushedByFluid()) return;
        Vec3 flow = at(level, e);
        if (flow == null) return;
        // (Things and animals only up to the speed of the water: hardly anything slows down a thing that floats.)
        double strong = flow.horizontalDistance(), speed = 0.24 * strong, has = (e.getDeltaMovement().x * flow.x + e.getDeltaMovement().z * flow.z) / strong;
        double by = Math.min((boat ? BOAT : SWIMMER) * strong, speed - has);
        if (by > 0) e.setDeltaMovement(e.getDeltaMovement().add(flow.x / strong * by, 0, flow.z / strong * by));
    }

    /** What each player was told last. */
    private static final Map<ServerPlayer, Push> TOLD = new WeakHashMap<>();
    private static final Push STILL = new Push(0, 0);

    private static void tell(ServerLevel level, ServerPlayer player) {
        if (!player.connection.hasChannel(Push.TYPE)) return;
        Entity moves = player.getVehicle() == null ? player : player.getVehicle() instanceof Boat b && b.getControllingPassenger() == player ? b : null;
        Vec3 flow = moves == null || !moves.isInWater() || player.isSpectator() || player.getAbilities().flying ? null : at(level, moves);
        double by = moves == player ? SWIMMER : BOAT;
        Push push = flow == null ? STILL : new Push((float) (flow.x * by), (float) (flow.z * by)), last = TOLD.getOrDefault(player, STILL);
        if (Math.abs(push.x - last.x) + Math.abs(push.z - last.z) < (push == STILL ? 1e-6 : 0.0006)) return;
        TOLD.put(player, push);
        PacketDistributor.sendToPlayer(player, push);
    }
}
