package dev.tellus.engine;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * The shapes of the trees: every kind in four ages, every age in sixteen shapes (four skeletons times four crowns).
 * A shape is drawn once, from its arms and the clouds of leaves on them, and kept: a tree in the world is only a copy
 * of it, turned one of four ways. Knows nothing of the game, so that it can be tested and drawn without it.
 */
public final class TreeShapes {
    public static final int AGES = 4, SHAPES = 16;
    /** Leaves further than this from the wood fall off in the game. */
    public static final int LEAF_REACH = 6;
    /** No part of a tree is further from its trunk: the game lets nothing be built beyond the next chunk. */
    public static final int WIDEST = 14;
    /** A whole block of wood; 6 is a twig four sixteenths wide. */
    public static final int FULL = 0;
    public static final int YOUNG = 0, HALF = 1, GROWN = 2, OLD = 3;

    public enum Kind { OAK, OLD_OAK, BIRCH, SPRUCE, PINE, CROOKED_PINE, WILLOW, ACACIA, DARK_OAK, JUNGLE, CHERRY, DEAD, BUSH }

    /** A tree at the origin. Logs with the way they lie (0 up, 1 along x, 2 along z, 3 bark all round: no sawn end shows) plus four times how thin they are ({@link #FULL} or 1 to 6, each two sixteenths of a block narrower), leaves with their distance to the wood. */
    public record Shape(byte[] logs, byte[] leaves, int trunk) {
        public int height() {
            int top = 0;
            for (int i = 1; i < logs.length; i += 4) top = Math.max(top, logs[i]);
            for (int i = 1; i < leaves.length; i += 4) top = Math.max(top, leaves[i]);
            return top + 1;
        }
    }

    private static final AtomicReferenceArray<Shape> MADE = new AtomicReferenceArray<>(Kind.values().length * AGES * SHAPES);

    private TreeShapes() {}

    public static Shape get(Kind kind, int age, int shape) {
        int at = (kind.ordinal() * AGES + age) * SHAPES + shape;
        Shape s = MADE.get(at);
        if (s == null) MADE.set(at, s = new Pen(kind, age, shape).draw());
        return s;
    }

    /** Draws one shape. */
    private static final class Pen {
        private final Kind kind;
        private final int age, frame, crown;
        private final Random r;
        private final Map<Integer, Integer> wood = new HashMap<>(), leaves = new HashMap<>();
        /** Where the trunk stands at every height. */
        private final int[] stemX = new int[64], stemZ = new int[64];
        /** Where the thin side of a lopsided crown lies. */
        private final double bareSide;
        /** How wide the wood is that is drawn now, in sixteenths of a block; and the stem at every height. */
        private int bore = 16;
        private final int[] stemWide = new int[64];

        Pen(Kind kind, int age, int shape) {
            this.kind = kind;
            this.age = age;
            frame = shape & 3;
            crown = shape >> 2;
            r = new Random(Hash.mix(kind.ordinal() * 4096L + age * 64L + shape + 0x7EE5L));
            bareSide = 2 * Math.PI * r.nextDouble();
        }

        /**
         * How wide a single stem is, t of the way up (0..1): four sizes for every age, and thinner towards the top.
         * (A whole block under the small crown of a young tree was a post with a hat.)
         */
        private int stem(double t) {
            int foot = switch (age) {
                case YOUNG -> 4 + 2 * (frame + 1 >> 1);
                case HALF -> 8 + 2 * (crown + 1 >> 1);
                case GROWN -> kind == Kind.CROOKED_PINE ? 8 + 2 * (crown + 1 >> 1) : frame == 1 ? 14 : 16;
                default -> 16;
            };
            return even(MathUtil.lerp(MathUtil.clamp((t - 0.4) / 0.6, 0, 1), foot, Math.min(foot, by(4, 6, 8, 10))));
        }

        /** A width there is a block for. */
        private static int even(double w) {
            return Math.max(4, Math.min(16, 2 * (int) Math.round(w / 2)));
        }

        private double between(double a, double b) {
            return a + (b - a) * r.nextDouble();
        }

        private int by(int young, int half, int grown, int old) {
            return age == YOUNG ? young : age == HALF ? half : age == GROWN ? grown : old;
        }

        private double by(double young, double half, double grown, double old) {
            return age == YOUNG ? young : age == HALF ? half : age == GROWN ? grown : old;
        }

        Shape draw() {
            int trunk = 1;
            switch (kind) {
                case OAK -> trunk = broad(by(4, 7, 11, 15) + r.nextInt(by(2, 3, 4, 5)), by(1, 2, 4, 5), by(1.7, 3.1, 4.9, 6.6), age == OLD ? 2 : 1, 0.95);
                case DARK_OAK -> trunk = broad(by(4, 7, 10, 13) + r.nextInt(by(2, 2, 3, 4)), by(2, 3, 4, 5), by(1.8, 3.2, 5.2, 7.0), age >= GROWN ? 2 : 1, 0.95);
                case OLD_OAK -> trunk = oldOak();
                case BIRCH -> birch();
                case SPRUCE -> trunk = spruce();
                case PINE -> pine();
                case CROOKED_PINE -> crookedPine();
                case WILLOW -> trunk = willow();
                case ACACIA -> acacia();
                case JUNGLE -> trunk = jungle();
                case CHERRY -> cherry();
                case DEAD -> dead();
                case BUSH -> bush();
            }
            return done(trunk);
        }

        // ---- the parts trees are made of ----

