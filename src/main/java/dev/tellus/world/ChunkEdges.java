package dev.tellus.world;

import dev.tellus.engine.TerrainEngine;

import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * The outermost columns of the chunks made lately. Every chunk looks one block past its border, for slopes and for the
 * water next door, and that block is the outermost column of its neighbour: whoever comes second takes it from here
 * instead of working it out again. (A column is the same whoever asks for it, see TerrainEngine#sample.)
 */
final class ChunkEdges {
    /** Any 32 x 32 chunks side by side have places of their own. */
    private static final int SIDE = 32;

    private record Edge(TerrainEngine engine, int cx, int cz, double[] h, int[] water, short[] slide, byte[] kind, boolean[] beach) {}

    private final AtomicReferenceArray<Edge> edges = new AtomicReferenceArray<>(SIDE * SIDE);

    private static int slot(int cx, int cz) {
        return (cx & SIDE - 1) * SIDE + (cz & SIDE - 1);
    }

    /** Where a column of the edge is kept: west, east, north, south. */
    private static int index(int lx, int lz) {
        return lx == 0 ? lz : lx == 15 ? 16 + lz : lz == 0 ? 32 + lx : 48 + lx;
    }

    /** Puts the column at block (x, z), just outside a chunk, at place k of its arrays. False if nobody has made it. */
    boolean take(TerrainEngine engine, int x, int z, int k, double[] h, int[] water, short[] slide, byte[] kind, boolean[] beach) {
        int cx = x >> 4, cz = z >> 4;
        Edge e = edges.get(slot(cx, cz));
        if (e == null || e.cx != cx || e.cz != cz || e.engine != engine) return false;
        int i = index(x & 15, z & 15);
        h[k] = e.h[i];
        water[k] = e.water[i];
        slide[k] = e.slide[i];
        kind[k] = e.kind[i];
        beach[k] = e.beach[i];
        return true;
    }

    /** Remembers the edge of a chunk, from arrays of 18 x 18 columns that begin one block outside it. */
    void keep(TerrainEngine engine, int cx, int cz, double[] h, int[] water, short[] slide, byte[] kind, boolean[] beach) {
        Edge e = new Edge(engine, cx, cz, new double[64], new int[64], new short[64], new byte[64], new boolean[64]);
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx += lz == 0 || lz == 15 ? 1 : 15) {
                int k = (lz + 1) * 18 + lx + 1, i = index(lx, lz);
                e.h[i] = h[k];
                e.water[i] = water[k];
                e.slide[i] = slide[k];
                e.kind[i] = kind[k];
                e.beach[i] = beach[k];
            }
        }
        edges.set(slot(cx, cz), e);
    }

    void clear() {
        for (int i = 0; i < edges.length(); i++) edges.set(i, null);
    }
}
