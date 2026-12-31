package dev.tellus.world;

import com.mojang.serialization.Codec;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.storage.LevelResource;

/** The finished chunks of a world as they lie on the disk, for {@link FarLand}: with all that players built there. They are only read. */
final class FarSaved {
    private static final Codec<PalettedContainer<BlockState>> STATES = PalettedContainer.codecRW(Block.BLOCK_STATE_REGISTRY, BlockState.CODEC,
            PalettedContainer.Strategy.SECTION_STATES, Blocks.AIR.defaultBlockState());

    private final ServerLevel level;
    private final Path regions;

    FarSaved(ServerLevel level) {
        this.level = level;
        regions = DimensionType.getStorageFolder(level.dimension(), level.getServer().getWorldPath(LevelResource.ROOT)).resolve("region");
    }

    /** The sections of the finished chunks in a square of n x n, from the bottom up; null for a chunk that is not there, and all of it when none is. */
    PalettedContainer<BlockState>[][] read(int chunkX, int chunkZ, int n) {
        // (Most of the land far away has no file at all.)
        boolean any = false;
        for (int rz = chunkZ >> 5; rz <= chunkZ + n - 1 >> 5; rz++) {
            for (int rx = chunkX >> 5; rx <= chunkX + n - 1 >> 5; rx++) any |= Files.exists(regions.resolve("r." + rx + "." + rz + ".mca"));
        }
        if (!any) return null;
        CompletableFuture<?>[] asked = new CompletableFuture<?>[n * n];
        for (int k = 0; k < n * n; k++) asked[k] = level.getChunkSource().chunkMap.read(new ChunkPos(chunkX + k % n, chunkZ + k / n));
        PalettedContainer<BlockState>[][] out = null;
        for (int k = 0; k < n * n; k++) {
            if (!(asked[k].join() instanceof java.util.Optional<?> found) || !(found.orElse(null) instanceof CompoundTag tag)) continue;
            PalettedContainer<BlockState>[] sections = sections(tag);
            if (sections == null) continue;
            if (out == null) out = many(n * n);
            out[k] = sections;
        }
        return out;
    }

    private PalettedContainer<BlockState>[] sections(CompoundTag tag) {
        if (!tag.getString("Status").endsWith("full")) return null;
        PalettedContainer<BlockState>[] out = one(level.getSectionsCount());
        for (Tag t : tag.getList("sections", Tag.TAG_COMPOUND)) {
            CompoundTag s = (CompoundTag) t;
            int k = s.getByte("Y") - level.getMinSection();
            if (k >= 0 && k < out.length && s.contains("block_states", Tag.TAG_COMPOUND)) out[k] = STATES.parse(NbtOps.INSTANCE, s.getCompound("block_states")).result().orElse(null);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static PalettedContainer<BlockState>[] one(int n) {
        return new PalettedContainer[n];
    }

    @SuppressWarnings("unchecked")
    private static PalettedContainer<BlockState>[][] many(int n) {
        return new PalettedContainer[n][];
    }
}