        private static int key(int x, int y, int z) {
            return (x + 64) << 16 | (y + 64) << 8 | (z + 64);
        }

        private void log(int x, int y, int z, int way) {
            if (Math.max(Math.abs(x), Math.abs(z)) <= WIDEST) wood.merge(key(x, y, z), way + 2 * (16 - bore), (a, b) -> b >> 2 < a >> 2 ? b : a);
        }

        private void leaf(int x, int y, int z) {
            if (y >= (kind == Kind.BUSH ? 0 : 1) && Math.max(Math.abs(x), Math.abs(z)) <= WIDEST) leaves.putIfAbsent(key(x, y, z), 99);
        }

        /** A trunk that may lean or bend; gives back where it ends. A thick one stands on spread roots. */
        private double[] trunk(int high, int thick, double lean) {
            double way = 2 * Math.PI * r.nextDouble(), px = 0, pz = 0;
            int x = 0, z = 0, moved = -9, apart = age <= HALF ? 1 : kind == Kind.PINE ? 4 : thick > 1 ? 6 : 3;
            for (int h = -2; h < high; h++) {
                bore = thick > 1 ? 16 : stem(h / (double) high);
                if (h >= 0) {
                    stemWide[h] = bore;
                    stemX[h] = x;
                    stemZ[h] = z;
                }
                // (Straight at the foot. Bent: first one way, then back.)
                // (A birch bends only up in its crown: lower down the bare white trunk had a knee.)
                double foot = kind == Kind.BIRCH || kind == Kind.OAK || kind == Kind.DARK_OAK ? 0.5 : kind == Kind.JUNGLE ? 0.4 : 0.3, t = Math.max(0, h / (double) high - foot) / (1 - foot), off = frame == 3 ? lean * 0.9 * Math.sin(Math.PI * 1.1 * t) : lean * t * t;
                int tx = (int) Math.round(off * Math.cos(way)), tz = (int) Math.round(off * Math.sin(way));
                for (int k = 0; k < thick * thick; k++) log(x + k % thick, h, z + k / thick, 0);
                // (One step sideways at a time, and both pieces touch: else the upper part hung in the air.)
                // (With some blocks between two steps the bend is a curve; two at once were a broken pole.)
                if (h > 1 && h - moved >= apart && (tx != x || tz != z)) {
                    moved = h;
                    if (Math.abs(tx - x) >= Math.abs(tz - z)) x += Integer.signum(tx - x);
                    else z += Integer.signum(tz - z);
                    for (int k = 0; k < thick * thick; k++) log(x + k % thick, h, z + k / thick, 0);
                }
            }
            px = x;
            pz = z;
            bore = 16;
            if (thick > 1) {
                // (One root to each side, running out into the ground: more of them made a box around the foot.)
                for (int side = 0; side < 4; side++) {
                    int along = r.nextInt(thick), up = r.nextInt(age == OLD ? 3 : 2) - (age == OLD ? 0 : 1), far = side % 2 == 0 ? -1 : thick, out = side % 2 == 0 ? -1 : 1;
                    for (int h = -2; h <= up; h++) log(side < 2 ? far : along, h, side < 2 ? along : far, 0);
                    if (up < 0 || r.nextInt(4) == 0) continue;
                    for (int more = 1; more <= (age == OLD ? 2 : 1); more++) {
                        bore = 16 - 4 * more;
                        for (int h = -2; h <= 0; h++) log(side < 2 ? far + more * out : along, h, side < 2 ? along : far + more * out, h == 0 ? side < 2 ? 1 : 2 : 0);
                        if (r.nextBoolean()) break;
                    }
                    bore = 16;
                }
            }
            return new double[] {px + (thick - 1) / 2.0, high - 1, pz + (thick - 1) / 2.0};
        }

        /** An arm from a place on the trunk; at first it goes out, further on it turns up. Gives back its end. */
        private double[] arm(double x, double y, double z, double way, double far, double rise, double turn) {
            boolean stems = kind == Kind.ACACIA || kind == Kind.CHERRY;
            return arm(x, y, z, way, far, rise, turn, stems ? by(4, 8, 12, 16) : by(4, 6, 10, kind == Kind.OLD_OAK ? 16 : 14));
        }

        /** An arm so wide where it begins, and thinner all the way to its end. */
        private double[] arm(double x, double y, double z, double way, double far, double rise, double turn, int from) {
            double px = x, py = y, pz = z;
            int steps = Math.max(1, (int) Math.round(far)), lx = (int) Math.round(x), ly = (int) Math.round(y), lz = (int) Math.round(z);
            double bend = between(-0.5, 0.5);
            for (int k = 1; k <= steps; k++) {
                double t = k / (double) steps, w = way + bend * t;
                bore = even(MathUtil.lerp((k - 0.5) / steps, from, by(4, 4, 4, 6)));
                px += Math.cos(w);
                pz += Math.sin(w);
                py += rise + turn * t * t;
                int nx = (int) Math.round(px), ny = (int) Math.round(py), nz = (int) Math.round(pz);
                // (Every piece touches the one before it.)
                while (lx != nx || ly != ny || lz != nz) {
                    if (ly != ny) {
                        ly += Integer.signum(ny - ly);
                        log(lx, ly, lz, 0);
                    } else if (lx != nx && (lz == nz || r.nextBoolean())) {
                        lx += Integer.signum(nx - lx);
                        log(lx, ly, lz, 1);
                    } else {
                        lz += Integer.signum(nz - lz);
                        log(lx, ly, lz, 2);
                    }
                }
            }
            bore = 16;
            return new double[] {px, py, pz};
        }

