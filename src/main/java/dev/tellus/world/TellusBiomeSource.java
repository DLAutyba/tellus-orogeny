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
    private volatile TerrainEngine engine;
    private final ThreadLocal<Cache> cache = ThreadLocal.withInitial(Cache::new);

    @SuppressWarnings("unchecked")
    public TellusBiomeSource(HolderGetter<Biome> registry) {
        biomes = new Holder[Biomes.count()];
        for (int b = 0; b < biomes.length; b++) {
            biomes[b] = registry.getOrThrow(ResourceKey.create(Registries.BIOME, ResourceLocation.parse(Biomes.name(b))));
        }
    }

    void bind(TerrainEngine engine) {
        this.engine = engine;
    }

    @Override
    protected MapCodec<? extends BiomeSource> codec() {
        return CODEC;
    }

    @Override
    protected Stream<Holder<Biome>> collectPossibleBiomes() {
        return Arrays.stream(biomes);
    }

    @Override
    public Holder<Biome> getNoiseBiome(int qx, int qy, int qz, Climate.Sampler sampler) {
        TerrainEngine e = engine;
        if (e == null) return biomes[Biomes.PLAINS];
        // One biome from bottom to top: one engine sample per column, cached, since the game asks
        // for every 4-block cell of every section.
        Cache c = cache.get();
        int slot = (qx & 7) | (qz & 7) << 3;
        long key = (long) qx << 32 | (qz & 0xFFFFFFFFL);
        if (c.engine != e) {
            c.engine = e;
            Arrays.fill(c.values, (byte) -1);
        }
        if (c.keys[slot] != key || c.values[slot] < 0) {
            int x = (qx << 2) + 2, z = (qz << 2) + 2;
            e.sampleFar(x, z, c.column);
            c.keys[slot] = key;
            c.values[slot] = (byte) e.biome(x, z, c.column);
        }
        return biomes[c.values[slot]];
    }

    private static final class Cache {
        final long[] keys = new long[64];
        final byte[] values = new byte[64];
        final TerrainEngine.Column column = new TerrainEngine.Column();
        TerrainEngine engine;
    }
}
