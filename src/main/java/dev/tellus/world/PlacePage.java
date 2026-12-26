package dev.tellus.world;

import dev.tellus.Tellus;
import dev.tellus.engine.PlaceStory;
import dev.tellus.engine.TerrainEngine;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.commands.Commands;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameRules;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * The geographer's page: /tellus (or a key) tells why the land where a player stands looks as it does, with a cut
 * through it. And whoever comes into another range, to another river or lake reads its name for a moment.
 * The engine is asked aside, never on the thread of the server.
 */
public final class PlacePage {
    private PlacePage() {}

    private static GameRules.Key<GameRules.BooleanValue> rule;

    /** To a player: the page. The cut: heights of the ground and of the water on it, so many blocks apart. */
    public record Page(Component title, List<Component> lines, byte[] cut, int step) implements CustomPacketPayload {
        public static final Type<Page> TYPE = new Type<>(Tellus.id("page"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Page> CODEC = StreamCodec.composite(
                ComponentSerialization.STREAM_CODEC, Page::title, ComponentSerialization.STREAM_CODEC.apply(ByteBufCodecs.list(16)), Page::lines,
                ByteBufCodecs.byteArray(4 * PlaceStory.CUT).<RegistryFriendlyByteBuf>cast(), Page::cut, ByteBufCodecs.VAR_INT.<RegistryFriendlyByteBuf>cast(), Page::step, Page::new);

        @Override
        public Type<Page> type() {
            return TYPE;
        }
    }

    /** What a player was last told, and the names of the last places, so that a border does not repeat them. */
    private static final class Walk {
        private final ArrayDeque<Long> told = new ArrayDeque<>();
        private long maybe;
        private int x = Integer.MIN_VALUE, z;
        private volatile boolean asked;
        /** A page is being written for them: until it is there no other is begun. */
        private boolean writing;
    }

    private static final Map<UUID, Walk> WALKS = new ConcurrentHashMap<>();

    public static void addRule() {
        rule = GameRules.register("tellusPlaceNames", GameRules.Category.PLAYER, GameRules.BooleanValue.create(true));
    }

    public static void onCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("tellus").executes(c -> {
            ServerPlayer player = c.getSource().getPlayerOrException();
            if (!(player.serverLevel().getChunkSource().getGenerator() instanceof TellusChunkGenerator)) {
                c.getSource().sendFailure(Component.translatable("tellus_orogeny.page.elsewhere"));
                return 0;
            }
            show(player);
            return 1;
        }));
    }

    private static void show(ServerPlayer player) {
        Walk walk = WALKS.computeIfAbsent(player.getUUID(), id -> new Walk());
        if (walk.writing) return;
        walk.writing = true;
        ServerLevel level = player.serverLevel();
        TerrainEngine engine = engine(level);
        long seed = level.getSeed();
        int x = player.getBlockX(), z = player.getBlockZ();
        MinecraftServer server = level.getServer();
        CompletableFuture.supplyAsync(() -> PlaceStory.tell(engine, seed, x, z), Util.backgroundExecutor()).whenComplete((s, wrong) -> server.execute(() -> {
            walk.writing = false;
            if (wrong != null) {
                Tellus.LOGGER.warn("No page for {} {}", x, z, wrong);
                return;
            }
            if (player.hasDisconnected()) return;
            Component title = title(s);
            List<Component> lines = new ArrayList<>();
            for (PlaceStory.Line l : s.lines()) lines.add(text(l));
            if (player.connection.hasChannel(Page.TYPE)) {
                byte[] cut = new byte[4 * s.ground().length];
                for (int i = 0; i < s.ground().length; i++) {
                    int g = s.ground()[i], w = s.water()[i];
                    cut[4 * i] = (byte) (g >> 8);
                    cut[4 * i + 1] = (byte) g;
                    cut[4 * i + 2] = (byte) (w >> 8);
                    cut[4 * i + 3] = (byte) w;
                }
                PacketDistributor.sendToPlayer(player, new Page(title, lines, cut, s.step()));
            } else {
                // (Without the mod on their side: in the chat.)
                player.sendSystemMessage(title.copy().withStyle(ChatFormatting.GOLD));
                lines.forEach(player::sendSystemMessage);
            }
        }));
    }

    /** Every two seconds: is this another place than before? Only whoever moved is asked about. */
    public static void onPlayerTick(PlayerTickEvent.Post event) {
        if (event.getEntity().tickCount % 40 != 7 || !(event.getEntity() instanceof ServerPlayer player)) return;
        ServerLevel level = player.serverLevel();
        if (!(level.getChunkSource().getGenerator() instanceof TellusChunkGenerator) || !level.getGameRules().getBoolean(rule)) return;
        Walk w = WALKS.computeIfAbsent(player.getUUID(), id -> new Walk());
        int x = player.getBlockX(), z = player.getBlockZ();
        if (w.asked || w.x != Integer.MIN_VALUE && Math.abs(x - w.x) + Math.abs(z - w.z) < 12 || player.getY() < 40) return;
        w.x = x;
        w.z = z;
        w.asked = true;
        TerrainEngine engine = engine(level);
        long seed = level.getSeed();
        CompletableFuture.supplyAsync(() -> PlaceStory.place(engine, seed, x, z), Util.backgroundExecutor()).whenComplete((s, wrong) -> level.getServer().execute(() -> {
            w.asked = false;
            if (wrong != null || player.hasDisconnected() || s.kind() == PlaceStory.Kind.BROOK) return;
            long id = s.name().id();
            if (w.told.contains(id)) {
                w.maybe = id;
                return;
            }
            // (Told only when it holds for a second look; not for a corner that is crossed.)
            if (w.maybe != id) {
                w.maybe = id;
                w.x = Integer.MIN_VALUE;
                return;
            }
            w.told.addLast(id);
            if (w.told.size() > 12) w.told.removeFirst();
            player.displayClientMessage(title(s), true);
        }));
    }

    public static void onLeave(PlayerEvent.PlayerLoggedOutEvent event) {
        WALKS.remove(event.getEntity().getUUID());
    }

    public static void onStopped(ServerStoppedEvent event) {
        WALKS.clear();
    }

    private static TerrainEngine engine(ServerLevel level) {
        return ((TellusChunkGenerator) level.getChunkSource().getGenerator()).engine(level.getChunkSource().randomState());
    }

    private static Component title(PlaceStory.Story s) {
        return Component.translatable("tellus_orogeny.page.kind." + s.kind().name().toLowerCase(Locale.ROOT), name(s.name()));
    }

    /** The syllables are texts as well: everybody reads a name in the letters of their own language. */
    private static MutableComponent name(PlaceStory.Name n) {
        return Component.translatable("tellus_orogeny.name.a" + n.first()).append(Component.translatable("tellus_orogeny.name.b" + n.middle()))
                .append(Component.translatable("tellus_orogeny.name.c" + n.last()));
    }

    private static Component text(PlaceStory.Line l) {
        Object[] with = new Object[l.with().length];
        for (int i = 0; i < with.length; i++) with[i] = l.with()[i] instanceof PlaceStory.Name n ? name(n) : l.with()[i].toString();
        return Component.translatable("tellus_orogeny.page." + l.key(), with);
    }
}