        /** A side arm from the middle of another one, with a small tuft at its end. */
        private void fork(double x, double y, double z, double[] end, double way, double far, double puff) {
            double s = between(0.45, 0.65), turn = (r.nextBoolean() ? 1 : -1) * between(0.7, 1.1);
            double[] e = arm(x + s * (end[0] - x), y + s * (end[1] - y), z + s * (end[2] - z), way + turn, Math.max(1.4, far), 0.35, 0.2, by(4, 4, 6, 8));
            if (puff > 0) cloud(e[0], e[1] + 0.4, e[2], puff, 0.8 * puff);
        }

        /** Short dead twigs on the bare part of a stem. */
        private void stubs(double from, double to, int many) {
            bore = 4;
            for (int k = 0; k < many; k++) {
                int h = (int) Math.round(between(from, to)), side = r.nextInt(4);
                log(stemX[h] + (side == 0 ? 1 : side == 1 ? -1 : 0), h, stemZ[h] + (side == 2 ? 1 : side == 3 ? -1 : 0), side < 2 ? 1 : 2);
            }
            bore = 16;
        }

        /** A round cloud of leaves with an uneven rim. */
        private void cloud(double x, double y, double z, double wide, double tall) {
            double a = 2 * Math.PI * r.nextDouble(), b = 2 * Math.PI * r.nextDouble();
            int n = (int) Math.ceil(wide) + 1, m = (int) Math.ceil(tall);
            int cx = (int) Math.round(x), cy = (int) Math.round(y), cz = (int) Math.round(z);
            for (int h = -m; h <= m; h++) for (int i = -n; i <= n; i++) for (int j = -n; j <= n; j++) {
                double turn = Math.atan2(j, i), rim = wide * (1 + 0.13 * Math.sin(2 * turn + a) + 0.09 * Math.sin(3 * turn + b));
                // (Flat below, round above.)
                double up = h / (h < 0 ? 0.8 * tall : tall), d = (i * i + j * j) / (rim * rim) + up * up;
                if (d > 1 || d > 0.72 && r.nextInt(5) == 0) continue;
                // (Under a tree that grew alone one can stand: cattle keep it open.)
                if (kind == Kind.OLD_OAK && cy + h < by(1, 2, 4, 5)) continue;
                leaf(cx + i, cy + h, cz + j);
            }
        }

        /** Whether this side of the crown is there at all: a one-sided crown, one with gaps, one with a dead top. */
        private double full(double way, double high) {
            if (crown == 1) return 1 - (kind == Kind.OLD_OAK ? 0.3 : 0.65) * Math.max(0, Math.cos(way - bareSide));
            if (crown == 2) return r.nextInt(4) == 0 ? 0 : 1.05;
            if (deadTop()) return high > 0.86 ? 0 : 1;
            if (crown == 3) return high > 0.86 ? 0.8 : 1;
            return 1;
        }

        /** The top of one very old tree in sixteen is bare wood. */
        private boolean deadTop() {
            return crown == 3 && frame == 0 && age == OLD;
        }

        // ---- the kinds ----

        /** A broad-leaved tree of the wood: a clear trunk, arms in the upper part, an uneven dome. */
        private int broad(int high, int clear, double wide, int thick, double flat) {
            double lean = frame == 0 ? 0 : by(0.4, 1, 1.6, 2.2);
            int stem = Math.max(clear + 1, high - by(1, 2, 3, 3));
            double[] top = trunk(stem, thick, frame == 2 ? 0 : lean);
            if (age == YOUNG) {
                // (Two uneven tufts, one over the other: a single one was a cube on a stick.)
                double out = 2 * Math.PI * r.nextDouble();
                cloud(top[0], stem - 0.6, top[2], wide + 0.5, 1.3);
                cloud(top[0] + 0.8 * Math.cos(out), stem + 0.9, top[2] + 0.8 * Math.sin(out), wide - 0.1, 1.2);
                for (int k = 0; k < 4; k++) {
                    double way = out + 1.6 * k;
                    leaf((int) Math.round(top[0] + (wide + 0.9) * Math.cos(way)), stem - 1 - (k & 1), (int) Math.round(top[2] + (wide + 0.9) * Math.sin(way)));
                }
                return 1;
            }
            int arms = by(0, 4, 8, 9) + r.nextInt(2);
            double turn = 2 * Math.PI * r.nextDouble(), puff = by(0, 1.9, 2.7, 3.2), tall = puff * flat;
            for (int a = 0; a < arms; a++) {
                double t = a / (double) (arms - 1), way = turn + 2.4 * a, from = MathUtil.lerp(t, clear + 0.5, stem - 1.0), f = Math.max(full(way, t), t < 0.5 ? 0.62 : 0);
                if (f < 0.2) continue;
                double out = (wide - 0.75 * puff) * f * between(0.8, 1.1) * (1 - 0.35 * t * t);
                double[] e = arm(stemX[(int) Math.round(from)] + (thick - 1) / 2.0, from, stemZ[(int) Math.round(from)] + (thick - 1) / 2.0, way, out, between(0.2, 0.45) + 0.45 * t, 0.3); // (level ones were beams under the crown)
                cloud(e[0], e[1] + 0.5, e[2], puff * between(0.85, 1.15), tall);
                if (age >= GROWN && out > 1.8) fork(stemX[(int) Math.round(from)] + (thick - 1) / 2.0, from, stemZ[(int) Math.round(from)] + (thick - 1) / 2.0, e, way, 0.5 * out, 0.6 * puff);
            }
            if (frame == 2) {
                // (Forked: two leaders instead of one.)
                for (int k = 0; k < 2; k++) {
                    double[] e = arm(top[0], stem - 1, top[2], turn + 1 + Math.PI * k, by(0, 1, 2, 2.6), 1.1, 0);
                    if (!deadTop()) cloud(e[0], e[1] + 0.5, e[2], puff, tall);
                }
            } else if (!deadTop()) cloud(top[0], stem + 0.3 * tall, top[2], 1.1 * puff, 1.1 * tall);
            else for (int h = stem; h < stem + by(0, 1, 2, 3); h++) log((int) Math.round(top[0]), h, (int) Math.round(top[2]), 0);
            return thick;
        }

