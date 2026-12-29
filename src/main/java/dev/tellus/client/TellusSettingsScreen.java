package dev.tellus.client;

import static dev.tellus.client.Palette.FAINT;
import static dev.tellus.client.Palette.FIELD;
import static dev.tellus.client.Palette.LINE;
import static dev.tellus.client.Palette.OVER;
import static dev.tellus.client.Palette.PANEL;
import static dev.tellus.client.Palette.TEXT;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.tellus.Tellus;
import dev.tellus.engine.EngineSettings;
import dev.tellus.engine.TerrainEngine;
import dev.tellus.engine.tools.MapColors;
import dev.tellus.world.EngineSeed;
import dev.tellus.world.TellusChunkGenerator;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.util.Mth;

/**
 * The "Customize" screen of the Tellus world type: presets, the numbers that shape the world, the
 * pregeneration radius, and a map of the world being made (the real seed), redrawn as you change
 * anything.
 */
public final class TellusSettingsScreen extends Screen {
    /** One number of {@link EngineSettings}: its key, range and step. */
    private record Param(String key, double min, double max, double step, boolean percent) {}

    private static final Param[] PARAMS = {
            new Param("plate_size", 6000, 24000, 500, false),
            new Param("land_fraction", 0.2, 0.8, 0.01, true),
            new Param("coast_noise", 0, 1, 0.05, true),
            new Param("belt_width", 1000, 4000, 100, false),
            new Param("mountain_height", 80, 600, 10, false),
            new Param("titan_height", 0, 350, 10, false),
            new Param("hill_height", 0, 140, 5, false),
            new Param("plateau_height", 0, 180, 5, false),
            new Param("river_width", 0.5, 2, 0.05, true),
            new Param("river_brooks", 0.3, 2.5, 0.1, true),
            new Param("river_falls", 0, 2.5, 0.1, true),
            new Param("river_fall_height", 0.5, 2.5, 0.1, true),
            new Param("merge", 0, 1, 0.05, true),
            new Param("canyons", 0, 2, 0.1, true),
            new Param("scale", 0.5, 2, 0.05, true),
            new Param("fjords", 0, 2, 0.1, true),
    };
    private static final String[] PRESETS = {"standard", "tall", "highlands", "archipelago", "continents", "plains"};
    private static final EngineSettings[] PRESET_VALUES = {
            EngineSettings.defaults(),
            EngineSettings.tall(),
            EngineSettings.highlands(),
            new EngineSettings(7000, 0.3, 1600, 220, 120, 50, 60, 0.85),
            EngineSettings.continents(),
            new EngineSettings(14000, 0.55, 1500, 150, 50, 30, 40, 0.5),
    };
    private static final int CUSTOM = PRESETS.length;
    private static final List<Integer> PREGEN = List.of(0, 16, 32, 48, 64, 96, 128);

    private static final int MAP = 192;
    /** The map does not leave the world. */
    private static final double MAP_EDGE = 29_000_000;
    private static final ResourceLocation MAP_TEXTURE = Tellus.id("settings_map"), NEW_TEXTURE = Tellus.id("settings_map_new");
    /** The map is worked out in squares of so many pixels, from the middle outwards. */
    private static final int SQUARE = 24, ACROSS = MAP / SQUARE;
    private static final int[] ORDER = IntStream.range(0, ACROSS * ACROSS).boxed()
            .sorted(java.util.Comparator.comparingDouble(q -> Math.hypot(q / ACROSS - (ACROSS - 1) / 2.0, q % ACROSS - (ACROSS - 1) / 2.0))).mapToInt(q -> q).toArray();

    private final CreateWorldScreen parent;
    private final TellusChunkGenerator generator;
    private final long engineSeed, worldSeed;
    private final double[] values = new double[PARAMS.length];
    private EngineSettings.Room room;
    private int pregen;
    private int preset;

    /** The map on the screen, and over it the squares of the next one that are ready. */
    private DynamicTexture map, fresh;
    /** Bumped on every change; a map made for an older one is thrown away. */
    private int wanted, shown = -1;
    private long redrawAt;
    private CompletableFuture<int[]> drawing;
    private int drawingFor;

