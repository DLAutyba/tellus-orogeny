package dev.tellus.world;

import dev.tellus.engine.EngineSettings;
import dev.tellus.engine.MathUtil;
import dev.tellus.engine.Surface;
import dev.tellus.engine.TerrainEngine;
import net.minecraft.tags.BiomeTags;
import net.minecraft.core.Holder;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Buildings and the ground: villages and outposts get level ground under each house (the game does
 * this in its own noise terrain, which Tellus does not use), and nothing is built in a lake or
 * river.
 */
final class StructureGround {
    private StructureGround() {}

    /** The ground is shaped up to this many blocks around a house. */
    private static final int REACH = 11;
    /** A house whose floor is further than this from the ground is under it or over it on purpose. */
    private static final double NEAR = 10, FAR = 20;
    /** A building goes when more of it than this would stand in water. */
    private static final double WET = 0.3;
    /** A ruin of the sea goes when less of it than this lies under the sea. */
    private static final double SUNK = 0.8;

    /** So much rock stays over halls under the ground. */
    private static final int COVER = 8;

    /** Level ground of one house: its box seen from above and the height of the ground under it. */
    private record Pad(int x0, int z0, int x1, int z1, double ground) {}

    /**
     * Levels the ground of a chunk under the houses that stand on it. The grid holds the chunk plus
     * a border of one column; columns with water stay as they are, and none next to one sinks
     * below that water.
     */
    static void level(StructureManager structures, ChunkPos pos, double[] h, int[] water) {
        List<Pad> pads = null;
        for (StructureStart start : structures.startsForStructure(pos, StructureGround::levels)) {
            for (StructurePiece piece : start.getPieces()) {
                if (!piece.isCloseToChunk(pos, REACH + 1)) continue;
                BoundingBox b = piece.getBoundingBox();
                int floor = b.minY();
                if (piece instanceof PoolElementStructurePiece p) {
                    // (Streets follow the ground instead.)
                    if (p.getElement().getProjection() != StructureTemplatePool.Projection.RIGID) continue;
                    floor += p.getGroundLevelDelta();
                }
                if (pads == null) pads = new ArrayList<>();
                pads.add(new Pad(b.minX(), b.minZ(), b.maxX(), b.maxZ(), floor - 0.5));
            }
        }
        if (pads == null) return;
        double[] was = h.clone();
        int bx = pos.getMinBlockX(), bz = pos.getMinBlockZ();
        for (int dz = -1; dz <= 16; dz++) {
            for (int dx = -1; dx <= 16; dx++) {
                int k = (dz + 1) * 18 + dx + 1, x = bx + dx, z = bz + dz;
                if (water[k] > Math.floor(was[k])) continue;
                double most = 0, all = 0, sum = 0;
                for (Pad p : pads) {
                    int ox = Math.max(0, Math.max(p.x0 - x, x - p.x1)), oz = Math.max(0, Math.max(p.z0 - z, z - p.z1));
                    if (ox > REACH || oz > REACH) continue;
                    double w = MathUtil.smoothstep(REACH, 1, Math.sqrt(ox * ox + oz * oz))
                            * MathUtil.smoothstep(FAR, NEAR, Math.abs(p.ground - was[k]));
                    most = Math.max(most, w);
                    all += w * w;
                    sum += w * w * p.ground;
                }
                if (most <= 0) continue;
                double level = MathUtil.lerp(most, was[k], sum / all);
                int wet = water[k];
                for (int q = 0; q < 4; q++) {
                    int nx = dx + (q == 0 ? 1 : q == 1 ? -1 : 0), nz = dz + (q == 2 ? 1 : q == 3 ? -1 : 0);
                    if (nx < -1 || nz < -1 || nx > 16 || nz > 16) continue;
                    int m = (nz + 1) * 18 + nx + 1;
                    if (water[m] > Math.floor(was[m])) wet = Math.max(wet, water[m]);
                }
                h[k] = Math.max(level, Math.min(was[k], wet + 0.05));
            }
        }
    }