        /** The oak that grew alone: a short huge trunk, low heavy arms that turn up at their ends, a broad lopsided dome. */
        private int oldOak() {
            if (age == YOUNG) return broad(4 + r.nextInt(2), 1, 2.2, 1, 0.8);
            int high = by(0, 8, 12, 15) + r.nextInt(by(1, 3, 4, 4)), thick = by(1, 1, 2, 3), stem = (int) Math.round(0.62 * high), arms = by(0, 7, 9, 11);
            double wide = by(0, 4.2, 7.0, 9.4), puff = by(0, 2.1, 2.9, 3.4), tall = 0.8 * puff;
            double[] top = trunk(stem, thick, frame == 0 ? 0 : by(0, 0.7, 1.2, 1.5));
            double turn = 2 * Math.PI * r.nextDouble(), longSide = 2 * Math.PI * r.nextDouble();
            for (int a = 0; a < arms; a++) {
                double t = a / (double) (arms - 1), way = turn + 2.4 * a, from = MathUtil.lerp(t, 0.5, 0.98) * stem, f = full(way, 0.8 * t);
                if (f < 0.2) continue;
                // (One side reaches further; the lowest arms run out level, the upper ones climb.)
                double out = (wide - 0.7 * puff) * f * (1 + 0.18 * Math.cos(way - longSide)) * Math.sqrt(1 - 0.72 * t * t) * between(0.9, 1.1);
                double rise = MathUtil.lerp(t, 0.12, 0.8), up = MathUtil.lerp(t, 0.55, 0.35);
                double[] e = arm(stemX[(int) Math.round(from)] + (thick - 1) / 2.0, from, stemZ[(int) Math.round(from)] + (thick - 1) / 2.0, way, out, rise, up);
                cloud(e[0], e[1] + 0.4, e[2], puff * between(0.85, 1.15), tall);
                if (out > 5) {
                    double s = way + (r.nextBoolean() ? 0.8 : -0.8);
                    double[] g = arm(top[0] + 0.55 * (e[0] - top[0]), from + 0.45 * (e[1] - from), top[2] + 0.55 * (e[2] - top[2]), s, 0.42 * out, 0.4, 0.4);
                    cloud(g[0], g[1] + 0.4, g[2], 0.85 * puff, 0.9 * tall);
                }
            }
            double[] e = arm(top[0], stem - 1, top[2], turn, 0.24 * (high - stem), 1.8, 0);
            bore = by(4, 8, 12, 14);
            for (int h = stem; h < high - 2; h++) log((int) Math.round(e[0]), h, (int) Math.round(e[2]), 0);
            if (!deadTop()) cloud(e[0], high - 0.8 * tall, e[2], 1.25 * puff, 1.1 * tall);
            return thick;
        }

        /** Slender, high and airy; the twigs hang a little. */
        private void birch() {
            int high = by(4, 8, 12, 15) + r.nextInt(by(3, 3, 4, 5)), clear = by(2, 3, 5, 7) + r.nextInt(by(1, 2, 2, 2));
            double wide = by(1.3, 2.0, 2.6, 3.1);
            double[] top = trunk(high - 1, 1, frame == 0 ? 0 : by(0.3, 0.9, 1.6, 2.2));
            crownOval(top, clear, high, wide, false);
            if (frame == 2 && age > YOUNG) {
                // (Two from one root.)
                double way = 2 * Math.PI * r.nextDouble();
                int h2 = (int) (high * between(0.65, 0.85));
                double[] e = {Math.cos(way) * 1.6, 0, Math.sin(way) * 1.6};
                int x = (int) Math.round(e[0]), z = (int) Math.round(e[2]);
                if (x == 0 && z == 0) x = 1;
                int px = x, pz = z;
                for (int h = -1; h < h2 - 1; h++) {
                    bore = stem(h / (double) h2);
                    log(px, h, pz, 0);
                    // (Outwards one block at a time, each piece on the one before it.)
                    if (h > 0.55 * h2 && px != 2 * x) log(px += Integer.signum(x), h, pz, 0);
                    else if (h > 0.55 * h2 && pz != 2 * z) log(px, h, pz += Integer.signum(z), 0);
                }
                crownOval(new double[] {2 * x, 0, 2 * z}, Math.min(h2 - 3, clear), h2, 0.8 * wide, true);
            }
        }

