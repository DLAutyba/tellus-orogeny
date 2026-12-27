package dev.tellus.client;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * The colours of the mod: dark stone, warm white for what is read, and one mineral for what is chosen. The mineral is the
 * player's choice and is kept on their computer.
 */
public final class Palette {
    public enum Accent {
        RUST(0xFFB5653B), OCHRE(0xFFC79A3E), MOSS(0xFF6F8F4A), MALACHITE(0xFF2F8F74), GLACIER(0xFF5F9DB8), LAPIS(0xFF4668B8), AMETHYST(0xFF8A63B0), CHERRY(0xFFC27490), LIMESTONE(0xFFA9A498);

        final int colour;

        Accent(int colour) {
            this.colour = colour;
        }
    }

    static final int PANEL = 0xC0141619, LINE = 0xFF3B4046, FIELD = 0xFF24282D, OVER = 0xFF30363C, TEXT = 0xFFE8E4DC, FAINT = 0xFFA39E94;

    private static final ModConfigSpec.EnumValue<Accent> ACCENT;
    public static final ModConfigSpec SPEC;

    /** The Config button in the list of mods. */
    public static void screen(net.neoforged.fml.ModContainer mod) {
        mod.registerExtensionPoint(net.neoforged.neoforge.client.gui.IConfigScreenFactory.class, net.neoforged.neoforge.client.gui.ConfigurationScreen::new);
    }

    static {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();
        ACCENT = b.comment("The colour of the Tellus screens").defineEnum("accent", Accent.RUST);
        SPEC = b.build();
    }

    private Palette() {}

    static Accent chosen() {
        return SPEC.isLoaded() ? ACCENT.get() : Accent.RUST;
    }

    static int accent() {
        return chosen().colour;
    }

    static void choose(Accent a) {
        ACCENT.set(a);
        SPEC.save();
    }

    /** The layers under a title, from above: one of them is of the chosen mineral. */
    static int layer(int i) {
        return switch (i) {
            case 0 -> 0xFF8A8F94;
            case 1 -> 0xFF5E6368;
            case 2 -> accent();
            case 3 -> 0xFF75797D;
            case 4 -> 0xFFC9C2B2;
            default -> 0xFF4C5054;
        };
    }

    /** A strip of rock layers across the screen, a little folded. */
    static void layers(net.minecraft.client.gui.GuiGraphics g, int from, int to, int y) {
        // (Drawn at once, see PageScreen.)
        g.drawManaged(() -> {
            for (int x = from; x < to; x += 2) {
                int at = y + (int) Math.round(1.4 * Math.sin(x / 47.0) + 0.9 * Math.sin(x / 19.0 + 2));
                for (int i = 0; i < 6; i++) g.fill(x, at + i, Math.min(to, x + 2), at + i + 1, layer(i));
            }
        });
    }
}