    private static boolean levels(Structure s) {
        TerrainAdjustment a = s.terrainAdaptation();
        return s.step() == GenerationStep.Decoration.SURFACE_STRUCTURES
                && (a == TerrainAdjustment.BEARD_THIN || a == TerrainAdjustment.BEARD_BOX);
    }

    /**
     * Takes back the buildings of a chunk that would stand in a lake or river: single houses of a
     * village, or the whole structure when its middle is in the water. Structures that may be in
     * rivers, swamps or the sea anyway are left alone. Halls under the ground and monuments of the sea
     * are brought down to where the floor of the sea is.
     */
    static void keepDry(ChunkAccess chunk, TerrainEngine engine) {
        Map<Structure, StructureStart> starts = chunk.getAllStarts(), kept = null;
        if (starts.isEmpty()) return;
        TerrainEngine.Column c = new TerrainEngine.Column();
        for (Map.Entry<Structure, StructureStart> e : starts.entrySet()) {
            Structure s = e.getKey();
            StructureStart start = e.getValue();
            if (start.isValid() && (halls(s) || start.getPieces().get(0) instanceof Sinks)) {
                StructureStart lower = halls(s) ? bury(s, start, chunk.getMinBuildHeight(), engine, c) : settle(s, start, engine, c);
                if (lower == start) continue;
                if (kept == null) kept = new HashMap<>(starts);
                if (lower == null) kept.remove(s);
                else kept.put(s, lower);
                continue;
            }
            boolean sea = start.isValid() && s.step() == GenerationStep.Decoration.SURFACE_STRUCTURES && onlyInSea(s);
            if (!start.isValid() || s.step() != GenerationStep.Decoration.SURFACE_STRUCTURES || likesWater(s) && !sea) continue;
            List<StructurePiece> pieces = start.getPieces(), dry = new ArrayList<>();
            boolean gone = sea ? underSea(pieces.get(0), engine, c) < SUNK : inWater(pieces.get(0), pieces.size() > 1, engine, c) > WET;
            for (StructurePiece piece : pieces) {
                if (gone) break;
                if (sea) {
                    if (underSea(piece, engine, c) >= SUNK) dry.add(piece);
                    continue;
                }
                boolean street = piece instanceof PoolElementStructurePiece p
                        && p.getElement().getProjection() != StructureTemplatePool.Projection.RIGID;
                if (street || inWater(piece, true, engine, c) <= WET) dry.add(piece);
                // (Only houses of a village stand each for itself: a mansion without some of its rooms was cut in two.)
                else if (!(piece instanceof PoolElementStructurePiece)) gone = true;
            }
            if (!gone && dry.size() == pieces.size()) continue;
            if (kept == null) kept = new HashMap<>(starts);
            if (gone) kept.remove(s);
            else kept.put(s, new StructureStart(s, start.getChunkPos(), start.getReferences(), new PiecesContainer(dry)));
        }
        if (kept != null) chunk.setAllStarts(kept);
    }

    /** Trial chambers, strongholds and ancient cities, which the game puts at a height of their own whatever the ground is. */
    private static boolean halls(Structure s) {
        return s.terrainAdaptation() == TerrainAdjustment.ENCAPSULATE || s.type() == StructureType.STRONGHOLD
                || s.step() == GenerationStep.Decoration.UNDERGROUND_DECORATION && s.terrainAdaptation() == TerrainAdjustment.BEARD_BOX;
    }

    /** A lost city: it stands in a hall of its own. */
    private static boolean lost(Structure s) {
        return s.step() == GenerationStep.Decoration.UNDERGROUND_DECORATION && s.terrainAdaptation() == TerrainAdjustment.BEARD_BOX;
    }

    /** At most so far around the houses of a lost city its hall reaches. */
    private static final int HALL = 20;
    /** Bays and noses in the walls of the halls, and higher and lower places in their vaults. */
    private static final dev.tellus.engine.Noise BAYS = new dev.tellus.engine.Noise(0x4A11L);