    /** What the map shows: its centre, how many blocks it is wide, land or plates, and of which world. */
    private record View(double x, double z, double area, int kind, EngineSettings of) {}

    private static final String[] KINDS = {"land", "plates", "height", "warmth", "moisture"};
    /** How far the wheel can zoom, against the whole view. */
    private static final double CLOSEST = 1 / 16.0, FARTHEST = 4;
    private double centreX, centreZ, zoom = 1;
    private int kind;
    private boolean panning;
    /** What the picture on the screen shows. */
    private View shownView;
    /** What is being drawn now. */
    private Sketch sketch;

    /** A map on the way: its colours so far, 0 where nothing is yet. */
    private static final class Sketch {
        private final View view;
        private final int[] colours = new int[MAP * MAP];
        /** Squares that are ready. (Counted after their colours are written.) */
        private final AtomicInteger ready = new AtomicInteger();
        private int seen;
        /** Nobody waits for it any more. */
        private volatile boolean dropped;

        private Sketch(View view) {
            this.view = view;
        }
    }
    /** Kept while the numbers stay the same: moving the map is much faster then. */
    private TerrainEngine engine;

    /** The pages of the panel and which numbers of {@link #PARAMS} are on them. */
    private static final String[] TABS = {"presets", "plates", "mountains", "lowlands", "rivers", "start"};
    private static final int[][] ON_TAB = {{}, {0, 14, 1, 12, 2}, {3, 4, 5, 15}, {6, 7, 13}, {8, 9, 10, 11}, {}};
    private int tab;

    /** The land on the cards of the presets: heights of its profile, 5 is the sea. */
    private static final int[][] PROFILE = {
            {3, 4, 6, 7, 8, 13, 10, 15, 11, 8, 7, 8, 6, 4, 3},
            {4, 6, 7, 10, 16, 21, 17, 26, 20, 14, 17, 9, 7, 6, 3},
            {7, 10, 14, 11, 15, 12, 17, 13, 16, 12, 15, 11, 13, 9, 7},
            {2, 6, 3, 2, 7, 10, 4, 2, 3, 8, 6, 2, 3, 7, 2},
            {4, 6, 7, 7, 8, 11, 14, 10, 8, 7, 7, 9, 12, 8, 7},
            {6, 7, 7, 6, 7, 8, 7, 7, 6, 7, 7, 8, 7, 7, 6}};

    public TellusSettingsScreen(CreateWorldScreen parent, WorldCreationContext context, TellusChunkGenerator generator) {
        super(Component.translatable("tellus_orogeny.settings.title"));
        this.parent = parent;
        this.generator = generator;
        this.worldSeed = context.options().seed();
        this.engineSeed = EngineSeed.of(worldSeed);
        load(generator.settings());
        this.pregen = generator.pregenRadius();
        this.preset = matchPreset();
    }

    private void load(EngineSettings s) {
        double[] v = {s.plateSize(), s.landFraction(), s.coastNoise(), s.beltWidth(), s.mountainHeight(), s.titanHeight(),
                s.hillHeight(), s.plateauHeight(), s.rivers().width(), s.rivers().brooks(), s.rivers().falls(), s.rivers().fallHeight(),
                s.country().merge(), s.country().canyons(), s.country().scale(), s.country().fjords()};
        System.arraycopy(v, 0, values, 0, v.length);
        room = s.room();
    }

    private EngineSettings settings() {
        return new EngineSettings(values[0], values[1], values[3], values[4], values[5], values[6], values[7], values[2], room,
                new EngineSettings.Rivers(values[8], values[9], values[10], values[11]), new EngineSettings.Country(values[12], values[13], values[14], values[15]));
    }

    /** The high end of a slider: in a tall world there is room for higher mountains. */
    private double most(Param p) {
        return room == EngineSettings.Room.TALL && (p.key.equals("mountain_height") || p.key.equals("titan_height")) ? 2 * p.max : p.max;
    }

