package dev.tellus.engine;

/**
 * Clears the crumbs a chunk is strewn with where the ground is almost level: scraps of a few blocks that stand one
 * block over the land all around them, and pits as small. They come about wherever the height just touches the next
 * whole block. On the beds of rivers and lakes, too, where they showed through the water as dark squares.
 *
 * <p>And single pillars of rock three blocks high and more, and gaps in the bank of a river.
 *
 * <p>Only what lies in the chunk as a whole goes: then it does not matter which chunk is made first.
 */
public final class Crumbs {
    private Crumbs() {}

    /** Up to so many blocks are a crumb. */
    private static final int MOST = 14;
    private static final ThreadLocal<int[]> SCRAP = ThreadLocal.withInitial(() -> new int[MOST + 1]);

    /**
     * Clears the 16 x 16 columns whose first is {@code at}, in a grid of heights, water tops and kinds
     * (see {@link Surface#decide}) that holds at least one more column on every side.
     */
    public static void clear(double[] h, int[] water, byte[] kind, int at, int stride) {
        int[] scrap = SCRAP.get();
        // A gap in the bank is closed: in a bend right by a fall the water found a way out through a single block.
        for (int j = 0; j < 16; j++) {
            for (int k = at + j * stride, end = k + 16; k < end; k++) {
                double own = Math.floor(h[k]), over = own;
                if (water[k] > own || own < EngineSettings.SEA_LEVEL - 1) continue;
                for (int q = 0; q < 4; q++) {
                    int m = k + (q == 0 ? 1 : q == 1 ? -1 : q == 2 ? stride : -stride);
                    if (water[m] > Math.floor(h[m])) over = Math.max(over, water[m]);
                }
                if (over > own) h[k] = over + 0.01;
            }
        }
        // A post of water that stands out of a fall comes down to the pool around it.
        for (int j = 0; j < 16; j++) {
            for (int k = at + j * stride, end = k + 16; k < end; k++) {
                if (water[k] <= Math.floor(h[k])) continue;
                int low = 0, pool = Integer.MIN_VALUE;
                for (int q = 0; q < 4; q++) {
                    int m = k + (q == 0 ? 1 : q == 1 ? -1 : q == 2 ? stride : -stride);
                    if (water[m] <= Math.floor(h[m]) || water[m] > water[k] - 2) continue;
                    low++;
                    pool = Math.max(pool, water[m]);
                }
                if (low < 3) continue;
                water[k] = pool;
                h[k] = Math.min(h[k], pool - 1.01);
            }
        }
        // A lone pillar in a cliff is cut down to the rock beside it.
        for (int j = 0; j < 16; j++) {
            for (int k = at + j * stride, end = k + 16; k < end; k++) {
                double own = Math.floor(h[k]), beside = Double.NEGATIVE_INFINITY, pool = Double.NEGATIVE_INFINITY;
                if (water[k] > own) continue;
                for (int q = 0; q < 4; q++) {
                    int m = k + (q == 0 ? 1 : q == 1 ? -1 : q == 2 ? stride : -stride);
                    if (water[m] > Math.floor(h[m])) pool = Math.max(pool, water[m]);
                    else beside = Math.max(beside, Math.floor(h[m]));
                }
                if (own - Math.max(beside, pool) < 3) continue;
                h[k] = Math.max(beside, pool) + 0.99;
                if (pool <= beside) continue;
                water[k] = (int) pool; // (it stood in the pool)
                h[k] = pool - 1.01;
            }
        }
        for (int j = 0; j < 16; j++) {
            for (int k = at + j * stride, end = k + 16; k < end; k++) {
                int own = (int) Math.floor(h[k]);
                boolean up = false, down = false;
                for (int q = 0; q < 4; q++) {
                    int over = (int) Math.floor(h[k + (q == 0 ? 1 : q == 1 ? -1 : q == 2 ? stride : -stride)]) - own;
                    up |= over == -1;
                    down |= over == 1;
                }
                if (up == down || kind[k] == Surface.ROCKS) continue;
                int n = scrap(h, water, kind, at, stride, k, own, up ? 1 : -1, scrap);
                for (int i = 0; i < n; i++) h[scrap[i]] = up ? own - 0.01 : own + 1.01;
            }
        }
    }

    /**
     * The blocks of the scrap that column k belongs to, all at height {@code own} and with everything around them one
     * block lower (way 1) or higher (way -1); 0 when there is no such scrap.
     */
    private static int scrap(double[] h, int[] water, byte[] kind, int at, int stride, int k, int own, int way, int[] out) {
        boolean wet = water[k] > own;
        int n = 1;
        out[0] = k;
        for (int i = 0; i < n; i++) {
            for (int q = 0; q < 4; q++) {
                int m = out[i] + (q == 0 ? 1 : q == 1 ? -1 : q == 2 ? stride : -stride), top = (int) Math.floor(h[m]);
                boolean seen = false;
                for (int s = 0; s < n && !seen; s++) seen = out[s] == m;
                if (seen) continue;
                boolean under = water[m] > top;
                // (Dry ground beside water keeps its height, or the water would run out over it.)
                if (wet ? !under || water[m] != water[k] : under && water[m] >= own) return 0;
                if (!wet && under) top = water[m];
                if (top == own - way) continue;
                int col = (m - at) % stride, row = (m - at) / stride;
                if (top != own || m < at || col >= 16 || row >= 16 || n == MOST || kind[m] == Surface.ROCKS) return 0;
                out[n++] = m;
            }
        }
        return n;
    }
}