    /** Hollows out the hall of a lost city: air over the floor of each of its houses, a vault above, rock under them. */
    static void hall(StructureManager structures, ChunkPos pos, int minY, double[] h, byte[] cells, int[] range) {
        List<int[]> boxes = null;
        for (StructureStart start : structures.startsForStructure(pos, StructureGround::lost)) {
            for (StructurePiece piece : start.getPieces()) {
                if (!piece.isCloseToChunk(pos, HALL)) continue;
                if (boxes == null) boxes = new ArrayList<>();
                BoundingBox b = piece.getBoundingBox();
                boxes.add(new int[]{b.minX(), b.minY() + (piece instanceof PoolElementStructurePiece p ? p.getGroundLevelDelta() : 0), b.minZ(), b.maxX(), b.maxY(), b.maxZ()});
            }
        }
        if (boxes == null) return;
        for (int q = 0; q < 256; q++) {
            int x = pos.getMinBlockX() + q % 16, z = pos.getMinBlockZ() + q / 16, roof = (int) Math.floor(h[(q / 16 + 1) * 18 + q % 16 + 1]) - COVER, under = Integer.MIN_VALUE;
            for (int[] b : boxes) if (x >= b[0] && x <= b[3] && z >= b[2] && z <= b[5]) under = under == Integer.MIN_VALUE ? b[1] : Math.min(under, b[1]);
            double reach = Math.clamp(11 + 13 * BAYS.sample(x / 23.0, z / 23.0) + 5 * BAYS.sample(x / 9.0 + 40, z / 9.0), 5, HALL - 1);
            double vault = Math.clamp(9 + 8 * BAYS.sample(x / 19.0 + 80, z / 19.0) + 3 * BAYS.sample(x / 7.0, z / 7.0 + 80), 4, 17);
            for (int[] b : boxes) {
                double ox = Math.max(0, Math.max(b[0] - x, x - b[3])), oz = Math.max(0, Math.max(b[2] - z, z - b[5])), off = (ox * ox + oz * oz) / (reach * reach);
                if (off >= 1.3) continue;
                int floor = Math.max(minY + 5, Math.max(b[1], under)), top = Math.min(roof, (int) (b[4] + vault));
                for (int y = floor; y <= top; y++) {
                    // (The wall leans in towards the vault; nothing of this touches the houses themselves.)
                    double up = Math.max(0, (y - b[4] + 6) / (vault + 6)), in = off + (off > 0 || y > b[4] ? up * up : 0);
                    if (in > 0.35 && in * (1 + 0.2 * BAYS.sample(x / 7.0 + 0.16 * y, z / 7.0 - 0.14 * y)) > 1) continue;
                    cells[(y - minY) * 256 + q] = dev.tellus.engine.Caves.AIR;
                    range[0] = Math.min(range[0], y);
                    range[1] = Math.max(range[1], y);
                }
            }
        }
    }

    /** Boxes the caves of a chunk stay out of: buildings on the ground and halls below it, with some rock around them. */
    static List<int[]> solid(StructureManager structures, ChunkPos pos) {
        List<int[]> out = List.of();
        for (StructureStart start : structures.startsForStructure(pos, s -> halls(s) || s.step() == GenerationStep.Decoration.SURFACE_STRUCTURES)) {
            if (lost(start.getStructure())) continue;
            for (StructurePiece piece : start.getPieces()) {
                if (!piece.isCloseToChunk(pos, 5)) continue;
                if (out.isEmpty()) out = new ArrayList<>();
                BoundingBox b = piece.getBoundingBox();
                out.add(new int[]{b.minX() - 4, b.minY() - 5, b.minZ() - 4, b.maxX() + 4, b.maxY() + 4, b.maxZ() + 4});
            }
        }
        return out;
    }