    private int matchPreset() {
        for (int i = 0; i < PRESETS.length; i++) {
            if (PRESET_VALUES[i].equals(settings())) return i;
        }
        return CUSTOM;
    }

    @Override
    protected void init() {
        if (map == null) {
            map = new DynamicTexture(MAP, MAP, true);
            minecraft.getTextureManager().register(MAP_TEXTURE, map);
            fresh = new DynamicTexture(MAP, MAP, true);
            minecraft.getTextureManager().register(NEW_TEXTURE, fresh);
            changed(0);
        }
        int size = mapSize();
        int x = panelX() + 6, w = panelWidth() - 12, y = 28;
        // The tabs share the width by the length of their names.
        int[] ends = new int[TABS.length + 1];
        for (int i = 0; i < TABS.length; i++) ends[i + 1] = ends[i] + 8 + font.width(Component.translatable("tellus_orogeny.settings.tab." + TABS[i]));
        for (int i = 0; i < TABS.length; i++) {
            int from = panelX() + panelWidth() * ends[i] / ends[TABS.length], to = panelX() + panelWidth() * ends[i + 1] / ends[TABS.length];
            addRenderableWidget(new Tab(from, y, to - from, i));
        }
        Flat kinds = addRenderableWidget(new Flat(20 + size - 64, 32, 60, Component.translatable("tellus_orogeny.settings.map." + KINDS[kind]), false, () -> {
            kind = (kind + 1) % KINDS.length;
            changed(0);
            rebuildWidgets();
        }));
        kinds.setTooltip(Tooltip.create(Component.translatable("tellus_orogeny.settings.map.tooltip")));
        y += 26;
        if (tab == 0) {
            int tall = cardHeight();
            for (int i = 0; i < PRESETS.length; i++) {
                addRenderableWidget(new Card(x + (i & 1) * (w / 2 + 2), y + (i >> 1) * (tall + 4), w / 2 - 2, tall, i));
            }
        }
        for (int i : ON_TAB[tab]) {
            addRenderableWidget(new ParamSlider(x, y, w, i));
            y += rowHeight();
        }
        if (tab == 5) addRenderableWidget(new PregenSlider(x, y, w)).setTooltip(Tooltip.create(Component.translatable("tellus_orogeny.settings.pregen.tooltip")));

        // The colour of the screens: a row of minerals in the corner.
        Palette.Accent[] minerals = Palette.Accent.values();
        for (int i = 0; i < minerals.length; i++) addRenderableWidget(new Mineral(width - 14 - 12 * (minerals.length - i), 3, minerals[i]));

        int by = height - 26, bw = 100;
        addRenderableWidget(new Flat(width / 2 - bw * 3 / 2 - 6, by, bw, CommonComponents.GUI_DONE, true, this::apply));
        addRenderableWidget(new Flat(width / 2 - bw / 2, by, bw, Component.translatable("tellus_orogeny.settings.reset"), false, () -> {
            load(EngineSettings.defaults());
            preset = 0;
            pregen = 0;
            changed(0);
            rebuildWidgets();
        }));
        addRenderableWidget(new Flat(width / 2 + bw / 2 + 6, by, bw, CommonComponents.GUI_CANCEL, false, this::onClose));
    }

    private static List<Integer> withOwn(int r) {
        List<Integer> l = new ArrayList<>(PREGEN);
        l.add(r);
        l.sort(Integer::compare);
        return l;
    }

    private int panelX() {
        return 20 + mapSize() + 14;
    }

    private int panelWidth() {
        return Math.min(270, width - panelX() - 14);
    }

    private int panelBottom() {
        return Math.min(height - 34, 28 + Math.max(mapSize(), 170));
    }

    private int cardHeight() {
        return Mth.clamp((panelBottom() - 54 - 34) / 3, 24, 60);
    }

    /** A slider and what it does, below it. */
    private int rowHeight() {
        return Mth.clamp((panelBottom() - 56) / Math.max(3, ON_TAB[tab].length), 29, 54);
    }