        private void crownOval(double[] top, int clear, int high, double wide, boolean second) {
            double phase = r.nextDouble() * 6;
            for (int h = clear; h <= high; h++) {
                double t = (h - clear + 0.5) / (high - clear + 1), round = Math.sin(Math.PI * Math.pow(t, 0.8));
                double rr = wide * Math.pow(Math.max(0, round), 0.6) * (1 + 0.16 * Math.sin(1.9 * h + phase));
                if (deadTop() && t > 0.8) rr = 0.6 * rr;
                double cx = second ? top[0] : stemX[Math.min(h, high - 2)], cz = second ? top[2] : stemZ[Math.min(h, high - 2)];
                ring((int) Math.round(cx), h, (int) Math.round(cz), rr, h < high - 1 ? 1 : 0, 0.22);
                if (age > YOUNG && h > clear && t < 0.6) for (int k = 0; k < 3; k++) {
                    double a = 2 * Math.PI * r.nextDouble();
                    int x = (int) Math.round(cx + rr * Math.cos(a)), z = (int) Math.round(cz + rr * Math.sin(a));
                    leaf(x, h, z);
                    leaf(x, h - 1, z);
                }
            }
        }

        /** A flat ring of leaves around a stem; so many of those at its rim are missing. */
        private void ring(int x, int y, int z, double wide, double least, double torn) {
            int n = (int) Math.ceil(wide) + 1;
            for (int i = -n; i <= n; i++) for (int j = -n; j <= n; j++) {
                double d = Math.sqrt(i * i + j * j), way = Math.atan2(j, i), rr = wide;
                if (crown == 1 && kind != Kind.ACACIA) rr *= 1 - (kind == Kind.SPRUCE ? 0.22 : 0.4) * Math.max(0, Math.cos(way - bareSide));
                if (d <= Math.max(rr, least) && (d < rr - 1 || d <= least || r.nextDouble() >= torn)) leaf(x + i, y, z + j);
            }
        }

        /** A cone down to the ground when young, with ragged rings of branches; old ones are clear below. */
        private int spruce() {
            int high = by(4, 9, 16, 23) + r.nextInt(by(2, 4, 6, 7)), clear = by(1, 1, 2, 3) + r.nextInt(by(1, 1, 4, 6)), thick = age == OLD ? 2 : 1;
            double wide = by(1.9, 4.0, 5.4, 5.8) * (crown == 0 ? 0.86 : 1);
            int stem = frame == 2 && age == OLD ? high - 4 : high - 1;
            for (int h = -2; h < stem; h++) {
                int t = thick > 1 && h < 0.72 * high ? 2 : 1;
                bore = t > 1 ? 16 : stem(h / (double) high);
                for (int k = 0; k < t * t; k++) log(k % t, h, k / t, 0);
            }
            double phase = r.nextDouble();
            int step = by(2, 2, 3, 3);
            for (int h = clear; h <= stem + 1; h++) {
                double left = (high + 1 - h) / (double) (high + 1 - clear), tier = ((h + phase * step) % step) / step;
                boolean missing = crown == 3 && age > YOUNG && r.nextInt(5) == 0;
                double rr = wide * Math.pow(left, 0.72) * (1 - 0.36 * tier) * between(0.92, 1.08) * (missing ? 0.45 : 1);
                // (The lowest boughs are short: all of full length they made one flat ceiling over the wood.)
                if (age > HALF && h < clear + 3) rr *= 0.45 + 0.2 * (h - clear);
                boolean broad = thick > 1 && h <= 0.72 * high + 1;
                ring(0, h, 0, rr, h < stem ? 1 : 0, rr < 1.6 ? 0 : 0.2);
                // (Around a trunk two blocks wide both sides need their leaves.)
                if (broad) for (int k = 1; k < 4; k++) ring(k & 1, h, k >> 1, rr, 1, 0.2);
                if (tier < 0.4 && rr > 2) for (int k = 0; k < 5; k++) {
                    double a = 2 * Math.PI * r.nextDouble();
                    leaf((int) Math.round((rr - 0.3) * Math.cos(a)), h - 1, (int) Math.round((rr - 0.3) * Math.sin(a)));
                }
            }
            if (frame == 1 && age >= GROWN) {
                // (A second top beside the first.)
                int from = (int) (0.7 * high), way = r.nextInt(4), x = way == 0 ? 1 : way == 1 ? -1 : 0, z = way == 2 ? 1 : way == 3 ? -1 : 0;
                bore = 6;
                for (int h = from; h < high - 3; h++) {
                    log(2 * x, h, 2 * z, h == from ? x != 0 ? 1 : 2 : 0);
                    ring(2 * x, h, 2 * z, 1.5 * (high - 2 - h) / (high - 2.0 - from), 1, 0);
                }
                log(x, from, z, x != 0 ? 1 : 2);
                leaf(2 * x, high - 3, 2 * z);
                leaf(2 * x, high - 2, 2 * z);
            }
            return thick;
        }

        /** A long bare trunk and a few flat clouds at the top. */
        private void pine() {
            int high = by(4, 9, 15, 19) + r.nextInt(by(3, 4, 5, 6)), clear = (int) Math.round(high * by(0.25, 0.4, 0.58, 0.68));
            double wide = by(1.4, 2.4, 3.3, 4.6);
            double[] top = trunk(high - 1, 1, frame == 0 ? 0 : by(0.3, 0.8, 1.5, 2.2));
            if (age <= HALF) {
                crownOval(top, clear, high, wide, false);
                return;
            }
            int arms = by(0, 0, 5, 7);
            double turn = 2 * Math.PI * r.nextDouble();
            for (int a = 0; a < arms; a++) {
                double t = a / (double) (arms - 1), way = turn + 2.4 * a, from = MathUtil.lerp(t, clear, high - 2), f = full(way, 0.8 * t);
                if (f < 0.2) continue;
                double[] e = arm(stemX[(int) Math.round(from)], from, stemZ[(int) Math.round(from)], way, (wide - 1.2) * f * (1 - 0.45 * t), 0.35, 0.1);
                cloud(e[0], e[1] + 0.3, e[2], between(1.8, 2.5), 1.2);
            }
            stubs(0.35 * high, clear - 1, by(0, 0, 2, 4));
            if (!deadTop()) cloud(top[0], high - 0.5, top[2], 0.5 * wide + 0.5, 1.2);
        }

