package dev.tellus.world;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.tellus.engine.Biomes;
import dev.tellus.engine.TerrainEngine;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;

import java.util.Arrays;
import java.util.stream.Stream;

/**
 * Biomes read from the terrain engine: {@link Biomes} decides by climate, height and water, this
 * class hands the game the matching biome.
 *
 * <p>The engine depends on the world seed, which a biome source does not get. The chunk
 * generator binds its engine here as soon as it has one; before that everything is plains.
 */
public final class TellusBiomeSource extends BiomeSource {
    public static final MapCodec<TellusBiomeSource> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
            RegistryOps.<Biome, TellusBiomeSource>retrieveGetter(Registries.BIOME)
    ).apply(i, i.stable(TellusBiomeSource::new)));

    /** By {@link Biomes} number. */
    private final Holder<Biome>[] biomes;
    /** Those of the caves, by what {@link dev.tellus.engine.Caves#country} gives; none for plain rock. */
    private final Holder<Biome>[] below;
    private volatile TerrainEngine engine;
    private final java.util.concurrent.atomic.AtomicLongArray fields = new java.util.concurrent.atomic.AtomicLongArray(128 * 128);
    /** (One for all worlds, see the scratch of {@link TellusChunkGenerator}.) */
    private static final ThreadLocal<Cache> cache = ThreadLocal.withInitial(Cache::new);

    @SuppressWarnings("unchecked")
    public TellusBiomeSource(HolderGetter<Biome> registry) {
        biomes = new Holder[Biomes.count()];
        for (int b = 0; b < biomes.length; b++) {
            biomes[b] = registry.getOrThrow(ResourceKey.create(Registries.BIOME, ResourceLocation.parse(Biomes.name(b))));
        }
        below = new Holder[]{null, registry.getOrThrow(net.minecraft.world.level.biome.Biomes.LUSH_CAVES),
                registry.getOrThrow(net.minecraft.world.level.biome.Biomes.DRIPSTONE_CAVES), registry.getOrThrow(net.minecraft.world.level.biome.Biomes.DEEP_DARK)};
    }

    void bind(TerrainEngine engine) {
        if (this.engine != engine) for (int i = 0; i < fields.length(); i++) fields.set(i, 0);
        this.engine = engine;
    }

    @Override
    protected MapCodec<? extends BiomeSource> codec() {
        return CODEC;
    }

    @Override
    protected Stream<Holder<Biome>> collectPossibleBiomes() {
        return Stream.concat(Arrays.stream(biomes), Arrays.stream(below, 1, below.length));
    }

    @Override
    public Holder<Biome> getNoiseBiome(int qx, int qy, int qz, Climate.Sampler sampler) {
        TerrainEngine e = engine;
        if (e == null) return biomes[Biomes.PLAINS];
        // One biome from top to bottom, down to the caves: one engine sample per column, cached, since the game asks
        // for every 4-block cell of every section.
        Cache c = cache.get();
        int slot = (qx & 7) | (qz & 7) << 3;
        long key = (long) qx << 32 | (qz & 0xFFFFFFFFL);
        if (c.engine != e.mark) {
            c.engine = e.mark;
            Arrays.fill(c.values, (byte) -1);
        }
        if (c.keys[slot] != key || c.values[slot] < 0) {
            int x = (qx << 2) + 2, z = (qz << 2) + 2;
            e.sampleFar(x, z, c.column);
            c.keys[slot] = key;
            c.values[slot] = (byte) e.biome(x, z, c.column);
            c.roof[slot] = (short) Math.min(Short.MAX_VALUE, Math.floor(c.column.height) - 18);
            c.damp[slot] = (float) c.column.green;
        }
        int y = (qy << 2) + 2;
        if (y < c.roof[slot]) {
            int country = e.caves().country((qx << 2) + 2, y, (qz << 2) + 2, c.damp[slot]);
            if (country != 0) return below[country];
        }
        return biomes[c.values[slot]];
    }

    /**
     * The biome of the field of 8 by 8 blocks around a column, for things that must look further than the chunks
     * at hand (a wood seen from the meadow). Every field is worked out about once and kept for all threads.
     */
    public Holder<Biome> around(int x, int z) {
        TerrainEngine e = engine;
        int cx = x >> 3, cz = z >> 3, slot = (cx & 127) | (cz & 127) << 7;
        long key = (cx & 0xFFFFFFFL) << 36 | (cz & 0xFFFFFFFL) << 8, v = fields.get(slot);
        if (e == null) return biomes[Biomes.PLAINS];
        if ((v & ~0xFFL) != key || (v & 0xFF) == 0) {
            Cache c = cache.get();
            e.sampleFar((cx << 3) + 4, (cz << 3) + 4, c.column);
            fields.set(slot, v = key | e.biome((cx << 3) + 4, (cz << 3) + 4, c.column) + 1);
        }
        return biomes[(int) (v & 0xFF) - 1];
    }

    private static final class Cache {
        final long[] keys = new long[64];
        final byte[] values = new byte[64];
        final short[] roof = new short[64];
        final float[] damp = new float[64];
        final TerrainEngine.Column column = new TerrainEngine.Column();
        Object engine;
    }
}