    /** Brings halls down until all of them lie in the rock: under the deep sea they stood open on its floor. Null where there is no room for them. */
    private static StructureStart bury(Structure s, StructureStart start, int bottom, TerrainEngine engine, TerrainEngine.Column c) {
        int down = 0, low = Integer.MAX_VALUE;
        for (StructurePiece piece : start.getPieces()) {
            BoundingBox b = piece.getBoundingBox();
            low = Math.min(low, b.minY());
            double ground = Double.POSITIVE_INFINITY;
            for (int i = 0; i < 9; i++) {
                engine.sample(b.minX() + (b.maxX() - b.minX()) * (i % 3) / 2, b.minZ() + (b.maxZ() - b.minZ()) * (i / 3) / 2, c);
                ground = Math.min(ground, c.height);
            }
            down = Math.max(down, b.maxY() + COVER - (int) Math.floor(ground));
        }
        if (down <= 0) return start;
        if (low - down < bottom + 6) return null;
        for (StructurePiece piece : start.getPieces()) piece.move(0, -down, 0);
        return new StructureStart(s, start.getChunkPos(), start.getReferences(), new PiecesContainer(start.getPieces()));
    }

    /** Puts a monument on the floor of the sea. (It clears its square down to its base, so that lies rather high on uneven ground.) */
    private static StructureStart settle(Structure s, StructureStart start, TerrainEngine engine, TerrainEngine.Column c) {
        BoundingBox b = start.getPieces().get(0).getBoundingBox();
        double[] floor = new double[49];
        for (int i = 0; i < 49; i++) {
            engine.sample(b.minX() + (b.maxX() - b.minX()) * (i % 7) / 6, b.minZ() + (b.maxZ() - b.minZ()) * (i / 7) / 6, c);
            floor[i] = c.height;
        }
        java.util.Arrays.sort(floor);
        int down = b.minY() - 2 - (int) Math.floor(floor[40]);
        if (down <= 0) return start;
        ((Sinks) start.getPieces().get(0)).tellus$sink(down);
        return new StructureStart(s, start.getChunkPos(), start.getReferences(), new PiecesContainer(start.getPieces()));
    }

    /** Ruins of the ocean and wrecks: by its mouth the biome of the sea reaches into a river, and a ruin of sandstone stood on its bank. */
    private static boolean onlyInSea(Structure s) {
        for (Holder<Biome> b : s.biomes()) if (!b.is(BiomeTags.IS_OCEAN)) return false;
        return true;
    }

    /** Which part of a building's ground lies at least three blocks under the sea, 0..1. */
    private static double underSea(StructurePiece piece, TerrainEngine engine, TerrainEngine.Column c) {
        BoundingBox b = piece.getBoundingBox();
        int stepX = Math.max(1, (b.maxX() - b.minX() + 1) / 5), stepZ = Math.max(1, (b.maxZ() - b.minZ() + 1) / 5), all = 0, deep = 0;
        for (int x = b.minX(); x <= b.maxX(); x += stepX) {
            for (int z = b.minZ(); z <= b.maxZ(); z += stepZ) {
                all++;
                engine.sample(x, z, c);
                if (c.height < EngineSettings.SEA_LEVEL - 3) deep++;
            }
        }
        return (double) deep / all;
    }

    private static boolean likesWater(Structure s) {
        for (Holder<Biome> b : s.biomes()) {
            if (b.is(BiomeTags.IS_RIVER) || b.is(BiomeTags.IS_OCEAN) || b.is(Biomes.SWAMP) || b.is(Biomes.MANGROVE_SWAMP)) return true;
        }
        return false;
    }

    /** Which part of a building's ground is under the water of a lake or river, 0..1; for one of many parts that of the sea counts as well. */
    private static double inWater(StructurePiece piece, boolean sea, TerrainEngine engine, TerrainEngine.Column c) {
        BoundingBox b = piece.getBoundingBox();
        int stepX = Math.max(1, (b.maxX() - b.minX() + 1) / 5), stepZ = Math.max(1, (b.maxZ() - b.minZ() + 1) / 5);
        int all = 0, wet = 0;
        for (int x = b.minX(); x <= b.maxX(); x += stepX) {
            for (int z = b.minZ(); z <= b.maxZ(); z += stepZ) {
                all++;
                engine.sample(x, z, c);
                byte kind = Surface.kind(c);
                if ((sea || kind != Surface.LAND) && kind != Surface.DRY_BED && c.waterTop > Math.floor(c.height)) wet++;
            }
        }
        return (double) wet / all;
    }
}