        /** Bent by the wind: the trunk leans one way and the flat tufts hang on that side. */
        private void crookedPine() {
            int high = by(2, 4, 6, 8) + r.nextInt(by(2, 2, 3, 4));
            double way = 2 * Math.PI * r.nextDouble(), lean = by(0.6, 1.4, 2.6, 4) * (frame == 0 ? 0.5 : frame == 3 ? 1.4 : 1);
            int lx = 0, lz = 0;
            for (int h = -2; h < high; h++) {
                // (Upright at the foot: a log lay there beside it.)
                double t = Math.max(0, h - Math.max(2, 0.4 * high)) / (double) high, off = lean * t + (frame == 2 ? 0.8 * Math.sin(5 * t) : 0);
                int x = (int) Math.round(off * Math.cos(way)), z = (int) Math.round(off * Math.sin(way));
                bore = stem(h / (double) high);
                if (x != lx || z != lz) log(x, h - 1, z, Math.abs(x - lx) > 0 ? 1 : 2);
                if (x != lx && z != lz) log(x, h - 1, lz, 1);
                log(x, h, z, 0);
                lx = x;
                lz = z;
                if (age >= HALF && h > 2 && h > 0.35 * high && h < high - 2 && r.nextInt(3) == 0) {
                    double[] e = arm(x, h, z, way + between(-1.1, 1.1), by(1, 1, 2, 3), 0.2, 0);
                    cloud(e[0], e[1] + 0.2, e[2], by(1, 1.5, 1.8, 2.1), 1.05);
                }
            }
            cloud(lx, high - 0.6, lz, by(1.2, 1.9, 2.5, 3.0), 0.8);
            if (age >= GROWN) cloud(lx + 1.6 * Math.cos(way), high + 0.4, lz + 1.6 * Math.sin(way), by(0, 0, 1.6, 2.1), 0.7);
        }

        /** A short thick trunk, a round crown, and twigs that hang from its rim almost to the ground. */
        private int willow() {
            int high = by(3, 6, 8, 10) + r.nextInt(by(2, 2, 3, 4)), thick = age >= GROWN ? 2 : 1, stem = Math.max(2, high - by(1, 2, 3, 4));
            double wide = by(1.5, 2.9, 4.6, 6.2);
            double[] top = trunk(stem, thick, frame == 0 ? 0 : by(0.3, 0.8, 1.2, 1.5));
            int arms = by(0, 4, 6, 7);
            double turn = 2 * Math.PI * r.nextDouble(), puff = by(1.5, 1.8, 2.4, 2.8);
            for (int a = 0; a < arms; a++) {
                double way = turn + 2.4 * a, f = full(way, 0.5);
                if (f < 0.2) continue;
                double[] e = arm(top[0], stem - 1 - (a & 1), top[2], way, (wide - 0.8 * puff) * f, 0.55, 0);
                cloud(e[0], e[1] + 0.5, e[2], puff, 0.7 * puff);
            }
            cloud(top[0], stem + (age == YOUNG ? -0.2 : 0.8), top[2], age == YOUNG ? wide : 1.2 * puff, age == YOUNG ? 1.4 : puff);
            // (The curtain: where the crown ends, twigs of different lengths, in groups with gaps.)
            {
                double phase = 6 * r.nextDouble();
                for (int k : new java.util.TreeSet<>(leaves.keySet())) {
                    int x = (k >> 16) - 64, y = (k >> 8 & 255) - 64, z = (k & 255) - 64;
                    if (leaves.containsKey(key(x, y - 1, z)) || Math.hypot(x - top[0], z - top[2]) < 0.62 * wide) continue;
                    double a = Math.atan2(z, x), thickness = 0.5 + 0.5 * Math.sin(5 * a + phase);
                    if (r.nextDouble() > 0.3 + 0.6 * thickness) continue;
                    int down = 1 + r.nextInt(by(1, 3, 4, 5));
                    // (Most end over a head: one walks below them. A few reach the ground.)
                    int least = r.nextInt(6) == 0 ? 0 : by(0, 1, 2, 3);
                    for (int h = 1; h <= down && y - h > least; h++) leaf(x, y - h, z);
                }
            }
            return thick;
        }

        /** One to three flat umbrellas on bent stems. */
        private void acacia() {
            int high = by(3, 5, 7, 9) + r.nextInt(by(2, 2, 3, 4));
            double wide = by(1.5, 2.8, 4.4, 5.4), turn = 2 * Math.PI * r.nextDouble();
            int stems = age == YOUNG ? 1 : 1 + (frame + 1) / 2, fork = age == YOUNG ? high - 1 : (int) (high * between(0.35, 0.55));
            trunk(fork + 1, 1, 0);
            for (int s = 0; s < stems; s++) {
                double way = turn + 2 * Math.PI * s / stems + between(-0.3, 0.3), up = high - 1.5 * s, out = by(0.4, 1.4, 2.6, 3.8) * (stems == 1 ? 0.6 : 1) * between(0.8, 1.1);
                // (A young one has its roof right over the stem: one block aside it hung in the air.)
                double[] e = age == YOUNG ? new double[] {0, fork, 0} : arm(0, fork, 0, way, Math.max(1, out), Math.max(0.4, (up - fork - 1) / Math.max(1, Math.round(out))), 0);
                double w = wide * (stems == 1 ? 1 : 0.78) * (s == 0 ? 1 : 0.85) * (crown == 1 ? 0.88 : 1);
                umbrella(e, w);
            }
        }

