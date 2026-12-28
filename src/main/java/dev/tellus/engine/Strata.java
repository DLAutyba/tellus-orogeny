package dev.tellus.engine;

/**
 * Layers of rock. They run through the mountains as bodies, tilted and folded, thick and thin, hard
 * and soft. On a bare wall the hard ones stand out as ledges where snow and grass can lie; the soft
 * ones have crumbled away under them. The colours of the rock ({@link Surface#rock}) are the same layers.
 */
public final class Strata {
    /** After so many blocks the layers repeat (more than the world is high). */
    private static final int PERIOD = 2048;
    /** Which layer it is, at every block across the layers. */
    private static final short[] LAYER = new short[PERIOD];
    /** How hard that layer is, 0..1. */
    private static final float[] HARD = new float[PERIOD];
    /** How deep inside its layer that is: near 0 at its upper and lower face, 1 in the middle. */
    private static final float[] INSIDE = new float[PERIOD];
    /** How far the rock stands out of a wall there, -1 for the softest to 1 for the hardest; even between layers. */
    private static final float[] OUT = new float[PERIOD];

    static {
        int layer = 0;
        for (int y = 0; y < PERIOD; layer++) {
            long own = Hash.cell(0x57A7AL, layer, 0);
            double u = Hash.unit(own);
            int thick = 3 + (int) (13 * u * u);
            if (PERIOD - y - thick < 3) thick = PERIOD - y;
            // Mostly by turns, or there would be neither walls nor ledges for a long way.
            double hard = 0.5 * Hash.unit(Hash.mix(own)) + ((layer & 1) == 0 ? 0.5 : 0);
            for (int k = 0; k < thick; k++, y++) {
                LAYER[y] = (short) layer;
                HARD[y] = (float) hard;
                INSIDE[y] = (float) (1 - Math.abs(2 * (k + 0.5) / thick - 1));
            }
        }
        for (int y = 0; y < PERIOD; y++) {
            double sum = 0;
            for (int k = -1; k <= 1; k++) sum += HARD[Math.floorMod(y + k, PERIOD)];
            // (Few layers stand far out, or a wall is a stack of shelves.)
            double out = 2 * sum / 3 - 1;
            OUT[y] = (float) (out * (0.25 + 0.95 * Math.abs(out)));
        }
    }

    /** How far a wall leans back from the foot of the first layer up to each block: hard rock stands upright, soft rock lies as a slope. */
    private static final double[] BACK = new double[PERIOD + 1];
    /** The block where {@link #BACK} passes every STEP of the way back. (Looked up column by column: a search took a third of all the time in canyons.) */
    private static final double STEP = 0.125;
    private static final short[] AT;

    static {
        // (On top of a hard layer lies a bench, broad on a thick one.)
        for (int y = 0, up = 0; y < PERIOD; y++) {
            boolean hard = HARD[y] > 0.5, last = hard && HARD[(y + 1) % PERIOD] <= 0.5;
            up = hard ? up + 1 : 0;
            BACK[y + 1] = BACK[y] + (last ? 1.2 + 0.25 * up : hard ? 0.14 : 0.85);
        }
        AT = new short[(int) (BACK[PERIOD] / STEP) + 2];
        for (int q = 0, y = 0; q < AT.length; q++) {
            while (y < PERIOD - 1 && BACK[y + 1] <= q * STEP) y++;
            AT[q] = (short) y;
        }
    }

    private Strata() {}

    /** How high the side of a canyon stands so many blocks back from its foot, which lies at the place {@code at} in the layers. */
    static double terraces(double at, double back) {
        if (back <= 0) return 0;
        int from = (int) Math.floor(at), y = Math.floorMod(from, PERIOD);
        double part = at - from, left = back + BACK[y] + part * (BACK[y + 1] - BACK[y]);
        int turns = (int) (left / BACK[PERIOD]);
        left -= turns * BACK[PERIOD];
        int k = AT[(int) (left / STEP)];
        while (k < PERIOD - 1 && BACK[k + 1] <= left) k++;
        return turns * (double) PERIOD + k + (left - BACK[k]) / (BACK[k + 1] - BACK[k]) - y - part;
    }

    /** How much higher the layers lie at (x, z) than elsewhere: add it to a height to get the place in the layers. */
    public static double fold(double x, double z) {
        return 150 * (Surface.blob(0x57A7BL, x / 720, z / 720) - 0.5) + 46 * (Surface.blob(0x57A7CL, x / 230, z / 230) - 0.5)
                + 6 * (Surface.blob(0x57A7DL, x / 47, z / 47) - 0.5);
    }

    static int layer(double at) {
        return LAYER[Math.floorMod((int) Math.floor(at), PERIOD)];
    }

    /** Soft rock 0 to hard rock 1. */
    static double hard(double at) {
        return HARD[Math.floorMod((int) Math.floor(at), PERIOD)];
    }

    /** Near 0 at the faces of a layer, 1 in its middle. */
    static double inside(double at) {
        return INSIDE[Math.floorMod((int) Math.floor(at), PERIOD)];
    }

    /** How far a layer stands out, -1..1. */
    private static double out(double at) {
        int i = (int) Math.floor(at);
        double f = at - i;
        return OUT[Math.floorMod(i, PERIOD)] * (1 - f) + OUT[Math.floorMod(i + 1, PERIOD)] * f;
    }

    /**
     * The top of the rock in a column of a wall: the ground without layers moved up or down by as much
     * as {@code face} blocks, by the layer that is there.
     */
    static double top(double ground, double face, double fold) {
        double y = ground + face, over = ground + face * out(y + fold) - y;
        while (over < 0) {
            double below = ground + face * out(y - 1 + fold) - (y - 1);
            // (A thin piece over a hollow has fallen down: such ones stood in the air on the edges of walls.)
            if (below >= 0 && !thin(y - 1, ground, face, fold)) return y - 1 + below / (below - over);
            y--;
            over = below;
        }
        return y;
    }

    /** Whether there is a hollow less than three blocks below y. */
    private static boolean thin(double y, double ground, double face, double fold) {
        int b = (int) Math.floor(y);
        return y > ground && (hollow(b - 1, ground, face, fold) || hollow(b - 2, ground, face, fold) || hollow(b - 3, ground, face, fold));
    }

    /** Whether a block of a rock face beside a waterfall has broken out: shallow pockets a few blocks wide, so that it is no smooth board. */
    public static boolean pocket(int x, int y, int z) {
        double fx = x / 3.3, fy = y / 2.4, fz = z / 3.3;
        int ix = (int) Math.floor(fx), iy = (int) Math.floor(fy), iz = (int) Math.floor(fz);
        double u = MathUtil.smoothstep(0, 1, fx - ix), v = MathUtil.smoothstep(0, 1, fy - iy), w = MathUtil.smoothstep(0, 1, fz - iz), sum = 0;
        for (int q = 0; q < 8; q++) {
            int a = q & 1, b = q >> 1 & 1, c = q >> 2;
            sum += (a == 0 ? 1 - u : u) * (b == 0 ? 1 - v : v) * (c == 0 ? 1 - w : w) * Hash.unit(Hash.cell(0x90C7E7L + 7919L * (iy + b), ix + a, iz + c));
        }
        return sum > 0.57;
    }

    /** Whether block y of such a column, somewhere below its top, is gone: a hollow under a ledge. */
    public static boolean hollow(int y, double ground, double face, double fold) {
        return ground + face * out(y + 0.5 + fold) - (y + 0.5) < -0.25;
    }
}
