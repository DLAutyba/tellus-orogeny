package dev.tellus.engine;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The lines on which a noise is zero, and the true distance to them in blocks. Crests of ranges and
 * the axes of great valleys are such lines. Dividing the noise by its slope would only guess the
 * distance: the guess leaps where the noise levels out, and the side of a mountain becomes a wall.
 *
 * <p>The lines are found block by block (1024 x 1024) and kept, because the surroundings of
 * neighbouring places overlap widely.
 */
final class Lines {
    /** Distances are known up to here; further away they all are this. */
    static final double REACH = 1280;
    /** The lines wind slowly, a coarse grid is enough to follow them. */
    private static final int STEP = 128, CELLS = 8, SIZE = STEP * CELLS;
    /** No piece of a line is longer than the diagonal of a cell. */
    private static final double LONGEST = 182;
    /** Blocks kept: any 64 x 64 side by side. */
    private static final int WINDOW = 6, SLOTS = 1 << 2 * WINDOW;

    interface Field {
        double at(double x, double z);
    }

    /** Pieces of the lines in one block: x, z, then the way to the other end. */
    private record Block(int i, int j, double[] pieces) {}

    private final Field field;
    private final AtomicReferenceArray<Block> blocks = new AtomicReferenceArray<>(SLOTS);

    /** Held while a block is made, one for several slots. (Nothing else is ever asked for meanwhile.) */
    private final ReentrantLock[] making = new ReentrantLock[64];

    Lines(Field field) {
        this.field = field;
        for (int i = 0; i < making.length; i++) making[i] = new ReentrantLock();
    }

    void release() {
        for (int i = 0; i < SLOTS; i++) blocks.set(i, null);
    }

    /** For asking about many places in a square with this corner and size, by one thread. */
    Near near(double x0, double z0, double size) {
        return new Near(x0, z0, size);
    }

    /** (Does not know whose it is: threads keep it, and with it they would keep a closed world in memory.) */
    static final class Near {
        private final double x0, z0, size;
        /** Null until somebody asks. */
        private double[] pieces;
        /** For each block: where its pieces end, and its corner. Blocks without lines are left out. */
        private int[] end;
        private double[] corner;
        private int count, known;
        private double lastX, lastZ, last;

        private Near(double x0, double z0, double size) {
            this.x0 = x0;
            this.z0 = z0;
            this.size = size;
        }

        /** Distance from (x, z) to the nearest line, at most {@link #REACH}. {@code of}: the lines this was made by. */
        double distance(Lines of, double x, double z) {
            if (pieces == null) gather(of, x, z);
            // From one place to the next the distance cannot grow by more than the step between
            // them, so most of the lines need no look.
            double mx = x - lastX, mz = z - lastZ, most = Math.min(REACH, last + Math.sqrt(mx * mx + mz * mz) + 0.01);
            double best = most * most, far = most + LONGEST;
            boolean found = false;
            double[] p = pieces;
            for (int b = 0, q = 0; b < known; b++) {
                double bx = x - corner[2 * b], bz = z - corner[2 * b + 1], reach = far - LONGEST;
                if (bx < -reach || bz < -reach || bx > SIZE + reach || bz > SIZE + reach) {
                    q = end[b];
                    continue;
                }
                for (; q < end[b]; q += 4) {
                    double px = x - p[q];
                    if (px > far || px < -far) continue;
                    double pz = z - p[q + 1];
                    if (pz > far || pz < -far) continue;
                    double dx = p[q + 2], dz = p[q + 3], len2 = dx * dx + dz * dz;
                    double t = len2 <= 0 ? 0 : MathUtil.clamp((px * dx + pz * dz) / len2, 0, 1);
                    px -= t * dx;
                    pz -= t * dz;
                    double d2 = px * px + pz * pz;
                    if (d2 < best) {
                        best = d2;
                        far = Math.sqrt(d2) + LONGEST;
                        found = true;
                    }
                }
            }
            lastX = x;
            lastZ = z;
            return last = found ? Math.sqrt(best) : REACH;
        }