        private void umbrella(double[] e, double w) {
            int x = (int) Math.round(e[0]), y = (int) Math.round(e[1]), z = (int) Math.round(e[2]);
            ring(x, y, z, w, 1, crown == 2 ? 0.5 : 0.25);
            ring(x, y + 1, z, 0.62 * w, 1, 0.25);
            if (crown == 3 && age >= GROWN) ring(x, y - 2, z, 0.5 * w, 1, 0.4);
            // (Twigs under the roof, so that its rim holds.)
            if (w > 3) for (int k = 0; k < 4; k++) arm(x, y, z, Math.PI / 2 * k + 0.4, w - 3, 0, 0);
        }

        /** A very high bare trunk under an umbrella of several clouds. */
        private int jungle() {
            int high = by(5, 10, 18, 27) + r.nextInt(by(2, 4, 6, 8)), thick = age == OLD ? 2 : 1, clear = (int) Math.round(high * by(0.45, 0.55, 0.66, 0.7));
            double wide = by(1.7, 2.7, 4.8, 7), puff = by(1.6, 1.8, 2.4, 3);
            double[] top = trunk(high - 2, thick, frame == 0 ? 0 : by(0.3, 0.8, 1.4, 2));
            int arms = by(0, 3, 5, 8);
            double turn = 2 * Math.PI * r.nextDouble();
            for (int a = 0; a < arms; a++) {
                double t = a / (double) (arms - 1), way = turn + 2.4 * a, from = MathUtil.lerp(t, clear, high - 3), f = full(way, 0.8 * t);
                if (f < 0.2) continue;
                double[] e = arm(stemX[(int) Math.round(from)], from, stemZ[(int) Math.round(from)], way, (wide - 0.7 * puff) * f * (1 - 0.25 * t), 0.45, 0.1);
                cloud(e[0], e[1] + 0.4, e[2], puff * between(0.85, 1.1), 0.55 * puff);
            }
            cloud(top[0], high - 2, top[2], age == YOUNG ? wide : 1.15 * puff, 0.6 * puff + 0.3);
            return thick;
        }

        /** Low and spreading: the stem forks near the ground, the clouds of flowers hang a little at their rims. */
        private void cherry() {
            int high = by(3, 5, 7, 9) + r.nextInt(by(2, 2, 3, 3)), fork = by(high - 2, 2, 2, 3);
            double wide = by(1.8, 3.2, 5.2, 6.8), puff = by(1.7, 2.0, 2.7, 3.2), turn = 2 * Math.PI * r.nextDouble();
            trunk(fork + 1, 1, 0);
            int stems = age == YOUNG ? 1 : 2 + (frame & 1) + (age == OLD ? 1 : 0);
            for (int s = 0; s < stems; s++) {
                double way = turn + 2 * Math.PI * s / stems + between(-0.35, 0.35), f = Math.max(0.5, full(way, 0.5)), out = age == YOUNG ? 1 : (wide - 0.8 * puff) * f;
                double[] e = age == YOUNG ? new double[] {0, fork, 0} : arm(0, fork, 0, way, out, Math.max(0.35, (high - fork - 2) / Math.max(1, out)), 0);
                cloud(e[0], e[1] + 0.5, e[2], puff, 0.6 * puff);
                for (int k = 0; k < by(0, 3, 6, 8); k++) {
                    double a = 2 * Math.PI * r.nextDouble();
                    int x = (int) Math.round(e[0] + 0.85 * puff * Math.cos(a)), z = (int) Math.round(e[2] + 0.85 * puff * Math.sin(a)), y = (int) Math.round(e[1]);
                    for (int h = 0; h <= 1 + r.nextInt(2); h++) leaf(x, y - h, z);
                }
            }
            if (age == YOUNG) cloud(0, high, 0, 1.3, 0.8);
            else cloud(0, high - 0.5, 0, 0.9 * puff, 0.55 * puff);
            bore = by(4, 8, 10, 14);
            for (int h = fork; h < high - 1 && age > YOUNG; h++) log(0, h, 0, 0);
        }

        /** Bare for years: broken arms, a broken top. */
        private void dead() {
            int high = by(3, 5, 7, 10) + r.nextInt(by(2, 2, 4, 5));
            double[] top = trunk(high, 1, frame == 0 ? 0 : by(0.6, 1, 1.4, 2));
            int arms = by(1, 2, 3, 5) + (crown & 1);
            double turn = 2 * Math.PI * r.nextDouble();
            for (int a = 0; a < arms; a++) {
                double from = MathUtil.lerp((a + 0.5) / arms, 0.4, 0.95) * (high - 1);
                arm(stemX[(int) Math.round(from)], from, stemZ[(int) Math.round(from)], turn + 2.4 * a, by(1, 1.4, 2, 2.8) * between(0.7, 1.1), 0.25, 0.6);
            }
            bore = 10;
            if (age == OLD) for (int k = 0; k < 3; k++) for (int h = -2; h <= 0; h++) log(k == 0 ? 1 : k == 1 ? -1 : 0, h, k == 2 ? 1 : 0, 0);
        }