    private int mapSize() {
        return Mth.clamp(Math.min(height - 28 - 40, width / 2 - 30), 96, 384);
    }

    /** Something changed: redraw the map after a short pause (sliders move many steps). */
    private void changed(long delayMs) {
        wanted++;
        if (sketch != null) sketch.dropped = true;
        redrawAt = Util.getMillis() + delayMs;
    }

    @Override
    public void tick() {
        if (drawing != null && drawing.isDone()) {
            int[] px = null;
            try {
                px = drawing.getNow(null);
            } catch (java.util.concurrent.CompletionException | java.util.concurrent.CancellationException e) {
                // (The screen stays open without the map; the same settings are not tried again and again.)
                dev.tellus.Tellus.LOGGER.warn("The map of the settings could not be drawn", e);
                shown = drawingFor;
            }
            if (px != null && drawingFor == wanted) {
                put(map, px);
                shown = drawingFor;
                shownView = sketch.view;
            }
            drawing = null;
            sketch = null;
        } else if (sketch != null && sketch.ready.get() != sketch.seen) {
            sketch.seen = sketch.ready.get();
            put(fresh, sketch.colours);
        }
        if (drawing == null && shown != wanted && Util.getMillis() >= redrawAt) {
            EngineSettings s = settings();
            drawingFor = wanted;
            if (engine == null || !engine.settings().equals(s)) engine = new TerrainEngine(engineSeed, s);
            TerrainEngine e = engine;
            Sketch now = sketch = new Sketch(new View(centreX, centreZ, area(), kind, s));
            drawing = CompletableFuture.supplyAsync(() -> draw(e, now), Util.backgroundExecutor());
        }
    }

    private static void put(DynamicTexture texture, int[] colours) {
        NativeImage img = texture.getPixels();
        for (int i = 0; i < MAP * MAP; i++) {
            int c = colours[i];
            // NativeImage takes ABGR.
            img.setPixelRGBA(i % MAP, i / MAP, (c & 0xFF00FF00) | (c & 0xFF) << 16 | (c >> 16 & 0xFF));
        }
        texture.upload();
    }

    /** Width of the map in blocks. Unzoomed enough to see several continents: at least 40,000, more for big plates. */
    private double area() {
        return zoom * Math.max(40_000, 3.5 * settings().plateSize() * settings().country().scale());
    }

    private boolean onMap(double mouseX, double mouseY) {
        int size = mapSize();
        return mouseX >= 20 && mouseY >= 28 && mouseX < 20 + size && mouseY < 28 + size;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (super.mouseClicked(mouseX, mouseY, button)) return true;
        panning = button == 0 && onMap(mouseX, mouseY);
        return panning;
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        panning = false;
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (!panning) return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
        centreX = Mth.clamp(centreX - dragX / mapSize() * area(), -MAP_EDGE, MAP_EDGE);
        centreZ = Mth.clamp(centreZ - dragY / mapSize() * area(), -MAP_EDGE, MAP_EDGE);
        changed(120);
        return true;
    }

