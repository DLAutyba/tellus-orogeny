package dev.tellus.world;

import dev.tellus.engine.TerrainEngine;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.TemplateStructurePiece;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.structures.DesertPyramidPiece;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

/**
 * The villages, outposts, mansions and other buildings on land where no chunk has been made yet, block by block, for
 * {@link FarLand}. Where they stand is worked out just as for a real chunk, so they are the same when the player gets there.
 */
final class FarBuildings {
    /** The blocks of one part of a building; those of a street count from the ground. */
    record Part(BoundingBox box, boolean street, int[] x, int[] y, int[] z, BlockState[] state) {}

    /** One building: its parts, and the ground that is levelled under them. */
    record Building(BoundingBox box, List<Part> parts, List<StructureGround.Pad> pads) {}

    private record Shape(BlockPos[] at, BlockState[] state) {}

    /** So many chunks around a chunk its buildings can reach. */
    private static final int REACH = 8;
    private static final int KEPT = 192;

    private final ServerLevel level;
    private final TellusChunkGenerator generator;
    private final List<StructureSet> sets = new ArrayList<>();
    private final Map<Long, CompletableFuture<List<Building>>> made = Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75F, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, CompletableFuture<List<Building>>> eldest) {
            return size() > KEPT;
        }
    });
    private final Map<ResourceLocation, Shape> shapes = new ConcurrentHashMap<>();

    FarBuildings(ServerLevel level, TellusChunkGenerator generator) {
        this.level = level;
        this.generator = generator;
        if (!level.getServer().getWorldData().worldGenOptions().generateStructures()) return;
        for (Holder<StructureSet> set : level.getChunkSource().getGeneratorState().possibleStructureSets()) {
            if (set.value().structures().stream().anyMatch(s -> seen(s.structure().value()))) sets.add(set.value());
        }
    }

    /**
     * Buildings whose height is known before their chunk is made. Wrecks, ruins of the sea and igloos wait at height 90 until
     * then and would hang in the sky; nobody would see them on the floor of the sea anyway.
     */
    private static boolean seen(Structure s) {
        StructureType<?> type = s.type();
        return s.step() == GenerationStep.Decoration.SURFACE_STRUCTURES && (type == StructureType.JIGSAW
                || type == StructureType.WOODLAND_MANSION || type == StructureType.RUINED_PORTAL || type == StructureType.DESERT_PYRAMID);
    }

    /** The buildings that reach into a square. */
    List<Building> in(int x0, int z0, int x1, int z1) {
        if (sets.isEmpty()) return List.of();
        List<Building> out = new ArrayList<>();
        ChunkGeneratorStructureState state = level.getChunkSource().getGeneratorState();
        for (int cz = (z0 >> 4) - REACH; cz <= (z1 >> 4) + REACH; cz++) {
            for (int cx = (x0 >> 4) - REACH; cx <= (x1 >> 4) + REACH; cx++) {
                boolean some = false;
                for (StructureSet set : sets) some = some || set.placement().isStructureChunk(state, cx, cz);
                if (!some) continue;
                ChunkPos pos = new ChunkPos(cx, cz);
                List<Building> here = at(pos, state);
                for (Building b : here) if (b.box.intersects(x0, z0, x1, z1)) out.add(b);
            }
        }
        return out;
    }

    /** The buildings that start in a chunk. Whoever asks for the same ones meanwhile waits for them instead of making them again. */
    private List<Building> at(ChunkPos pos, ChunkGeneratorStructureState state) {
        CompletableFuture<List<Building>> mine = new CompletableFuture<>(), here = made.putIfAbsent(pos.toLong(), mine);
        if (here != null) return here.join();
        try {
            mine.complete(make(pos, state));
        } catch (RuntimeException | Error e) {
            made.remove(pos.toLong(), mine);
            mine.completeExceptionally(e);
            throw e;
        }
        return mine.join();
    }

    private List<Building> make(ChunkPos pos, ChunkGeneratorStructureState state) {
        ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY, level, level.registryAccess().registryOrThrow(Registries.BIOME), null);
        generator.createStructures(level.registryAccess(), state, level.structureManager(), chunk, level.getStructureManager());
        List<Building> out = new ArrayList<>();
        for (StructureStart start : chunk.getAllStarts().values()) {
            if (!start.isValid() || !seen(start.getStructure())) continue;
            List<Part> parts = new ArrayList<>();
            for (StructurePiece piece : start.getPieces()) parts(piece, parts);
            // (The ground is levelled some way around the houses as well.)
            if (!parts.isEmpty()) out.add(new Building(start.getBoundingBox().inflatedBy(StructureGround.REACH + 1), parts, StructureGround.pads(start)));
        }
        return out;
    }

    private void parts(StructurePiece piece, List<Part> out) {
        if (piece instanceof DesertPyramidPiece) {
            out.add(pyramid(piece));
        } else if (piece instanceof TemplateStructurePiece t) {
            out.add(part(shape(t.template()), t.placeSettings(), t.templatePosition(), piece.getBoundingBox(), false, false));
        } else if (piece instanceof PoolElementStructurePiece p) {
            var ops = RegistryOps.create(NbtOps.INSTANCE, level.registryAccess());
            Tag tag = StructurePoolElement.CODEC.encodeStart(ops, p.getElement()).result().orElse(null);
            if (tag instanceof CompoundTag element) element(element, p, out);
        }
    }

    /** A pyramid of the desert from outside: its steps and its two towers. It stands on the lowest ground under it. */
    private Part pyramid(StructurePiece piece) {
        BoundingBox b = piece.getBoundingBox();
        TerrainEngine engine = generator.engine(level.getChunkSource().randomState());
        TerrainEngine.Column c = new TerrainEngine.Column();
        int floor = Integer.MAX_VALUE, last = b.getXSpan() - 1, n = 0;
        for (int z = b.minZ(); z <= b.maxZ(); z += 4) {
            for (int x = b.minX(); x <= b.maxX(); x += 4) {
                engine.sample(x, z, c);
                floor = Math.min(floor, (int) Math.floor(c.height));
            }
        }
        Direction front = piece.getOrientation();
        int size = (last + 1) * (last + 1) * 11;
        int[] xs = new int[size], ys = new int[size], zs = new int[size];
        BlockState[] state = new BlockState[size];
        for (int z = 0; z <= last; z++) {
            for (int x = 0; x <= last; x++) {
                int fromFront = front == Direction.NORTH ? last - z : front == Direction.SOUTH ? z : front == Direction.WEST ? last - x : x;
                int across = front == Direction.NORTH || front == Direction.SOUTH ? x : z;
                boolean tower = fromFront <= 4 && Math.min(across, last - across) <= 4;
                int high = tower ? 10 : Math.min(9, Math.min(Math.min(x, last - x), Math.min(z, last - z)));
                for (int y = 0; y <= high; y++, n++) {
                    xs[n] = b.minX() + x;
                    ys[n] = floor + y;
                    zs[n] = b.minZ() + z;
                    state[n] = Blocks.SANDSTONE.defaultBlockState();
                }
            }
        }
        return new Part(b, false, Arrays.copyOf(xs, n), Arrays.copyOf(ys, n), Arrays.copyOf(zs, n), Arrays.copyOf(state, n));
    }

    /** A part of a village as its data pack names it: one template or several in one place. (Trees and hay are left out.) */
    private void element(CompoundTag element, PoolElementStructurePiece p, List<Part> out) {
        for (Tag inner : element.getList("elements", Tag.TAG_COMPOUND)) element((CompoundTag) inner, p, out);
        ResourceLocation id = ResourceLocation.tryParse(element.getString("location"));
        if (id == null || id.getPath().isEmpty()) return;
        Shape shape = shapes.computeIfAbsent(id, i -> level.getStructureManager().get(i).map(this::shape).orElse(new Shape(new BlockPos[0], new BlockState[0])));
        out.add(part(shape, new StructurePlaceSettings().setRotation(p.getRotation()), p.getPosition(), p.getBoundingBox(), StructureGround.street(p),
                element.getString("element_type").contains("legacy")));
    }

    /** What of a template can be seen: its first palette, without the marks for its builders and small plants. */
    private Shape shape(StructureTemplate template) {
        CompoundTag tag = template.save(new CompoundTag());
        ListTag palette = tag.contains("palettes", Tag.TAG_LIST) ? tag.getList("palettes", Tag.TAG_LIST).getList(0) : tag.getList("palette", Tag.TAG_COMPOUND);
        BlockState[] states = new BlockState[palette.size()];
        for (int i = 0; i < states.length; i++) {
            BlockState s = NbtUtils.readBlockState(level.holderLookup(Registries.BLOCK), palette.getCompound(i));
            boolean mark = s.is(Blocks.STRUCTURE_BLOCK) || s.is(Blocks.JIGSAW) || s.is(Blocks.STRUCTURE_VOID);
            states[i] = mark || !s.isAir() && seenThrough(s) ? null : s;
        }
        List<BlockPos> at = new ArrayList<>();
        List<BlockState> state = new ArrayList<>();
        for (Tag t : tag.getList("blocks", Tag.TAG_COMPOUND)) {
            CompoundTag block = (CompoundTag) t;
            BlockState s = states[block.getInt("state")];
            if (s == null) continue;
            ListTag pos = block.getList("pos", Tag.TAG_INT);
            at.add(new BlockPos(pos.getInt(0), pos.getInt(1), pos.getInt(2)));
            state.add(s);
        }
        return new Shape(at.toArray(BlockPos[]::new), state.toArray(BlockState[]::new));
    }

    /** Grass, flowers, torches and the like: too small to be seen from far away. */
    static boolean seenThrough(BlockState s) {
        return s.getFluidState().isEmpty() && s.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty();
    }

    @SuppressWarnings("deprecation")
    private static Part part(Shape shape, StructurePlaceSettings settings, BlockPos origin, BoundingBox box, boolean street, boolean noAir) {
        int n = shape.at.length, k = 0;
        int[] x = new int[n], y = new int[n], z = new int[n];
        BlockState[] state = new BlockState[n];
        for (int i = 0; i < n; i++) {
            if (noAir && shape.state[i].isAir()) continue;
            BlockPos at = StructureTemplate.calculateRelativePosition(settings, shape.at[i]);
            x[k] = at.getX() + origin.getX();
            y[k] = at.getY() + (street ? 0 : origin.getY());
            z[k] = at.getZ() + origin.getZ();
            state[k++] = shape.state[i].mirror(settings.getMirror()).rotate(settings.getRotation());
        }
        return new Part(box, street, Arrays.copyOf(x, k), Arrays.copyOf(y, k), Arrays.copyOf(z, k), Arrays.copyOf(state, k));
    }
}