        private void gather(Lines of, double x, double z) {
            pieces = new double[256];
            lastX = x;
            lastZ = z;
            last = REACH;
            int i0 = (int) Math.floor((x0 - REACH) / SIZE), i1 = (int) Math.floor((x0 + size + REACH) / SIZE);
            int j0 = (int) Math.floor((z0 - REACH) / SIZE), j1 = (int) Math.floor((z0 + size + REACH) / SIZE);
            end = new int[(i1 - i0 + 1) * (j1 - j0 + 1)];
            corner = new double[2 * end.length];
            // Several threads begin here together for the same country: each takes the blocks that nobody else is at, and
            // only at the end waits for the others.
            Block[] found = new Block[end.length];
            for (int pass = 0; pass < 2; pass++) {
                for (int q = 0; q < found.length; q++) if (found[q] == null) found[q] = of.block(i0 + q / (j1 - j0 + 1), j0 + q % (j1 - j0 + 1), pass > 0);
            }
            for (int i = i0, at = 0; i <= i1; i++) {
                for (int j = j0; j <= j1; j++) {
                    double[] more = found[at++].pieces;
                    if (more.length == 0) continue;
                    if (count + more.length > pieces.length) pieces = Arrays.copyOf(pieces, 2 * (count + more.length));
                    System.arraycopy(more, 0, pieces, count, more.length);
                    count += more.length;
                    corner[2 * known] = i * (double) SIZE;
                    corner[2 * known + 1] = j * (double) SIZE;
                    end[known++] = count;
                }
            }
        }
    }

    /** A block, made if nobody has yet. While another thread is at it: null, or with {@code wait} what that one makes. */
    private Block block(int bi, int bj, boolean wait) {
        int mask = (1 << WINDOW) - 1, slot = (bi & mask) << WINDOW | bj & mask;
        Block known = blocks.get(slot);
        if (known != null && known.i == bi && known.j == bj) return known;
        ReentrantLock lock = making[(bi & 7) << 3 | bj & 7];
        if (wait) lock.lock();
        else if (!lock.tryLock()) return null;
        try {
            known = blocks.get(slot);
            if (known != null && known.i == bi && known.j == bj) return known;
            Block block = make(bi, bj);
            blocks.set(slot, block);
            return block;
        } finally {
            lock.unlock();
        }
    }

    /** Walks over the grid; in every cell where the noise changes its sign lies a piece of a line. */
    private Block make(int bi, int bj) {
        int i0 = bi * CELLS, j0 = bj * CELLS, count = 0;
        double[] now = new double[CELLS + 1], next = new double[CELLS + 1], cut = new double[8], pieces = new double[64];
        row(i0, j0, now);
        for (int i = i0; i < i0 + CELLS; i++) {
            row(i + 1, j0, next);
            for (int j = 0; j < CELLS; j++) {
                double a = now[j], b = next[j], c = next[j + 1], d = now[j + 1];
                int n = 0;
                if (a < 0 != b < 0) n = put(cut, n, i + a / (a - b), j0 + j);
                if (b < 0 != c < 0) n = put(cut, n, i + 1, j0 + j + b / (b - c));
                if (c < 0 != d < 0) n = put(cut, n, i + d / (d - c), j0 + j + 1);
                if (d < 0 != a < 0) n = put(cut, n, i, j0 + j + a / (a - d));
                for (int q = 0; q + 3 < n; q += 4) {
                    if (count + 4 > pieces.length) pieces = Arrays.copyOf(pieces, 2 * pieces.length);
                    pieces[count++] = cut[q] * STEP;
                    pieces[count++] = cut[q + 1] * STEP;
                    pieces[count++] = (cut[q + 2] - cut[q]) * STEP;
                    pieces[count++] = (cut[q + 3] - cut[q + 1]) * STEP;
                }
            }
            double[] swap = now;
            now = next;
            next = swap;
        }
        return new Block(bi, bj, Arrays.copyOf(pieces, count));
    }

    private void row(int i, int j0, double[] out) {
        for (int j = 0; j <= CELLS; j++) out[j] = field.at(i * (double) STEP, (j0 + j) * (double) STEP);
    }

    private static int put(double[] cut, int n, double i, double j) {
        cut[n] = i;
        cut[n + 1] = j;
        return n + 2;
    }
}
