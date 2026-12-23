package dev.tellus.engine;

import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * How warm and how wet a place is.
 *
 * <p>Temperature: large zones (cold, temperate, hot) at sea level, and it gets colder with height,
 * see {@link #at}. Humidity: wet and dry regions, wetter by the sea and on slopes that face the
 * wind, dry far inland and behind mountains (a rain shadow). One wind blows over a whole world.
 *
 * <p>Both change slowly, so they are worked out on a coarse grid and interpolated. A grid tile
 * depends only on the seed and its place, never on which chunk asked first.
 */
final class Climate {
    /** Degrees lost per block of height. (Real air: 0.6 per 100 m; the world's mountains are lower.) */
    static final double LAPSE = 0.058;

    private static final int STEP = 256;
    private static final int TILE = 16;
    /** Nodes upwind a mountain can keep the rain from: about 3500 blocks. */
    private static final int FETCH = 14;
    private static final int SLOTS = 32;
    private static final int[] DI = {1, 1, 0, -1, -1, -1, 0, 1};
    private static final int[] DJ = {0, 1, 1, 1, 0, -1, -1, -1};

    private record Tile(int ti, int tj, float[] temperature, float[] humidity) {}

    private final TerrainEngine engine;
    private final Noise zones;
    private final Noise wet;
    private final Noise edge;
    private final int windI, windJ;
    private final AtomicReferenceArray<Tile> tiles = new AtomicReferenceArray<>(SLOTS * SLOTS);

    Climate(long seed, TerrainEngine engine) {
        this.engine = engine;
        this.zones = new Noise(Hash.derive(seed, 50));
        this.wet = new Noise(Hash.derive(seed, 51));
        this.edge = new Noise(Hash.derive(seed, 52));
        int wind = (int) (Hash.unit(Hash.derive(seed, 53)) * 8) & 7;
        this.windI = DI[wind];
        this.windJ = DJ[wind];
    }

    /** Temperature at height y where it is {@code seaLevel} degrees by the sea. */
    static double at(double seaLevel, double y) {
        return seaLevel - LAPSE * Math.max(0, y - EngineSettings.SEA_LEVEL);
    }

    /** Fills in the column's sea-level temperature (degrees) and humidity (0 desert .. 1 rain forest). */
    void sample(double x, double z, TerrainEngine.Column out) {
        double gx = x / STEP, gz = z / STEP;
        int i = (int) Math.floor(gx), j = (int) Math.floor(gz);
        double fx = gx - i, fz = gz - j;
        Tile t = tile(Math.floorDiv(i, TILE), Math.floorDiv(j, TILE));
        int k = Math.floorMod(i, TILE) * (TILE + 1) + Math.floorMod(j, TILE);
        out.temperature = mix(t.temperature, k, fx, fz);
        out.humidity = mix(t.humidity, k, fx, fz);
    }

    private static double mix(float[] v, int k, double fx, double fz) {
        double a = v[k] + (v[k + 1] - v[k]) * fz;
        double b = v[k + TILE + 1] + (v[k + TILE + 2] - v[k + TILE + 1]) * fz;
        return a + (b - a) * fx;
    }

    /** Wobble of climate borders, about -1..1: tongues and islands a few hundred blocks across. */
    double wobble(double x, double z) {
        return edge.fbm(x, z, 1.0 / 420, 4) * 1.6;
    }

    /** Which of several plant communities grows here, about -1..1: patches of 500 to 1000 blocks. */
    double variety(double x, double z) {
        return edge.fbm(x + 30_000, z - 30_000, 1.0 / 1100, 5) * 1.8;
    }

    private Tile tile(int ti, int tj) {
        int slot = (ti & (SLOTS - 1)) * SLOTS + (tj & (SLOTS - 1));
        Tile t = tiles.get(slot);
        if (t == null || t.ti != ti || t.tj != tj) {
            t = build(ti, tj);
            tiles.set(slot, t);
        }
        return t;
    }

    private Tile build(int ti, int tj) {
        int n = TILE + 1;
        // Ground heights of the tile and of the land upwind of it.
        int i0 = ti * TILE - (windI > 0 ? FETCH : 0), j0 = tj * TILE - (windJ > 0 ? FETCH : 0);
        int ni = n + (windI != 0 ? FETCH : 0), nj = n + (windJ != 0 ? FETCH : 0);
        float[] height = new float[ni * nj], inland = new float[ni * nj];
        TerrainEngine.Column c = new TerrainEngine.Column();
        Lines.Near[] around = engine.around(i0 * (double) STEP, j0 * (double) STEP, Math.max(ni, nj) * (double) STEP);
        for (int a = 0; a < ni; a++) {
            for (int b = 0; b < nj; b++) {
                engine.rough((i0 + a) * STEP, (j0 + b) * STEP, around, c);
                height[a * nj + b] = (float) Math.max(EngineSettings.SEA_LEVEL, c.height + 0.5 * c.hillSize);
                inland[a * nj + b] = (float) c.continent;
            }
        }
        float[] temperature = new float[n * n], humidity = new float[n * n];
        for (int a = 0; a < n; a++) {
            for (int b = 0; b < n; b++) {
                int i = ti * TILE + a, j = tj * TILE + b;
                double x = i * (double) STEP, z = j * (double) STEP;
                temperature[a * n + b] = (float) seaLevelTemperature(x, z);

                int ha = i - i0, hb = j - j0;
                double here = height[ha * nj + hb];
                double shadow = 0, before = 0;
                for (int s = 1; s <= FETCH; s++) {
                    double up = height[(ha - s * windI) * nj + hb - s * windJ];
                    // Mountains upwind catch the rain; the further behind them, the less it matters.
                    shadow = Math.max(shadow, MathUtil.clamp((up - Math.max(here, 90) - 45) / 150, 0, 1) * (1 - (s - 1.0) / FETCH));
                    if (s <= 4) before += up / 4;
                }
                double windward = MathUtil.clamp((here - before) / 130, 0, 1);
                double cont = inland[ha * nj + hb];
                double w = 0.5 + 0.5 * wet.fbm(x, z, 1.0 / 9000, 3) / 0.52;
                double h = 0.06 + 0.88 * w + 0.13 * (1 - MathUtil.smoothstep(0.0, 0.35, cont))
                        - 0.12 * MathUtil.smoothstep(0.45, 0.95, cont) + 0.22 * windward - 0.4 * shadow;
                humidity[a * n + b] = (float) MathUtil.clamp(h, 0, 1);
            }
        }
        return new Tile(ti, tj, temperature, humidity);
    }

    /** Degrees at sea level: about -6 in the cold zones, 12 in between, 31 in the hot ones. */
    private double seaLevelTemperature(double x, double z) {
        double zone = MathUtil.clamp(zones.fbm(x, z, 1.0 / 23_000, 2) / 0.6, -1, 1);
        // Mild around the middle of the world, where players start.
        double away = MathUtil.smoothstep(1000, 9000, Math.sqrt(x * x + z * z));
        return 12.5 + 18.5 * zone * MathUtil.lerp(away, 0.3, 1);
    }
}
