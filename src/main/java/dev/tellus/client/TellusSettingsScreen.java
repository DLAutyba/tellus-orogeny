package dev.tellus.client;

import com.mojang.blaze3d.platform.NativeImage;
import dev.tellus.Tellus;
import dev.tellus.engine.EngineSettings;
import dev.tellus.engine.TerrainEngine;
import dev.tellus.engine.tools.MapColors;
import dev.tellus.world.EngineSeed;
import dev.tellus.world.TellusChunkGenerator;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.Tooltip;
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
    };
    private static final String[] PRESETS = {"standard", "tall", "highlands", "archipelago", "supercontinent", "plains"};
    private static final EngineSettings[] PRESET_VALUES = {
            EngineSettings.defaults(),
            EngineSettings.tall(),
            EngineSettings.highlands(),
            new EngineSettings(7000, 0.3, 1600, 220, 120, 50, 60, 0.85),
            new EngineSettings(20000, 0.72, 2800, 320, 230, 60, 100, 0.45),
            new EngineSettings(14000, 0.55, 1500, 150, 50, 30, 40, 0.5),
    };
    private static final int CUSTOM = PRESETS.length;
    private static final List<Integer> PREGEN = List.of(0, 16, 32, 48, 64, 96, 128);

    private static final int MAP = 192;
    /** The map does not leave the world. */
    private static final double MAP_EDGE = 29_000_000;
    private static final ResourceLocation MAP_TEXTURE = Tellus.id("settings_map");

    private final CreateWorldScreen parent;
    private final TellusChunkGenerator generator;
    private final long engineSeed, worldSeed;
    private final double[] values = new double[PARAMS.length];
    private EngineSettings.Room room;
    private int pregen;
    private int preset;

    private DynamicTexture map;
    /** Bumped on every change; a map made for an older one is thrown away. */
    private int wanted, shown = -1;
    private long redrawAt;
    private CompletableFuture<int[]> drawing;
    private int drawingFor;

    /** What the map shows: its centre, how many blocks it is wide, and land or plates. */
    private record View(double x, double z, double area, int kind) {}

    private static final String[] KINDS = {"land", "plates"};
    /** How far the wheel can zoom, against the whole view. */
    private static final double CLOSEST = 1 / 16.0, FARTHEST = 4;
    private double centreX, centreZ, zoom = 1;
    private int kind;
    private boolean panning;
    /** What is being drawn now, and what the picture on the screen shows. */
    private View drawingView, shownView;
    /** Kept while the numbers stay the same: moving the map is much faster then. */
    private TerrainEngine engine;

    private CycleButton<Integer> presetButton;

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
                s.hillHeight(), s.plateauHeight()};
        System.arraycopy(v, 0, values, 0, v.length);
        room = s.room();
    }

    private EngineSettings settings() {
        return new EngineSettings(values[0], values[1], values[3], values[4], values[5], values[6], values[7], values[2], room);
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
            changed(0);
        }
        int size = mapSize();
        int x = 20 + size + 16, w = Math.min(230, width - x - 16), y = 28, step = 21;

        presetButton = addRenderableWidget(CycleButton.<Integer>builder(
                        i -> Component.translatable("tellus_orogeny.settings.preset." + (i == CUSTOM ? "custom" : PRESETS[i])))
                .withValues(IntStream.rangeClosed(0, CUSTOM).boxed().toList())
                .withInitialValue(preset)
                .create(x, y, w, 20, Component.translatable("tellus_orogeny.settings.preset"), (b, i) -> {
                    if (i == CUSTOM) return;
                    preset = i;
                    load(PRESET_VALUES[i]);
                    changed(0);
                    rebuildWidgets();
                }));
        CycleButton<Integer> kinds = addRenderableWidget(CycleButton.<Integer>builder(
                        i -> Component.translatable("tellus_orogeny.settings.map." + KINDS[i]))
                .withValues(IntStream.range(0, KINDS.length).boxed().toList())
                .withInitialValue(kind)
                .displayOnlyValue()
                .create(20 + size - 62, 30, 60, 16, Component.translatable("tellus_orogeny.settings.map.kind"), (b, i) -> {
                    kind = i;
                    changed(0);
                }));
        kinds.setTooltip(Tooltip.create(Component.translatable("tellus_orogeny.settings.map.tooltip")));
        y += step;
        for (int i = 0; i < PARAMS.length; i++, y += step) addRenderableWidget(new ParamSlider(x, y, w, i));
        CycleButton<Integer> pre = addRenderableWidget(CycleButton.<Integer>builder(
                        r -> r == 0 ? Component.translatable("tellus_orogeny.settings.pregen.off")
                                : Component.translatable("tellus_orogeny.settings.pregen.radius", r, (2 * r + 1) * (2 * r + 1)))
                .withValues(PREGEN.contains(pregen) ? PREGEN : withOwn(pregen))
                .withInitialValue(pregen)
                .create(x, y, w, 20, Component.translatable("tellus_orogeny.settings.pregen"), (b, r) -> pregen = r));
        pre.setTooltip(Tooltip.create(Component.translatable("tellus_orogeny.settings.pregen.tooltip")));

        int by = height - 26, bw = 100;
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> apply())
                .bounds(width / 2 - bw * 3 / 2 - 6, by, bw, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("tellus_orogeny.settings.reset"), b -> {
            load(EngineSettings.defaults());
            preset = 0;
            pregen = 0;
            changed(0);
            rebuildWidgets();
        }).bounds(width / 2 - bw / 2, by, bw, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose())
                .bounds(width / 2 + bw / 2 + 6, by, bw, 20).build());
    }

    private static List<Integer> withOwn(int r) {
        List<Integer> l = new ArrayList<>(PREGEN);
        l.add(r);
        l.sort(Integer::compare);
        return l;
    }

    private int mapSize() {
        return Mth.clamp(Math.min(height - 28 - 40, width / 2 - 30), 96, 384);
    }

    /** Something changed: redraw the map after a short pause (sliders move many steps). */
    private void changed(long delayMs) {
        wanted++;
        redrawAt = Util.getMillis() + delayMs;
    }

    @Override
    public void tick() {
        if (drawing != null && drawing.isDone()) {
            int[] px = drawing.getNow(null);
            if (px != null && drawingFor == wanted) {
                NativeImage img = map.getPixels();
                for (int i = 0; i < MAP * MAP; i++) {
                    int c = px[i];
                    // NativeImage takes ABGR.
                    img.setPixelRGBA(i % MAP, i / MAP, 0xFF000000 | (c & 0xFF) << 16 | (c & 0xFF00) | (c >> 16 & 0xFF));
                }
                map.upload();
                shown = drawingFor;
                shownView = drawingView;
            }
            drawing = null;
        }
        if (drawing == null && shown != wanted && Util.getMillis() >= redrawAt) {
            EngineSettings s = settings();
            drawingFor = wanted;
            if (engine == null || !engine.settings().equals(s)) engine = new TerrainEngine(engineSeed, s);
            TerrainEngine e = engine;
            View v = drawingView = new View(centreX, centreZ, area(), kind);
            drawing = CompletableFuture.supplyAsync(() -> draw(e, v), Util.backgroundExecutor());
        }
    }

    /** Width of the map in blocks. Unzoomed enough to see several continents: at least 40,000, more for big plates. */
    private double area() {
        return zoom * Math.max(40_000, 3.5 * settings().plateSize());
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

    /** The map: sea and land with their biomes, or the plates; shaded, MAP x MAP pixels. */
    private static int[] draw(TerrainEngine engine, View view) {
        double step = view.area / MAP, x0 = view.x - view.area / 2, z0 = view.z - view.area / 2;
        boolean plates = view.kind == 1;
        double[] h = new double[MAP * MAP];
        int[] biome = new int[MAP * MAP];
        IntStream.range(0, MAP).parallel().forEach(py -> {
            TerrainEngine.Column c = new TerrainEngine.Column();
            for (int px = 0; px < MAP; px++) {
                int x = (int) (x0 + px * step), z = (int) (z0 + py * step);
                engine.sampleMap(x, z, c);
                h[py * MAP + px] = c.height;
                if (plates) engine.plateInfo(x, z, c);
                biome[py * MAP + px] = plates ? MapColors.plate(c, Math.max(40, 0.7 * step)) : engine.biome(x, z, c);
            }
        });
        int[] out = new int[MAP * MAP];
        for (int py = 0; py < MAP; py++) {
            for (int px = 0; px < MAP; px++) {
                double v = h[py * MAP + px];
                double hx = h[py * MAP + Math.min(MAP - 1, px + 1)] - h[py * MAP + Math.max(0, px - 1)];
                double hz = h[Math.min(MAP - 1, py + 1) * MAP + px] - h[Math.max(0, py - 1) * MAP + px];
                out[py * MAP + px] = plates ? MapColors.shade(biome[py * MAP + px], 0.6 + 0.4 * MapColors.light(hx, hz, step)) : v < EngineSettings.SEA_LEVEL ? MapColors.height(v)
                        : MapColors.shade(MapColors.biome(biome[py * MAP + px]), MapColors.light(hx, hz, step));
            }
        }
        return out;
    }

    /** The map lies under the buttons, one of which stands on it. */
    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.renderBackground(g, mouseX, mouseY, partialTick);
        g.drawCenteredString(font, title, width / 2, 10, 0xFFFFFF);
        int size = mapSize(), x = 20, y = 28;
        g.fill(x - 1, y - 1, x + size + 1, y + size + 1, 0xFF000000);
        double area = area(), scale = size / area;
        g.enableScissor(x, y, x + size, y + size);
        if (shownView != null) {
            // Until the new map is ready the old one moves and stretches with the mouse.
            int wide = (int) Math.round(shownView.area * scale);
            int mx = (int) Math.round(x + size / 2.0 + (shownView.x - centreX) * scale - wide / 2.0);
            int my = (int) Math.round(y + size / 2.0 + (shownView.z - centreZ) * scale - wide / 2.0);
            g.blit(MAP_TEXTURE, mx, my, wide, wide, 0, 0, MAP, MAP, MAP, MAP);
            // Spawn is searched for from the middle of the world outwards.
            int sx = (int) Math.round(x + size / 2.0 - centreX * scale), sy = (int) Math.round(y + size / 2.0 - centreZ * scale);
            g.fill(sx - 1, sy - 1, sx + 2, sy + 2, 0xFFFF3030);
        }
        if (onMap(mouseX, mouseY)) {
            long wx = Math.round(centreX + (mouseX - x - size / 2.0) / scale), wz = Math.round(centreZ + (mouseY - y - size / 2.0) / scale);
            g.drawString(font, wx + " " + wz, x + 4, y + size - 12, 0xFFFFFF);
        }
        g.disableScissor();
        if (shown != wanted) g.drawString(font, Component.translatable("tellus_orogeny.settings.map.loading"), x + 4, y + 4, 0xFFFFFF);
        String km = area < 10_000 ? String.format(java.util.Locale.ROOT, "%.1f", area / 1000) : Long.toString(Math.round(area / 1000));
        g.drawString(font, Component.translatable("tellus_orogeny.settings.map", worldSeed, km, km), x, y + size + 5, 0xA0A0A0);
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
            map = null;
        }
        TerrainEngine e = engine;
        engine = null;
        if (e != null) CompletableFuture.allOf(drawing == null ? CompletableFuture.completedFuture(null) : drawing).whenComplete((r, t) -> e.release());
    }

    private final class ParamSlider extends AbstractSliderButton {
        private final int index;

        ParamSlider(int x, int y, int w, int index) {
            super(x, y, w, 20, Component.empty(), (values[index] - PARAMS[index].min) / (most(PARAMS[index]) - PARAMS[index].min));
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
            if (presetButton != null) presetButton.setValue(preset);
            changed(250);
        }
    }
}
