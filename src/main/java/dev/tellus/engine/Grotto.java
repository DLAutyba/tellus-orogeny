package dev.tellus.engine;

/**
 * A little cave that a brook flows out of: now and then, where the ground behind a spring rises
 * steeply enough, the water does not seep from the grass but comes out of the hill. A short cleft
 * leads to the mouth; behind it a passage of 10 to 25 blocks winds into the rock and ends in a small
 * chamber with a pool.
 */
public final class Grotto {
    /** What a grotto leaves of one column. */
    public static final class Cut {
        /** Y of the solid floor, of the highest water (below the floor when dry) and of the highest open block. */
        public int floor, water, ceiling;
        /** Material of the floor ({@link Surface} numbers). */
        public int soil;
        /** Blocks from its mouth. */
        public int in;
    }

    /** No part of a grotto is farther than this from its spring. */
    static final int REACH = 40;
    /** How many of the springs with a hill behind them get one. */
    static final double SHARE = 0.3;
    /** Height of the ground over the water that a passage needs, and the longest way to its mouth. */
    private static final int COVER = 5, CLEFT = 14;

    /** Whether there is a hill behind the spring at (x, z), with its water at {@code level}, that a passage can lead into. */
    static boolean hill(TerrainEngine engine, double x, double z, double level) {
        TerrainEngine.Column c = new TerrainEngine.Column();
        for (int a = 0; a < 8; a++) {
            double dx = Math.cos(a * Math.PI / 4), dz = Math.sin(a * Math.PI / 4);
            if (engine.bare((int) (x + 12 * dx), (int) (z + 12 * dz), c) > level + COVER && engine.bare((int) (x + 24 * dx), (int) (z + 24 * dz), c) > level + COVER + 3) return true;
        }
        return false;
    }

    /** The middle line, a point every block: half width and height of the cave there. */
    private final double[] x, z, wide, high;
    /** The first points lie under the open sky. */
    private final int open;
    /** Y of the water. */
    private final int level;
    private double minX = 1e9, minZ = 1e9, maxX = -1e9, maxZ = -1e9;

    private Grotto(double[] x, double[] z, double[] wide, double[] high, int open, int level) {
        this.x = x;
        this.z = z;
        this.wide = wide;
        this.high = high;
        this.open = open;
        this.level = level;
        for (int i = 0; i < x.length; i++) {
            minX = Math.min(minX, x[i] - wide[i]);
            maxX = Math.max(maxX, x[i] + wide[i]);
            minZ = Math.min(minZ, z[i] - wide[i]);
            maxZ = Math.max(maxZ, z[i] + wide[i]);
        }
    }

    @Override
    public String toString() {
        return x.length - open + " blocks behind a cleft of " + open + ", ends at " + (int) x[x.length - 1] + " " + (int) z[z.length - 1];
    }

    boolean touches(int x0, int z0, int x1, int z1) {
        return maxX >= x0 && minX <= x1 && maxZ >= z0 && minZ <= z1;
    }

