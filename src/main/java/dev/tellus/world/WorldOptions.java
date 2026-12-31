package dev.tellus.world;

import java.util.Locale;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.WorldGenLevel;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.common.TranslatableEnum;

/** The mod's own settings that concern every world ({@code config/tellus_orogeny-common.toml}, or Mods, Tellus Orogeny, Config). They count for land made from then on. */
public final class WorldOptions {
    public enum Often implements TranslatableEnum {
        OFF, RARE, USUAL, OFTEN;

        @Override
        public Component getTranslatedName() {
            return Component.translatable("tellus_orogeny.configuration.small_buildings." + name().toLowerCase(Locale.ROOT));
        }
    }

    private static final ModConfigSpec.EnumValue<Often> BUILDINGS;
    /** Whether Distant Horizons gets its distance from the engine: see {@link FarLand}. */
    static final ModConfigSpec.BooleanValue FAR_LAND;
    public static final ModConfigSpec SPEC;

    static {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();
        BUILDINGS = b.comment("Bridges, camps, fishers' huts, ruins and wells on new land. In a world with Generate Structures off there are none.")
                .translation("tellus_orogeny.configuration.small_buildings").defineEnum("small_buildings", Often.USUAL);
        FAR_LAND = b.comment("With Distant Horizons: the far land comes straight from Tellus, many times faster, without buildings and with trees that only look alike. Off: it is built from whole chunks. Counts after the world is opened again.")
                .translation("tellus_orogeny.configuration.far_land").define("far_land", true);
        SPEC = b.build();
    }

    private WorldOptions() {}

    /** How often there are small buildings. The world's own switch for structures counts here too. */
    public static Often buildings(WorldGenLevel level) {
        return level.getLevel().getServer().getWorldData().worldGenOptions().generateStructures() ? BUILDINGS.get() : Often.OFF;
    }
}
