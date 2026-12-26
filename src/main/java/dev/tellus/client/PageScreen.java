package dev.tellus.client;

import dev.tellus.engine.EngineSettings;
import dev.tellus.world.PlacePage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/** The geographer's page: the name of the place, a cut through the land from west to east, and its story. The game goes on behind it. */
public final class PageScreen extends Screen {
    private final PlacePage.Page page;
    private final int[] ground, water;

    private PageScreen(PlacePage.Page page) {
        super(page.title());
        this.page = page;
        int n = page.cut().length / 4;
        ground = new int[n];
        water = new int[n];
        for (int i = 0; i < n; i++) {
            ground[i] = (short) ((page.cut()[4 * i] & 255) << 8 | page.cut()[4 * i + 1] & 255);
            water[i] = (short) ((page.cut()[4 * i + 2] & 255) << 8 | page.cut()[4 * i + 3] & 255);
        }
    }

    public static void open(PlacePage.Page page) {
        Minecraft game = Minecraft.getInstance();
        if (game.screen == null || game.screen instanceof PageScreen) game.setScreen(new PageScreen(page));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        if (TellusClient.PAGE.matches(key, scan) || minecraft.options.keyInventory.matches(key, scan)) {
            onClose();
            return true;
        }
        return super.keyPressed(key, scan, modifiers);
    }

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        int w = Math.min(340, width - 20), inner = w - 20, cut = Math.min(90, height / 3), text = 0;
        for (Component l : page.lines()) text += 10 * font.split(l, inner).size() + 3;
        int h = Math.min(height - 8, 30 + cut + 22 + text), x = (width - w) / 2, y = (height - h) / 2;
        g.fill(x - 1, y - 1, x + w + 1, y + h + 1, Palette.LINE);
        g.fill(x, y, x + w, y + h, 0xE8141619);
        g.drawCenteredString(font, title, width / 2, y + 7, Palette.TEXT);
        Palette.layers(g, x, x + w, y + 20);
        // (Hundreds of narrow strips: all at once, or each of them is a journey to the graphics card.)
        g.drawManaged(() -> cut(g, x + 10, y + 32, inner, cut));
        int at = y + 32 + cut + 4;
        g.drawString(font, Component.translatable("tellus_orogeny.page.west"), x + 10, at, Palette.FAINT, false);
        Component far = Component.translatable("tellus_orogeny.page.wide", ground.length * page.step());
        g.drawCenteredString(font, far, width / 2, at, Palette.FAINT);
        Component east = Component.translatable("tellus_orogeny.page.east");
        g.drawString(font, east, x + w - 10 - font.width(east), at, Palette.FAINT, false);
        at += 14;
        for (Component l : page.lines()) {
            for (FormattedCharSequence s : font.split(l, inner)) {
                if (at + 9 > y + h) return;
                g.drawString(font, s, x + 10, at, Palette.TEXT, false);
                at += 10;
            }
            at += 3;
        }
    }

    /** The land cut open: soil, folded layers of rock below it, water, and where one stands. */
    private void cut(GuiGraphics g, int x, int y, int w, int h) {
        g.fill(x, y, x + w, y + h, 0xFF9DB6C4);
        if (ground.length < 2) return;
        int low = Integer.MAX_VALUE, high = Integer.MIN_VALUE;
        for (int i = 0; i < ground.length; i++) {
            low = Math.min(low, ground[i]);
            high = Math.max(high, water[i]);
        }
        low = Math.min(low, EngineSettings.SEA_LEVEL) - 12;
        high = Math.max(high + 12, low + 70);
        double unit = h / (double) (high - low);
        for (int i = 0; i < w; i++) {
            double at = i * (ground.length - 1.0) / (w - 1), f = at - (int) at;
            int a = (int) at, b = Math.min(ground.length - 1, a + 1);
            double top = ground[a] + (ground[b] - ground[a]) * f;
            // (Water only over a column that has some, or every slope would be dotted with it.)
            int near = f < 0.5 ? a : b, level = water[near] > ground[near] ? water[near] : Integer.MIN_VALUE, land = y + h - (int) Math.round((top - low) * unit);
            if (level > top) g.fill(x + i, y + h - (int) Math.round((level - low) * unit), x + i + 1, land, 0xFF3A6EA5);
            // (Pieces of one colour are drawn at once.)
            int from = Math.min(land + (level > top ? 1 : 2), y + h);
            g.fill(x + i, land, x + i + 1, from, level > top ? 0xFFCDBE91 : top > EngineSettings.SEA_LEVEL + 190 ? 0xFFF0F2F4 : 0xFF6E9B45);
            double fold = 7 * Math.sin(i / 38.0) + 3 * Math.sin(i / 13.0 + 1);
            int start = from, last = -1;
            for (int py = from; py <= y + h; py++) {
                int now = py == y + h ? -2 : Math.floorMod((int) Math.floor((py - y + fold) / 6), 6);
                if (now != last && last != -1) {
                    g.fill(x + i, start, x + i + 1, py, Palette.layer(last));
                    start = py;
                }
                last = now;
            }
        }
        int mid = x + w / 2, stand = y + h - (int) Math.round((Math.max(ground[ground.length / 2], water[ground.length / 2]) - low) * unit);
        g.fill(mid, Math.max(y, stand - 12), mid + 1, stand, 0xFF141619);
        g.fill(mid + 1, Math.max(y, stand - 12), mid + 7, Math.max(y, stand - 12) + 4, Palette.accent());
    }
}
