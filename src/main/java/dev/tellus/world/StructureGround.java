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
import java.util.function.BiFunction;

/**
 * Buildings and the ground: villages and outposts get level ground under each house (the game does
 * this in its own noise terrain, which Tellus does not use), and nothing is built in a lake or
 * river.
 */
final class StructureGround {
    private StructureGround() {}

    /** The ground is shaped up to this many blocks around a house. */
    static final int REACH = 11;
    /** A house whose floor is further than this from the ground is under it or over it on purpose. */
    private static final double NEAR = 10, FAR = 20;
    /** A building goes when more of it than this would stand in water. */
    private static final double WET = 0.3;
    /** A ruin of the sea goes when less of it than this lies under the sea. */
    private static final double SUNK = 0.8;

    /** So much rock stays over halls under the ground. */
    private static final int COVER = 8;

    /** Level ground of one house: its box seen from above and the height of the ground under it. */
    record Pad(int x0, int z0, int x1, int z1, double ground) {}

    /**
     * Levels the ground of a chunk under the houses that stand on it. The grid holds the chunk plus
     * a border of one column; columns with water stay as they are, and none next to one sinks
     * below that water.
     */
    static void level(StructureManager structures, ChunkPos pos, double[] h, int[] water) {
        List<Pad> pads = new ArrayList<>();
        for (StructureStart start : structures.startsForStructure(pos, StructureGround::levels)) {
            for (Pad p : pads(start)) {
                if (p.x1 >= pos.getMinBlockX() - REACH - 1 && p.x0 <= pos.getMaxBlockX() + REACH + 1 && p.z1 >= pos.getMinBlockZ() - REACH - 1 && p.z0 <= pos.getMaxBlockZ() + REACH + 1) pads.add(p);
            }
        }
        level(pads, pos.getMinBlockX(), pos.getMinBlockZ(), 1, 18, h, water);
    }

    /** The level ground a structure asks for. */
    static List<Pad> pads(StructureStart start) {
        List<Pad> pads = new ArrayList<>();
        if (levels(start.getStructure())) {
            for (StructurePiece piece : start.getPieces()) {
                BoundingBox b = piece.getBoundingBox();
                int floor = b.minY();
                if (piece instanceof PoolElementStructurePiece p) {
                    // (Streets follow the ground instead.)
                    if (p.getElement().getProjection() != StructureTemplatePool.Projection.RIGID) continue;
                    floor += p.getGroundLevelDelta();
                }
                pads.add(new Pad(b.minX(), b.minZ(), b.maxX(), b.maxZ(), floor - 0.5));
            }
        }
        return pads;
    }