    /** The grotto behind the spring at point {@code from} of a stream's course (px, pz), or null. */
    static Grotto dig(TerrainEngine engine, double[] px, double[] pz, int from, long hash) {
        TerrainEngine.Column c = new TerrainEngine.Column();
        // The first water of the brook: a little below its source, where it is wide enough.
        double sx = 0, sz = 0, gone = 0;
        int level = Integer.MIN_VALUE;
        for (int k = from; k + 1 < px.length && gone < 16 && level == Integer.MIN_VALUE; k++) {
            double dx = px[k + 1] - px[k], dz = pz[k + 1] - pz[k], len = Math.sqrt(dx * dx + dz * dz);
            for (double t = 0; t < len; t += 0.7) {
                sx = px[k] + dx * t / len;
                sz = pz[k] + dz * t / len;
                int ground = floor(engine, sx, sz, c);
                if (c.waterTop > ground) {
                    if (c.lake || c.riverWidth > 5) return null;
                    level = c.waterTop;
                    break;
                }
            }
            gone += len;
        }
        if (level <= EngineSettings.SEA_LEVEL) return null;

        // Into the hill, where the ground rises most.
        double best = 0, way = 0;
        for (int a = 0; a < 12; a++) {
            double angle = a * Math.PI / 6, rise = 0;
            for (int d = 8; d <= 20; d += 6) rise += Math.min(16, floor(engine, sx + d * Math.cos(angle), sz + d * Math.sin(angle), c) - level);
            if (rise > best) {
                best = rise;
                way = angle;
            }
        }
        if (best < 2 * COVER) return null;

        int length = 10 + (int) (16 * Hash.unit(Hash.mix(hash + 1))), open = -1, n = 0;
        double bend = 0.12 * (Hash.unit(Hash.mix(hash + 2)) - 0.5);
        double[] x = new double[CLEFT + length + 1], z = new double[x.length], roof = new double[x.length];
        while (n < x.length && (open < 0 || n < open + length)) {
            x[n] = sx;
            z[n] = sz;
            double ox = -Math.sin(way), oz = Math.cos(way);
            int cover = floor(engine, sx, sz, c) - level;
            boolean wet = n > 1 && c.waterTop >= level;
            int aside = open < 0 ? 2 : 3;
            for (int side = -aside; side <= aside && n > 2; side += 2 * aside) {
                cover = Math.min(cover, floor(engine, sx + side * ox, sz + side * oz, c) - level);
                wet |= c.waterTop > level;
            }
            // (The banks of the cleft must hold the water, and a passage never breaks through the ground.)
            if (open < 0 && cover >= COVER) open = n;
            if (open < 0 && (n >= CLEFT || n > 2 && cover < 0 || n > 5 && wet)) return null;
            if (open >= 0 && (cover < COVER || wet)) break;
            roof[n++] = cover - 2.4;
            way += bend + 0.5 * (Hash.unit(Hash.mix(hash + 100 + n)) - 0.5);
            sx += Math.cos(way);
            sz += Math.sin(way);
        }
        if (open < 0 || n - open < 9) return null;

        double[] wide = new double[n], high = new double[n];
        double phase = 6 * Hash.unit(Hash.mix(hash + 3)), hall = 2.6 + 0.9 * Hash.unit(Hash.mix(hash + 4));
        for (int i = 0; i < n; i++) {
            double chamber = MathUtil.smoothstep(7, 3, n - 1 - i), mouth = MathUtil.smoothstep(4, 0, i - open);
            wide[i] = i < open ? 1.5 : MathUtil.lerp(chamber, 1.75 + 0.35 * Math.sin(phase + 0.8 * i) + 0.35 * mouth, hall);
            high[i] = Math.min(roof[i], MathUtil.lerp(chamber, 2.7 + 0.5 * Math.sin(phase + 1.1 * i) + 0.8 * mouth, hall + 1));
        }
        return new Grotto(java.util.Arrays.copyOf(x, n), java.util.Arrays.copyOf(z, n), wide, high, open, level);
    }

    private static int floor(TerrainEngine engine, double x, double z, TerrainEngine.Column c) {
        engine.sample((int) Math.floor(x), (int) Math.floor(z), c);
        return (int) Math.floor(c.height);
    }

    /** What is dug out of the column at (bx, bz) with its ground at Y {@code ground}; false when nothing. */
    public boolean cut(int bx, int bz, int ground, Cut out) {
        double px = bx + 0.5, pz = bz + 0.5;
        if (ground < level || px < minX || px > maxX || pz < minZ || pz > maxZ) return false;
        int at = -1;
        double q = 1, away = 0;
        for (int i = 0; i < x.length; i++) {
            double d = Math.sqrt(MathUtil.sq(px - x[i]) + MathUtil.sq(pz - z[i]));
            if (d < q * wide[i]) {
                q = d / wide[i];
                at = i;
                away = d;
            }
        }
        if (at < 0) return false;
        boolean pool = at > x.length - 6;
        boolean wet = pool ? q < 0.66 : away < 0.8;
        out.floor = wet ? level - (pool && q < 0.36 ? 2 : 1) : level;
        out.water = wet ? level : Integer.MIN_VALUE;
        out.ceiling = at < open ? ground : level + Math.max(1, (int) Math.round((0.5 + high[at]) * Math.sqrt(1 - q * q)));
        // (No lid of a single block over the mouth.)
        if (out.ceiling >= ground - 1) out.ceiling = ground;
        out.in = Math.max(0, at - open);
        double u = Hash.unit(Hash.cell(0x6707L, bx, bz));
        out.soil = wet ? u < 0.45 ? Surface.GRAVEL : u < 0.6 ? Surface.CLAY : Surface.STONE
                : u < 0.24 ? Surface.MOSSY : u < 0.36 ? Surface.GRAVEL : u < 0.46 ? Surface.COBBLE : Surface.STONE;
        return true;
    }
}