        /** Leaves close to the ground, the wood hidden in them. */
        private void bush() {
            log(0, 0, 0, 0);
            int lumps = by(1, 2, 2, 3) + (frame >> 1);
            double way = 2 * Math.PI * r.nextDouble();
            for (int k = 0; k < lumps; k++) {
                int x = k == 0 ? 0 : (int) Math.round(1.4 * Math.cos(way + 2.1 * k)), z = k == 0 ? 0 : (int) Math.round(1.4 * Math.sin(way + 2.1 * k)), high = k == 0 ? by(1, 2, 2, 3) : 1 + r.nextInt(by(1, 1, 2, 2));
                double wide = k == 0 ? by(1, 1.3, 1.6, 1.9) : between(0.9, 1.4);
                for (int h = 0; h < high; h++) ring(x, h, z, wide * (h == 0 ? 1 : 1 - 0.32 * h), 0, 0.25);
            }
            // (Its wood is hidden from every side.)
            leaf(0, 1, 0);
            for (int s = -1; s <= 1; s += 2) {
                leaf(s, 0, 0);
                leaf(0, 0, s);
            }
        }

        // ---- the finished shape ----

        /** The end of every arm is hidden in leaves, and so is the top of the trunk: no cut wood is seen from above. */
        private void cover() {
            int low = 99;
            for (int k : leaves.keySet()) low = Math.min(low, (k >> 8 & 255) - 64);
            if (kind == Kind.WILLOW) low = by(2, 3, 4, 5);
            for (int k : new java.util.TreeSet<>(wood.keySet())) {
                int x = (k >> 16) - 64, y = (k >> 8 & 255) - 64, z = (k & 255) - 64;
                if (y < Math.max(2, low) || wood.containsKey(key(x, y + 1, z)) || deadTop() && y > 0.8 * highest()) continue;
                int beside = 0;
                for (int s = 0; s < 4; s++) if (wood.containsKey(key(x + (s == 0 ? 1 : s == 1 ? -1 : 0), y, z + (s == 2 ? 1 : s == 3 ? -1 : 0)))) beside++;
                boolean end = beside < 2;
                // (An arm near the trunk stays bare below: only its upper side is covered.)
                if (kind == Kind.OLD_OAK && y < 4) continue;
                leaf(x, y + 1, z);
                if (!end) continue;
                for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) {
                    if (Math.abs(i) + Math.abs(j) < 2 || r.nextInt(3) > 0) leaf(x + i, y + 1, z + j);
                    if (Math.abs(i) + Math.abs(j) == 1) leaf(x + i, y, z + j);
                }
                if (kind != Kind.ACACIA) leaf(x, y + 2, z);
            }
        }

        private int highest() {
            int most = 0;
            for (int k : wood.keySet()) most = Math.max(most, (k >> 8 & 255) - 64);
            return most;
        }

        /** Leaves get their distance to the wood as the game counts it; those too far away are left out. */
        private Shape done(int thick) {
            if (kind != Kind.DEAD && kind != Kind.BUSH) cover();
            ArrayDeque<Integer> next = new ArrayDeque<>();
            Map<Integer, Integer> far = new HashMap<>();
            int[] step = {1, -1, 1 << 8, -(1 << 8), 1 << 16, -(1 << 16)};
            // (First the wood that hangs together with the foot, side by side; a loose piece is left out.)
            for (int k : new java.util.TreeSet<>(wood.keySet())) if ((k >> 8 & 255) <= 64) {
                far.put(k, 0);
                next.add(k);
            }
            while (!next.isEmpty()) {
                int k = next.poll();
                for (int s : step) if (wood.containsKey(k + s) && far.putIfAbsent(k + s, 0) == null) next.add(k + s);
            }
            wood.keySet().retainAll(far.keySet());
            next.addAll(new java.util.TreeSet<>(wood.keySet()));
            while (!next.isEmpty()) {
                int k = next.poll(), d = far.get(k) + 1;
                if (d <= LEAF_REACH) for (int s : step) if (leaves.containsKey(k + s) && !far.containsKey(k + s)) {
                    far.put(k + s, d);
                    next.add(k + s);
                }
            }
            byte[] l = new byte[4 * wood.size()], f = new byte[4 * (far.size() - wood.size())];
            int a = 0, b = 0;
            for (int k : new java.util.TreeSet<>(far.keySet())) {
                boolean log = wood.containsKey(k);
                byte[] to = log ? l : f;
                int at = log ? a : b;
                to[at] = (byte) ((k >> 16) - 64);
                to[at + 1] = (byte) ((k >> 8 & 255) - 64);
                to[at + 2] = (byte) ((k & 255) - 64);
                int as = (log ? wood : far).get(k);
                if (log) {
                    // (Bark over an end, and as thin as before: made whole again, it sat on its thin stem as a cube.)
                    int way = as & 3, on = way == 1 ? 1 << 16 : way == 2 ? 1 : 1 << 8;
                    // (Also where it goes on thinner: the rings would show around it.)
                    if (wood.getOrDefault(k + on, 99) >> 2 > as >> 2 || way > 0 && wood.getOrDefault(k - on, 99) >> 2 > as >> 2) as |= 3;
                }
                to[at + 3] = (byte) as;
                if (log) a += 4;
                else b += 4;
            }
            return new Shape(l, f, thick);
        }
    }
}
