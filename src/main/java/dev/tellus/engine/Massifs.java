package dev.tellus.engine;

import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Mountains that stand alone in low land, far from any range: what is left of a harder rock after everything around
 * it was worn away. Three kinds: table mountains (Table Mountain, the tepuis), bare domes (Sugarloaf, Uluru) and groups
 * of towers (Meteora). They stand on the land like hills, and like those stand back from rivers and lakes.
 *
 * <p>In every square of the world there is room for one; the seed and the square alone say which.
 */
final class Massifs {
    private static final int CELL = 4200;
    /** Kept: any 32 x 32 squares side by side. */
    private static final int WINDOW = 5;
    static final int TABLE = 0, DOME = 1, TOWERS = 2;
    /** How far the foot reaches, in sizes. */
    private static final double FOOT = 1.7;
    /** Width of the squares in which towers stand, one in each. */
    private static final double TOWER = 64;
    private static final int GRID = 4;

    /** Whether the land at a place is low and level enough. */
    interface Land {
        boolean at(double x, double z);
    }

    /** How far inside a continent a place is, 0..1. */
    interface Inland {
        double at(double x, double z);
    }

    record Massif(int kind, double x, double z, double size, double height, double turn, double stretch, boolean tiers, long own) {}

    private record Cell(int i, int j, Massif massif) {}

    private final long seed;
    private final Land land;
    private final Inland inland;
    private final Noise shape;
    private final AtomicReferenceArray<Cell> cells = new AtomicReferenceArray<>(1 << 2 * WINDOW);

    Massifs(long seed, Land land, Inland inland) {
        this.seed = seed;
        this.land = land;
        this.inland = inland;
        this.shape = new Noise(Hash.derive(seed, 1));
    }

    /**
     * How much higher the land is at (x, z) for one of them, in blocks. Drawn smoothly between points four blocks apart, the
     * same that {@link Erosion} looks at: with anything finer than it can see, needles stood on the towers.
     */
    double at(int x, int z) {
        // (None reaches out of its own square.)
        Massif m = massif(Math.floorDiv(x, CELL), Math.floorDiv(z, CELL));
        if (m == null) return 0;
        double dx = x - m.x, dz = z - m.z, far = FOOT * 1.6 * m.size + 12;
        if (dx * dx + dz * dz >= far * far) return 0;
        int i = Math.floorDiv(x, GRID), j = Math.floorDiv(z, GRID);
        double u = (x - i * GRID) / (double) GRID, v = (z - j * GRID) / (double) GRID, sum = 0;
        for (int b = -1; b <= 2; b++) {
            double w = share(b, v);
            if (w == 0) continue;
            for (int a = -1; a <= 2; a++) {
                double q = share(a, u);
                if (q != 0) sum += w * q * raw(m, (i + a) * GRID, (j + b) * GRID);
            }
        }
        return Math.max(0, sum);
    }

    /** 0 on one of them and close to it, 1 far from all. */
    double away(double x, double z) {
        Massif m = massif((int) Math.floor(x / CELL), (int) Math.floor(z / CELL));
        if (m == null) return 1;
        double far = FOOT * 1.6 * m.size + 12;
        // (Up to the edge of its square, over which the next one is not seen.)
        double edge = Math.min(Math.min(m.x - Math.floor(x / CELL) * CELL, (Math.floor(x / CELL) + 1) * CELL - m.x), Math.min(m.z - Math.floor(z / CELL) * CELL, (Math.floor(z / CELL) + 1) * CELL - m.z));
        return MathUtil.smoothstep(far, Math.max(far + 1, Math.min(far + 500, edge)), Math.hypot(x - m.x, z - m.z));
    }

    /** Share of the point k steps on (-1 to 2) in the smooth curve at t between points 0 and 1. */
    private static double share(int k, double t) {
        return switch (k) {
            case -1 -> 0.5 * t * (-1 + t * (2 - t));
            case 0 -> 1 + 0.5 * t * t * (3 * t - 5);
            case 1 -> 0.5 * t * (1 + t * (4 - 3 * t));
            default -> 0.5 * t * t * (t - 1);
        };
    }