    /** The wheel zooms, and the place under the mouse stays where it is. */
    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (scrollY == 0 || !onMap(mouseX, mouseY)) return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
        double u = (mouseX - 20) / mapSize() - 0.5, v = (mouseY - 28) / mapSize() - 0.5, before = area();
        zoom = Mth.clamp(zoom * Math.pow(0.8, scrollY), CLOSEST, FARTHEST);
        centreX = Mth.clamp(centreX + u * (before - area()), -MAP_EDGE, MAP_EDGE);
        centreZ = Mth.clamp(centreZ + v * (before - area()), -MAP_EDGE, MAP_EDGE);
        changed(200);
        return true;
    }

    /**
     * The map: sea and land with their biomes, or the plates; shaded, MAP x MAP pixels. Null when it was dropped on the way.
     * (Square by square and not in rows: rows across half the world made the engine work out the same country again and again.)
     */
    private static int[] draw(TerrainEngine engine, Sketch sketch) {
        View view = sketch.view;
        double step = view.area / MAP, x0 = view.x - view.area / 2, z0 = view.z - view.area / 2;
        int kind = view.kind;
        double[] h = new double[MAP * MAP];
        int[] biome = new int[MAP * MAP];
        AtomicInteger next = new AtomicInteger();
        IntStream.range(0, Runtime.getRuntime().availableProcessors()).parallel().forEach(thread -> {
            TerrainEngine.Column c = new TerrainEngine.Column();
            for (int n; (n = next.getAndIncrement()) < ORDER.length; ) {
                int left = ORDER[n] % ACROSS * SQUARE, top = ORDER[n] / ACROSS * SQUARE;
                for (int py = top; py < top + SQUARE; py++) {
                    for (int px = left; px < left + SQUARE; px++) {
                        if (sketch.dropped) return;
                        int x = (int) (x0 + px * step), z = (int) (z0 + py * step);
                        engine.sampleMap(x, z, c);
                        h[py * MAP + px] = c.height;
                        if (kind == MapColors.PLATES) engine.plateInfo(x, z, c);
                        int b = kind == MapColors.PLATES || kind == MapColors.HEIGHT ? 0 : engine.biome(x, z, c);
                        biome[py * MAP + px] = kind == MapColors.PLATES ? MapColors.plate(c, Math.max(90, 1.2 * step)) : kind >= MapColors.WARMTH ? MapColors.climate(kind, c) : b;
                    }
                }
                colour(h, biome, kind, step, left, top, SQUARE, sketch.colours);
                sketch.ready.incrementAndGet();
            }
        });
        if (sketch.dropped) return null;
        // (Once more as a whole: a square alone does not know the land beside it.)
        int[] out = new int[MAP * MAP];
        colour(h, biome, kind, step, 0, 0, MAP, out);
        return out;
    }

    private static void colour(double[] h, int[] biome, int kind, double step, int left, int top, int size, int[] out) {
        for (int py = top; py < top + size; py++) {
            for (int px = left; px < left + size; px++) {
                double v = h[py * MAP + px];
                double hx = h[py * MAP + Math.min(left + size - 1, px + 1)] - h[py * MAP + Math.max(left, px - 1)];
                double hz = h[Math.min(top + size - 1, py + 1) * MAP + px] - h[Math.max(top, py - 1) * MAP + px];
                out[py * MAP + px] = 0xFF000000 | (kind == MapColors.PLATES || kind >= MapColors.WARMTH
                        ? MapColors.shade(biome[py * MAP + px], 0.6 + 0.4 * MapColors.light(hx, hz, step)) : v < EngineSettings.SEA_LEVEL ? MapColors.height(v)
                        : MapColors.shade(kind == MapColors.HEIGHT ? MapColors.height(v) : MapColors.biome(biome[py * MAP + px]), MapColors.light(hx, hz, step)));
            }
        }
    }

    /** The map lies under the buttons, one of which stands on it. */
    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.renderBackground(g, mouseX, mouseY, partialTick);
        g.drawCenteredString(font, title, width / 2, 6, TEXT);
        Palette.layers(g, 0, width, 18);
        panel(g);
        int size = mapSize(), x = 20, y = 28;
        g.fill(x - 1, y - 1, x + size + 1, y + size + 1, 0xFF000000);
        double area = area(), scale = size / area;
        g.enableScissor(x, y, x + size, y + size);
        // Until the new map is ready the old one moves and stretches with the mouse.
        if (shownView != null) lay(g, MAP_TEXTURE, shownView, x, y, size, scale);
        if (sketch != null && !sketch.dropped && sketch.seen > 0) {
            RenderSystem.enableBlend();
            lay(g, NEW_TEXTURE, sketch.view, x, y, size, scale);
            RenderSystem.disableBlend();
        }
        if (shownView != null || sketch != null && sketch.seen > 0) {
            // Spawn is searched for from the middle of the world outwards.
            int sx = (int) Math.round(x + size / 2.0 - centreX * scale), sy = (int) Math.round(y + size / 2.0 - centreZ * scale);
            g.fill(sx - 1, sy - 1, sx + 2, sy + 2, 0xFFFF3030);
        }
        if (onMap(mouseX, mouseY)) {
            long wx = Math.round(centreX + (mouseX - x - size / 2.0) / scale), wz = Math.round(centreZ + (mouseY - y - size / 2.0) / scale);
            g.drawString(font, wx + " " + wz, x + 4, y + size - 12, 0xFFFFFF);
        }
        g.disableScissor();
        if (kind >= MapColors.HEIGHT) legend(g, x + size - 104, y + size - 14);
        if (shown != wanted && !filled(area)) g.drawString(font, Component.translatable("tellus_orogeny.settings.map.loading"), x + 4, y + 4, 0xFFFFFF);
        String km = area < 10_000 ? String.format(java.util.Locale.ROOT, "%.1f", area / 1000) : Long.toString(Math.round(area / 1000));
        g.drawString(font, Component.translatable("tellus_orogeny.settings.map", worldSeed, km, km), x, y + size + 5, 0xA0A0A0);
    }

    /** The strip of colours in the corner of the map, with what its two ends mean. */
    private void legend(GuiGraphics g, int x, int y) {
        g.fill(x - 1, y - 1, x + 101, y + 11, 0xFF000000);
        for (int i = 0; i < 100; i++) g.fill(x + i, y, x + i + 1, y + 10, 0xFF000000 | MapColors.legend(kind, i / 99.0));
        Component from = Component.translatable("tellus_orogeny.settings.map." + KINDS[kind] + ".from"), to = Component.translatable("tellus_orogeny.settings.map." + KINDS[kind] + ".to");
        g.drawString(font, from, x + 2, y + 1, 0xFFFFFF);
        g.drawString(font, to, x + 98 - font.width(to), y + 1, 0xFFFFFF);
    }

    /** Whether the picture there already fills the map with the right land: it was only moved or drawn nearer, and gets sharper. */
    private boolean filled(double area) {
        return shownView != null && shownView.kind == kind && Math.max(Math.abs(shownView.x - centreX), Math.abs(shownView.z - centreZ)) + area / 2 <= shownView.area / 2 + area / 100
                && shownView.of.equals(settings());
    }

    /** A picture of a view where that view lies on the map now. */
    private void lay(GuiGraphics g, ResourceLocation texture, View view, int x, int y, int size, double scale) {
        int wide = (int) Math.round(view.area * scale);
        int mx = (int) Math.round(x + size / 2.0 + (view.x - centreX) * scale - wide / 2.0);
        int my = (int) Math.round(y + size / 2.0 + (view.z - centreZ) * scale - wide / 2.0);
        g.blit(texture, mx, my, wide, wide, 0, 0, MAP, MAP, MAP, MAP);
    }

    /** What stands behind the widgets on the right, with the explanations under the sliders. */
    private void panel(GuiGraphics g) {
        int x = panelX(), w = panelWidth(), bottom = panelBottom();
        g.fill(x - 1, 27, x + w + 1, bottom + 1, LINE);
        g.fill(x, 28, x + w, bottom, PANEL);
        int y = 54;
        for (int i : ON_TAB[tab]) {
            about(g, PARAMS[i].key + ".about", y + 21, rowHeight() - 23);
            y += rowHeight();
        }
        if (tab == 5) about(g, "pregen.about", y + 21, 60);
        if (tab == 0) about(g, preset == CUSTOM ? "presets.custom" : "preset." + PRESETS[preset] + ".about", y + 3 * (cardHeight() + 4), panelBottom() - y - 3 * (cardHeight() + 4));
    }

    private void about(GuiGraphics g, String key, int y, int room) {
        for (var line : font.split(Component.translatable("tellus_orogeny.settings." + key), panelWidth() - 14)) {
            if (room < 9) return;
            g.drawString(font, line, panelX() + 7, y, FAINT, false);
            y += 9;
            room -= 9;
        }
    }

    private void apply() {
        TellusChunkGenerator made = generator.with(settings(), pregen);
        parent.getUiState().updateDimensions((registries, dims) -> new WorldDimensions(WorldDimensions.withOverworld(dims.dimensions(),
                registries.registryOrThrow(Registries.DIMENSION_TYPE).getHolderOrThrow(ResourceKey.create(Registries.DIMENSION_TYPE, Tellus.id(made.settings().room().id()))), made)));
        onClose();
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }

    @Override
    public void removed() {
        if (map != null) {
            minecraft.getTextureManager().release(MAP_TEXTURE);
            minecraft.getTextureManager().release(NEW_TEXTURE);
            map = fresh = null;
        }
        if (sketch != null) sketch.dropped = true;
        TerrainEngine e = engine;
        engine = null;
        if (e != null) CompletableFuture.allOf(drawing == null ? CompletableFuture.completedFuture(null) : drawing).whenComplete((r, t) -> e.release());
    }

    /** A flat button: lighter under the mouse, the main one of the chosen colour. */
    private class Flat extends AbstractButton {
        private final Runnable action;
        private final boolean main;

        Flat(int x, int y, int w, Component text, boolean main, Runnable action) {
            super(x, y, w, 20, text);
            this.main = main;
            this.action = action;
        }

        @Override
        public void onPress() {
            action.run();
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            g.fill(getX(), getY(), getX() + width, getY() + height, isHoveredOrFocused() ? TEXT : LINE);
            g.fill(getX() + 1, getY() + 1, getX() + width - 1, getY() + height - 1, main ? Palette.accent() : isHoveredOrFocused() ? OVER : FIELD);
            g.drawCenteredString(font, getMessage(), getX() + width / 2, getY() + 6, TEXT);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput out) {
            defaultButtonNarrationText(out);
        }
    }

    private final class Tab extends Flat {
        private final boolean open;

        Tab(int x, int y, int w, int index) {
            super(x, y, w, Component.translatable("tellus_orogeny.settings.tab." + TABS[index]), false, () -> {
                tab = index;
                rebuildWidgets();
            });
            open = tab == index;
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            if (open || isHoveredOrFocused()) g.fill(getX(), getY(), getX() + width, getY() + height, open ? OVER : FIELD);
            g.fill(getX(), getY() + height - (open ? 2 : 1), getX() + width, getY() + height, open ? Palette.accent() : LINE);
            renderScrollingString(g, font, getMessage(), getX() + 2, getY(), getX() + width - 2, getY() + height - 1, open ? TEXT : FAINT);
        }
    }

    /** A small square of one colour; a click makes it the colour of the screens. */
    private final class Mineral extends Flat {
        private final Palette.Accent mineral;

        Mineral(int x, int y, Palette.Accent mineral) {
            super(x, y, 11, Component.translatable("tellus_orogeny.settings.accent." + mineral.name().toLowerCase(java.util.Locale.ROOT)), false, () -> Palette.choose(mineral));
            this.mineral = mineral;
            height = 11;
            setTooltip(Tooltip.create(getMessage()));
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            boolean mine = Palette.chosen() == mineral;
            g.fill(getX(), getY(), getX() + width, getY() + height, mine || isHoveredOrFocused() ? TEXT : LINE);
            int in = mine ? 2 : 1;
            g.fill(getX() + in, getY() + in, getX() + width - in, getY() + height - in, mineral.colour);
        }
    }

    /** A preset, with the profile of its land. */
    private final class Card extends Flat {
        private final int index;

        Card(int x, int y, int w, int h, int index) {
            super(x, y, w, Component.translatable("tellus_orogeny.settings.preset." + PRESETS[index]), false, () -> {
                preset = index;
                load(PRESET_VALUES[index]);
                changed(0);
                rebuildWidgets();
            });
            this.index = index;
            height = h;
            setTooltip(Tooltip.create(Component.translatable("tellus_orogeny.settings.preset." + PRESETS[index] + ".about")));
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            int x = getX(), y = getY(), low = y + height - 1;
            g.fill(x, y, x + width, y + height, preset == index ? Palette.accent() : isHoveredOrFocused() ? TEXT : LINE);
            g.fill(x + 1, y + 1, x + width - 1, low, isHoveredOrFocused() ? OVER : FIELD);
            int[] p = PROFILE[index];
            double unit = (height - 14) / 27.0;
            int sea = (int) Math.round(5 * unit);
            for (int i = x + 1; i < x + width - 1; i++) {
                double at = (i - x - 1) * (p.length - 1.0) / (width - 2), f = at - (int) at;
                int a = p[(int) at], b = p[Math.min(p.length - 1, (int) at + 1)];
                double rough = a + (b - a) * f + (a + b > 18 ? 0.8 : 0.25) * Math.sin(i * 1.3 + index) * Math.sin(Math.PI * f);
                int h = Math.max(1, (int) Math.round(rough * unit));
                g.fill(i, low - h, i + 1, low, rough > 9.5 ? 0xFF75797D : 0xFF5A4A3A);
                if (h < sea) g.fill(i, low - sea, i + 1, low - h, 0xFF3A6EA5);
                else g.fill(i, low - h, i + 1, low - h + 1 + (rough > 9.5 && rough < 14 ? 0 : 1), rough > 14 ? 0xFFF0F2F4 : rough > 9.5 ? 0xFF9A9EA2 : 0xFF6E9B45);
            }
            g.drawString(font, getMessage(), x + 5, y + 4, TEXT);
        }
    }

    /** A flat slider: the part up to the handle has the chosen colour. */
    private abstract class Slider extends AbstractSliderButton {
        Slider(int x, int y, int w, double value) {
            super(x, y, w, 18, Component.empty(), value);
        }

        @Override
        public void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            int x = getX(), y = getY(), at = x + 1 + (int) Math.round(value * (width - 5));
            g.fill(x, y, x + width, y + height, isHoveredOrFocused() ? FAINT : LINE);
            g.fill(x + 1, y + 1, x + width - 1, y + height - 1, FIELD);
            g.fill(x + 1, y + height - 4, at, y + height - 1, Palette.accent());
            g.fill(at, y + height - 6, at + 3, y + height - 1, TEXT);
            g.drawString(font, getMessage(), x + 6, y + 3, TEXT);
        }
    }

    private final class PregenSlider extends Slider {
        private final List<Integer> steps = PREGEN.contains(pregen) ? PREGEN : withOwn(pregen);

        PregenSlider(int x, int y, int w) {
            super(x, y, w, 0);
            value = steps.indexOf(pregen) / (steps.size() - 1.0);
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            setMessage(Component.translatable("tellus_orogeny.settings.pregen").append(": ").append(pregen == 0 ? Component.translatable("tellus_orogeny.settings.pregen.off")
                    : Component.translatable("tellus_orogeny.settings.pregen.radius", pregen, (2 * pregen + 1) * (2 * pregen + 1))));
        }

        @Override
        protected void applyValue() {
            int i = (int) Math.round(value * (steps.size() - 1));
            pregen = steps.get(i);
            value = i / (steps.size() - 1.0);
        }
    }

    private final class ParamSlider extends Slider {
        private final int index;

        ParamSlider(int x, int y, int w, int index) {
            super(x, y, w, (values[index] - PARAMS[index].min) / (most(PARAMS[index]) - PARAMS[index].min));
            this.index = index;
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            Param p = PARAMS[index];
            double v = values[index];
            String shown = p.percent ? Math.round(v * 100) + "%" : Long.toString(Math.round(v));
            setMessage(Component.translatable("tellus_orogeny.settings." + p.key, shown));
        }

        @Override
        protected void applyValue() {
            Param p = PARAMS[index];
            double v = p.min + value * (most(p) - p.min);
            v = Math.round(Math.round(v / p.step) * p.step * 100) / 100.0; // exact, so presets are recognised
            values[index] = Mth.clamp(v, p.min, most(p));
            preset = matchPreset();
            changed(250);
        }
    }
}