    /** The same for any grid of w x w columns, {@code step} blocks apart, with a border of one around the corner (bx, bz). */
    static void level(List<Pad> pads, int bx, int bz, int step, int w, double[] h, int[] water) {
        if (pads.isEmpty()) return;
        double[] was = h.clone();
        for (int dz = -1; dz < w - 1; dz++) {
            for (int dx = -1; dx < w - 1; dx++) {
                int k = (dz + 1) * w + dx + 1, x = bx + dx * step, z = bz + dz * step;
                if (water[k] > Math.floor(was[k])) continue;
                double most = 0, all = 0, sum = 0;
                for (Pad p : pads) {
                    int ox = Math.max(0, Math.max(p.x0 - x, x - p.x1)), oz = Math.max(0, Math.max(p.z0 - z, z - p.z1));
                    if (ox > REACH || oz > REACH) continue;
                    double near = MathUtil.smoothstep(REACH, 1, Math.sqrt(ox * ox + oz * oz))
                            * MathUtil.smoothstep(FAR, NEAR, Math.abs(p.ground - was[k]));
                    most = Math.max(most, near);
                    // (Under a house its own height counts and no other: lamps and tents hung over the mean of the houses around them.)
                    near = near * near / (0.001 + ox * ox + oz * oz);
                    all += near;
                    sum += near * p.ground;
                }
                if (most <= 0) continue;
                double level = MathUtil.lerp(most, was[k], sum / all);
                int wet = water[k];
                for (int q = 0; q < 4; q++) {
                    int nx = dx + (q == 0 ? 1 : q == 1 ? -1 : 0), nz = dz + (q == 2 ? 1 : q == 3 ? -1 : 0);
                    if (nx < -1 || nz < -1 || nx > w - 2 || nz > w - 2) continue;
                    int m = (nz + 1) * w + nx + 1;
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
     * are brought down to where the floor of the sea is. A village, an outpost, a temple or a mansion on a slope moves to
     * the most level place near by ({@code again} makes it there).
     */
    static void keepDry(ChunkAccess chunk, TerrainEngine engine, BiFunction<Structure, ChunkPos, StructureStart> again) {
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
            boolean level = !sea && (levels(s) || large(s));
            List<StructurePiece> pieces = level ? onLevelGround(s, start, false, engine, c) : start.getPieces(), dry = new ArrayList<>();
            // (First all of it on level ground near by; then, in the mountains, a hamlet on a ledge somewhat farther away.)
            for (int hamlet = 0; hamlet < (levels(s) ? 2 : 1) && level && pieces.isEmpty(); hamlet++) {
                for (ChunkPos other : levelPlaces(start.getChunkPos(), hamlet == 1, engine, c)) {
                    StructureStart moved = again.apply(s, other);
                    if (moved == null || !moved.isValid()) continue;
                    pieces = onLevelGround(s, moved, hamlet == 1, engine, c);
                    if (!pieces.isEmpty()) break;
                }
            }
            boolean gone = pieces.isEmpty() || !level && (sea ? underSea(pieces.get(0), engine, c) < SUNK : inWater(pieces.get(0), pieces.size() > 1, engine, c) > WET);
            for (StructurePiece piece : pieces) {
                if (gone) break;
                if (sea) {
                    if (underSea(piece, engine, c) >= SUNK) dry.add(piece);
                    continue;
                }
                if (street(piece) || inWater(piece, true, engine, c) <= WET) dry.add(piece);
                // (Only houses of a village stand each for itself: a mansion without some of its rooms was cut in two.)
                else if (!(piece instanceof PoolElementStructurePiece)) gone = true;
            }
            if (!gone && dry.equals(start.getPieces())) continue;
            if (kept == null) kept = new HashMap<>(starts);
            if (gone || dry.isEmpty()) kept.remove(s);
            else kept.put(s, new StructureStart(s, start.getChunkPos(), start.getReferences(), new PiecesContainer(dry)));
        }
        if (kept != null) chunk.setAllStarts(kept);
    }

    /** The ground under a house may fall away this far below its floor, or rise this far above it: so much is filled up or dug away. */
    private static final int FILL = 2, DIG = 3;
    /** Ground so far around a house has to be level as well. */
    private static final int AROUND = 3;
    /** The houses of a village lie at most so much higher or lower than its middle, and this much more for each block away from it. */
    private static final double SPREAD = 4, RISE = 0.06;
    /** A street climbs at most so many blocks for each of its length. */
    private static final double CLIMB = 0.3;
    /** Of a village at least so many houses stay, and this part of them; otherwise it is not there at all. */
    private static final int HOUSES = 4;
    private static final double MOST = 0.5;
    /** A hamlet has so many houses, no farther than this from its middle; the streets end so far behind the last of them. */
    private static final int FEWEST = 3, FEW = 5, NARROW = 40, END = 6;

    /**
     * The parts of a village or an outpost that stand on ground that can be levelled, one beside the other: on a cliff the
     * game set houses into the air and on the roofs of others. None when too little of it would be left.
     */
    private static List<StructurePiece> onFirmGround(List<StructurePiece> pieces, boolean hamlet, TerrainEngine engine, TerrainEngine.Column c) {
        List<StructurePiece> kept = new ArrayList<>();
        List<int[]> taken = new ArrayList<>();
        int houses = 0, stay = 0;
        for (int i = 0; i < pieces.size(); i++) {
            StructurePiece piece = pieces.get(i);
            BoundingBox b = piece.getBoundingBox();
            boolean street = street(piece);
            double[] ground = ground(street ? b : b.inflatedBy(AROUND), engine, c);
            if (street) {
                if (ground[1] - ground[0] <= Math.max(3, CLIMB * Math.max(b.getXSpan(), b.getZSpan()))) kept.add(piece);
                continue;
            }
            int floor = b.minY() + (piece instanceof PoolElementStructurePiece p ? p.getGroundLevelDelta() : 0) - 1;
            boolean house = b.getXSpan() * b.getZSpan() >= 25, firm = floor - ground[0] <= FILL && ground[1] - floor <= DIG;
            if (!taken.isEmpty()) {
                int[] middle = taken.get(0);
                double away = Math.hypot((b.minX() + b.maxX() - middle[0] - middle[2]) / 2.0, (b.minZ() + b.maxZ() - middle[1] - middle[3]) / 2.0);
                firm &= Math.abs(floor - middle[4]) <= (hamlet ? 2 : 1) * SPREAD + RISE * away && !(hamlet && (away > NARROW || house && stay >= FEW));
            }
            for (int[] o : taken) {
                if (!firm) break;
                firm = b.maxX() < o[0] || b.minX() > o[2] || b.maxZ() < o[1] || b.minZ() > o[3] || Math.abs(floor - o[4]) < 3;
            }
            if (house) houses++;
            if (!firm) {
                if (i == 0) return List.of();
                continue;
            }
            if (house) stay++;
            taken.add(new int[]{b.minX(), b.minZ(), b.maxX(), b.maxZ(), floor});
            kept.add(piece);
        }
        // (An outpost is one tower with some tents; it does without them.)
        if (houses <= 6) return kept;
        if (!hamlet) return stay < HOUSES || stay < MOST * houses ? List.of() : kept;
        if (stay < FEWEST) return List.of();
        kept.removeIf(piece -> street(piece) && taken.stream().noneMatch(o -> {
            BoundingBox b = piece.getBoundingBox();
            return b.maxX() >= o[0] - END && b.minX() <= o[2] + END && b.maxZ() >= o[1] - END && b.minZ() <= o[3] + END;
        }));
        return kept;
    }

    /** Whether a part of a village follows the ground, block by block. */
    static boolean street(StructurePiece piece) {
        return piece instanceof PoolElementStructurePiece p && p.getElement().getProjection() != StructureTemplatePool.Projection.RIGID;
    }

    /** Temples and mansions: temples were buried in a slope to the roof, and mansions stood on a wall. */
    private static boolean large(Structure s) {
        return s.type() == StructureType.WOODLAND_MANSION || s.type() == StructureType.DESERT_PYRAMID || s.type() == StructureType.JUNGLE_TEMPLE;
    }

    /** What of a structure can stand where it is: nothing where its middle is in water or on a slope. */
    private static List<StructurePiece> onLevelGround(Structure s, StructureStart start, boolean hamlet, TerrainEngine engine, TerrainEngine.Column c) {
        List<StructurePiece> pieces = start.getPieces();
        if (inWater(pieces.get(0), pieces.size() > 1, engine, c) > WET) return List.of();
        if (levels(s)) return onFirmGround(pieces, hamlet, engine, c);
        double[] ground = ground(start.getBoundingBox(), engine, c);
        return ground[1] - ground[0] > (s.type() == StructureType.WOODLAND_MANSION ? 14 : 5) ? List.of() : pieces;
    }

    /**
     * So many chunks a building may move, and so many places are tried; the same for a hamlet, which is smaller. (The game
     * looks for the buildings of a chunk eight chunks around it, and a village reaches five.)
     */
    private static final int MOVE = 3, TRIES = 5, MOVE_FEW = 5, TRIES_FEW = 12;

    /** The most level places near a chunk, the best first. */
    private static List<ChunkPos> levelPlaces(ChunkPos from, boolean hamlet, TerrainEngine engine, TerrainEngine.Column c) {
        // Heights every 8 blocks; a place is as good as the land around it is level: 40 blocks each way, or 24 for a hamlet.
        int move = hamlet ? MOVE_FEW : MOVE, wide = hamlet ? 3 : 5, n = 4 * move + 2 * wide + 1;
        double[] h = new double[n * n];
        for (int k = 0; k < h.length; k++) {
            engine.sampleFar(from.getMinBlockX() + 8 + (k % n - 2 * move - wide) * 8, from.getMinBlockZ() + 8 + (k / n - 2 * move - wide) * 8, c);
            h[k] = c.waterTop > c.height ? Double.NaN : c.height;
        }
        Map<ChunkPos, Double> places = new HashMap<>();
        for (int dz = -move; dz <= move; dz++) {
            for (int dx = -move; dx <= move; dx++) {
                int k = (2 * (dz + move) + wide) * n + 2 * (dx + move) + wide;
                if (dx == 0 && dz == 0 || Double.isNaN(h[k])) continue;
                double rough = 0;
                for (int oz = -wide; oz <= wide; oz++) {
                    for (int ox = -wide; ox <= wide; ox++) {
                        double o = h[k + oz * n + ox];
                        rough += (Double.isNaN(o) ? 8 : Math.min(12, Math.abs(o - h[k]))) / (2 + Math.hypot(ox, oz));
                    }
                }
                places.put(new ChunkPos(from.x + dx, from.z + dz), rough);
            }
        }
        return places.entrySet().stream().sorted(Map.Entry.<ChunkPos, Double>comparingByValue().thenComparingLong(e -> e.getKey().toLong()))
                .limit(hamlet ? TRIES_FEW : TRIES).map(Map.Entry::getKey).toList();
    }

    /** The lowest and the highest ground in a box seen from above. */
    private static double[] ground(BoundingBox b, TerrainEngine engine, TerrainEngine.Column c) {
        double low = Double.POSITIVE_INFINITY, high = Double.NEGATIVE_INFINITY;
        int nx = Math.min(6, b.getXSpan() / 3 + 1), nz = Math.min(6, b.getZSpan() / 3 + 1);
        for (int i = 0; i <= nx; i++) {
            for (int j = 0; j <= nz; j++) {
                engine.sample(b.minX() + (b.getXSpan() - 1) * i / nx, b.minZ() + (b.getZSpan() - 1) * j / nz, c);
                low = Math.min(low, Math.floor(c.height));
                high = Math.max(high, Math.floor(c.height));
            }
        }
        return new double[]{low, high};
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