    private double raw(Massif m, double x, double z) {
        double dx = x - m.x, dz = z - m.z;
        double c = Math.cos(m.turn), s = Math.sin(m.turn), u = (dx * c + dz * s) / m.stretch, v = (dz * c - dx * s) * m.stretch;
        double r = Math.sqrt(u * u + v * v) / m.size;
        // (Bays and spurs, or it would be a cake.)
        r *= 1 + 0.34 * shape.fbm(x, z, 1 / (1.5 * m.size), 2) + 0.07 * shape.sample(x / 67 + 3.3, z / 67 - 8.1);
        if (r >= FOOT) return 0;
        double out = (FOOT - r) / (FOOT - 1), foot = Math.min(1, out);
        foot *= foot;
        if (m.kind == TABLE) {
            double wall = m.tiers ? 0.45 * MathUtil.smoothstep(1, 0.92, r) + 0.55 * MathUtil.smoothstep(0.8, 0.71, r) : MathUtil.smoothstep(1, 0.91, r);
            return m.height * (0.32 * foot + 0.68 * wall) + 5 * wall * shape.fbm(x + 700, z, 1.0 / 130, 2);
        }
        if (m.kind == DOME) {
            // (One side is steep, the other runs out: a loaf without that.)
            double q = Math.min(1, r * (1 + 0.22 * u / m.size));
            return m.height * (0.13 * foot + 0.87 * Math.pow(1 - q * q * Math.sqrt(q), 0.72));
        }
        double stand = r >= 1 ? 0 : towers(x, z, m.own) * MathUtil.smoothstep(1, 0.45, r);
        return m.height * (0.24 * foot * (0.6 + 0.4 * MathUtil.smoothstep(1.2, 0.3, r)) + 0.76 * stand);
    }

    /** Towers side by side with clefts between them, each of its own height, 0..1; some have fallen. */
    private double towers(double x, double z, long own) {
        x = x / TOWER + 0.16 * shape.sample(x / 31 + 5.5, z / 31);
        z = z / TOWER + 0.16 * shape.sample(x * TOWER / 31 - 7.9, z / 31 + 2.4);
        int ix = (int) Math.floor(x), iz = (int) Math.floor(z);
        double first = 9, second = 9;
        long tower = 0;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                long e = Hash.cell(own, ix + dx, iz + dz);
                double px = ix + dx + 0.12 + 0.76 * Hash.unit(e) - x, pz = iz + dz + 0.12 + 0.76 * Hash.unit(Hash.mix(e + 1)) - z, d = Math.sqrt(px * px + pz * pz);
                if (d < first) {
                    second = first;
                    first = d;
                    tower = e;
                } else if (d < second) {
                    second = d;
                }
            }
        }
        double high = Hash.unit(Hash.mix(tower + 2));
        if (high < 0.2) return 0;
        return (0.3 + 0.7 * high) * MathUtil.smoothstep(0.06, 0.3, second - first);
    }

    /** The one of a square, or null. */
    Massif massif(int i, int j) {
        int mask = (1 << WINDOW) - 1, slot = (i & mask) << WINDOW | j & mask;
        Cell c = cells.get(slot);
        if (c == null || c.i != i || c.j != j) cells.set(slot, c = new Cell(i, j, grow(i, j)));
        return c.massif;
    }

    private Massif grow(int i, int j) {
        long h = Hash.cell(seed, i, j);
        double[] u = new double[8];
        for (int k = 0; k < u.length; k++) u[k] = Hash.unit(Hash.mix(h + k));
        if (u[0] > 0.6) return null;
        // (Old sandstone lies level in the heart of a continent: more tables there. Near the sea more domes and towers.)
        double table = 0.32 + 0.2 * inland.at((i + 0.5) * CELL, (j + 0.5) * CELL);
        int kind = u[1] < table ? TABLE : u[1] < table + 0.52 * (1 - table) ? DOME : TOWERS;
        double size = kind == TABLE ? 170 + 210 * u[2] : kind == DOME ? 90 + 95 * u[2] : 170 + 130 * u[2];
        double height = kind == TABLE ? 75 + 85 * u[3] : kind == DOME ? 80 + 70 * u[3] : 65 + 55 * u[3];
        double room = FOOT * 1.6 * size / CELL;
        double x = (i + room + (1 - 2 * room) * u[4]) * CELL, z = (j + room + (1 - 2 * room) * u[5]) * CELL;
        for (int k = 0; k < 5; k++) {
            double a = k * Math.PI / 2, d = k == 4 ? 0 : 1.2 * size;
            if (!land.at(x + d * Math.cos(a), z + d * Math.sin(a))) return null;
        }
        return new Massif(kind, x, z, size, height, Math.PI * u[6], 1 + 0.28 * u[7], kind == TABLE && (h & 1) == 0, h);
    }
}
