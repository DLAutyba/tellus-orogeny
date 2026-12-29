package dev.tellus;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import net.neoforged.fml.loading.FMLPaths;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Looks after the mixins of the mod. Each can be switched off in {@code config/tellus_orogeny-mixins.properties}, should
 * another mod not get along with it; and one that no longer finds its place in the game (after an update) says so in the
 * log instead of silently doing nothing. The mod works without any of them.
 */
public final class Mixins implements IMixinConfigPlugin {
    // (Loaded before the game: no classes of Minecraft here.)
    private static final Logger LOG = LoggerFactory.getLogger("Tellus Orogeny");
    private static final Map<String, String> WHAT = new LinkedHashMap<>();
    static {
        WHAT.put("ChunkMapMixin", "The world can no longer hang for ever while it is being closed.");
        WHAT.put("StructureTemplateMixin", "Very large buildings of other mods no longer slow down new chunks.");
        WHAT.put("ChunkGeneratorMixin", "A broken plant, ore or building of any mod is logged and left out in Tellus worlds, instead of closing the world.");
        WHAT.put("StructureStartMixin", "The same for the parts of a building.");
        WHAT.put("ThreadingDetectorMixin", "Loaded chunks take less memory.");
        WHAT.put("WorldGenRegionMixin", "New land is decorated faster; the land stays the same.");
        WHAT.put("RenderSectionMixin", "Air takes no buffers on the video card; no difference with Sodium.");
        WHAT.put("MonumentMixin", "Ocean monuments stand on the floor of the deep sea in Tellus worlds, not on legs of seventy blocks.");
        WHAT.put("MonumentLoadMixin", "The same after the world was closed and opened again. Switch both off or none.");
        WHAT.put("LevelMixin", "Rain by country in Tellus worlds: waters crops and wets whoever stands in it.");
        WHAT.put("FireBlockMixin", "The same for fire, which it puts out.");
        WHAT.put("MonsterMixin", "The same for monsters, which come out by day in a thunderstorm.");
        WHAT.put("BeeMixin", "The same for bees on their way.");
        WHAT.put("BeehiveMixin", "The same for bees in their hive.");
        WHAT.put("ServerLevelMixin", "The same for lightning, snow on the ground and cauldrons.");
        WHAT.put("WeatherCheckMixin", "The same for the trident with channeling, for loot and data packs.");
    }
    private final Properties set = new Properties();

    @Override
    public void onLoad(String mixinPackage) {
        Path file = FMLPaths.CONFIGDIR.get().resolve("tellus_orogeny-mixins.properties");
        try {
            if (Files.exists(file)) {
                try (var in = Files.newBufferedReader(file)) {
                    set.load(in);
                }
                if (set.keySet().containsAll(WHAT.keySet())) return;
            }
            StringBuilder s = new StringBuilder("# Tellus Orogeny: small changes to the game itself. Set one to false if another mod does not get along with it, then restart.\n");
            WHAT.forEach((name, what) -> s.append("\n# ").append(what).append('\n').append(name).append('=').append(set.getProperty(name, "true").trim()).append('\n'));
            Files.createDirectories(file.getParent());
            Files.writeString(file, s);
        } catch (IOException | IllegalArgumentException e) {
            LOG.warn("Could not read or write {}; all mixins stay on", file, e);
        }
    }

    @Override
    public boolean shouldApplyMixin(String target, String mixin) {
        String name = mixin.substring(mixin.lastIndexOf('.') + 1);
        boolean on = !"false".equalsIgnoreCase(set.getProperty(name, "true").trim());
        if (!on) LOG.info("{} is switched off in the settings", name);
        return on;
    }

    @Override
    public void preApply(String target, ClassNode game, String mixin, IMixinInfo info) {
        try {
            for (MethodNode m : info.getClassNode(0).methods) {
                if (m.visibleAnnotations == null) continue;
                for (AnnotationNode a : m.visibleAnnotations) {
                    if (!a.desc.endsWith("/WrapOperation;") || finds(game, a)) continue;
                    LOG.warn("{} found nothing to change in {} and does nothing: this version of the game is different. The mod works without it; please report it.", mixin, target);
                }
            }
        } catch (RuntimeException e) {
            LOG.warn("Could not check {}", mixin, e);
        }
    }

    /** Whether the method named by the annotation still makes the call that is to be wrapped. */
    private static boolean finds(ClassNode game, AnnotationNode wrap) {
        List<?> methods = (List<?>) value(wrap, "method"), places = (List<?>) value(wrap, "at");
        String call = (String) value((AnnotationNode) places.get(0), "target");
        for (MethodNode m : game.methods) {
            if (!methods.contains(m.name) && !methods.contains(m.name + m.desc)) continue;
            for (AbstractInsnNode i : m.instructions) if (i instanceof MethodInsnNode c && call.equals("L" + c.owner + ";" + c.name + c.desc)) return true;
        }
        return false;
    }

    private static Object value(AnnotationNode a, String name) {
        for (int i = 0; i + 1 < a.values.size(); i += 2) if (a.values.get(i).equals(name)) return a.values.get(i + 1);
        throw new IllegalArgumentException("no " + name + " in " + a.desc);
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public void acceptTargets(Set<String> mine, Set<String> others) {}

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void postApply(String target, ClassNode game, String mixin, IMixinInfo info) {}
}
