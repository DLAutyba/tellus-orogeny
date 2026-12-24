package dev.tellus.engine;

import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * How warm and how wet a place is.
 *
 * <p>Temperature: large zones (cold, temperate, hot) at sea level, and it gets colder with height,
 * see {@link #at}.
 *
 * <p>Humidity: half of it is the place, half is chance. Every world has its own map of winds, which
 * turn slowly from country to country. The air fills with water over the sea and loses it over the
 * land: a little all the way, much where it has to climb. So the coast that the wind blows to is
 * green and the slopes that face it greener still, while the land behind a range and the middle of a
 * continent stay dry.
 *
 * <p>All this changes slowly, so it is worked out on a coarse grid and interpolated. The land that
 * makes the weather is the average of a square 384 blocks wide around each grid point: a single
 * peak or gorge that happens to lie right at the point decides nothing. A grid tile
 * depends only on the seed and its place, never on which chunk asked first.
 */
final class Climate {
    /** Degrees lost per block of height. (Real air: 0.6 per 100 m; the world's mountains are lower.) */
    static final double LAPSE = 0.058;

    private static final int STEP = 256;
    /** The land around a grid point is looked at in its middle and at four corners this far away: a square of 384 blocks. */
    private static final int PART = STEP / 2;
    private static final int TILE = 16;
    private static final int SLOTS = 32;
    /** How far back along the wind we follow the air, leg by leg (blocks): almost ten thousand in all. */
    private static final int[] LEGS = new int[24];
    /** What is left of the dry share of the air after such a leg over the sea, and of its water after one over land. */
    private static final double[] FILL = new double[LEGS.length], KEEP = new double[LEGS.length], SINK = new double[LEGS.length];
    /** Water in the air far inland: it never dries out altogether. */
    private static final double DRIEST = 0.12;

    static {
        for (int s = 0; s < LEGS.length; s++) {
            LEGS[s] = s < 10 ? STEP : 2 * STEP;
            FILL[s] = StrictMath.exp(-LEGS[s] / 1500.0);
            KEEP[s] = StrictMath.exp(-LEGS[s] / 9000.0);
            SINK[s] = StrictMath.exp(-LEGS[s] / 4000.0);
        }
    }

    private record Tile(int ti, int tj, float[] temperature, float[] humidity) {}

    /** What the wind meets at the grid points: how high the land is, how high its ridges stand in the way, how much of it is sea, how far inland it lies. */
    private record Land(int ti, int tj, float[] height, float[] wall, float[] sea, float[] inland) {
        /** One of these at any place in the tile. */
        double at(float[] v, double x, double z) {
            double gx = x / STEP - ti * TILE, gz = z / STEP - tj * TILE;
            int i = Math.min(TILE - 1, (int) gx), j = Math.min(TILE - 1, (int) gz);
            return mix(v, i * (TILE + 1) + j, gx - i, gz - j);
        }
    }

    private final TerrainEngine engine;
    private final Noise zones;
    private final Noise wet;
    private final Noise edge;
    private final Noise winds;
    /** Where the wind of this world blows to on the whole (an angle, 0 is east, a quarter turn south). */
    private final double trade;
    private final AtomicReferenceArray<Tile> tiles = new AtomicReferenceArray<>(SLOTS * SLOTS);
    private final Teams<Tile> teams = new Teams<>();
    private final AtomicReferenceArray<Land> lands = new AtomicReferenceArray<>(SLOTS * SLOTS);
    private final Teams<Land> surveys = new Teams<>();

    Climate(long seed, TerrainEngine engine) {
        this.engine = engine;
        this.zones = new Noise(Hash.derive(seed, 50));
        this.wet = new Noise(Hash.derive(seed, 51));
        this.edge = new Noise(Hash.derive(seed, 52));
        this.trade = Hash.unit(Hash.derive(seed, 53)) * 2 * Math.PI;
        this.winds = new Noise(Hash.derive(seed, 54));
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
        return edge.fbm(x, z, 1.0 / 420, 4) * 1.6 + 0.2 * fray(x, z);
    }

    /** Which of several plant communities grows here, about -1..1: patches of 500 to 1000 blocks. */
    double variety(double x, double z) {
        return edge.fbm(x + 30_000, z - 30_000, 1.0 / 1100, 5) * 1.8 + 0.1 * fray(x - 9_000, z + 4_000);
    }

    /** Frays a border into tongues of 10 to 50 blocks: without it borders ran straight for a hundred blocks. */
    private double fray(double x, double z) {
        return edge.sample(x / 43, z / 43) + 0.55 * edge.sample(x / 16 + 7.3, z / 16 - 3.1);
    }

    /**
     * What the snow does on a column whose ground lies at y (see {@link TerrainEngine#snow}). A biome
     * knows only all or nothing; here the edge comes apart into patches: a few in hollows and on
     * the shady side, more and more further up, and all white where the snowy biomes begin.
     */
    int snow(double x, double z, double y, double north, double hollow, double slope, double seaLevel) {
        double t0 = seaLevel + 1.5 * wobble(x, z), colder = Biomes.snowLine(t0) - at(t0, y);
        // In the lowlands the edge would be a thousand blocks wide with as many degrees as on a mountain: the whole tundra was speckled.
        double mountain = MathUtil.smoothstep(4, 7, t0), wide = MathUtil.lerp(mountain, 0.45, 2.6);
        if (colder < -wide - 2) return TerrainEngine.NO_SNOW;
        // (Patches some twenty to forty blocks wide with a ragged edge, not single white blocks.)
        double size = MathUtil.lerp(mountain, 58, 27);
        double patch = 0.8 * edge.sample(x / size + 3.1, z / size - 8.7) + 0.3 * edge.sample(x / 13 - 5.9, z / 13 + 2.3) + 0.08 * edge.sample(x / 5 + 1.7, z / 5 - 6.1);
        if (colder >= 0) {
            if (slope + 0.6 * patch > 1.25) return TerrainEngine.STEEP_SNOW;
            return colder / 1.7 + 0.85 * patch < 0.5 ? TerrainEngine.THIN_SNOW : TerrainEngine.SNOW;
        }
        colder += Math.min(1, -colder) * (1.2 * MathUtil.clamp(north, -1, 1) + 0.25 * MathUtil.clamp(hollow, -4, 4));
        double cover = MathUtil.smoothstep(-wide, -0.08 * wide, colder) * (1 - MathUtil.smoothstep(0.9, 1.5, slope));
        // (Far from that edge the lowlands have none at all.)
        patch *= MathUtil.lerp(mountain, MathUtil.smoothstep(0, 0.3, cover), 1);
        return cover + 0.85 * patch > 0.5 ? TerrainEngine.PATCH_OF_SNOW : TerrainEngine.NO_SNOW;
    }

    private Tile tile(int ti, int tj) {
        int slot = (ti & (SLOTS - 1)) * SLOTS + (tj & (SLOTS - 1));
        Tile t = kept(slot, ti, tj);
        return t != null ? t : teams.get((long) ti << 32 | tj & 0xffffffffL, () -> kept(slot, ti, tj), team -> {
            Tile made = build(ti, tj, team);
            tiles.set(slot, made);
            return made;
        });
    }

    private Tile kept(int slot, int ti, int tj) {
        Tile t = tiles.get(slot);
        return t != null && t.ti == ti && t.tj == tj ? t : null;
    }

    private Tile build(int ti, int tj, Teams.Team<Tile> team) {
        // The grid points of the tile and one more on every side.
        int n = TILE + 1, m = n + 2, stops = LEGS.length + 1;
        // First the ways the air came, then the land along them, then what is left of its water.
        double[] px = new double[m * m * stops], pz = new double[m * m * stops], air = new double[m * m];
        java.util.Set<Long> needed = new java.util.LinkedHashSet<>();
        for (int q = 0; q < m * m; q++) {
            follow((ti * TILE + q / m - 1) * (double) STEP, (tj * TILE + q % m - 1) * (double) STEP, px, pz, q * stops);
            for (int s = q * stops; s < (q + 1) * stops; s++) needed.add(key(tileOf(px[s]), tileOf(pz[s])));
        }
        Long[] list = needed.toArray(new Long[0]);
        team.each(list.length, q -> land((int) (list[q] >> 32), (int) (long) list[q]));
        team.rows(m * m, 8, (from, to) -> {
            for (int q = from; q < to; q++) air[q] = carried(px, pz, q * stops);
        });
        float[] temperature = new float[n * n], humidity = new float[n * n];
        for (int a = 0; a < n; a++) {
            for (int b = 0; b < n; b++) {
                double x = (ti * TILE + a) * (double) STEP, z = (tj * TILE + b) * (double) STEP, sum = 0;
                // The air mixes sideways as well: no sharp line where one wind comes over the sea
                // and the one beside it along the coast.
                for (int q = 0; q < 9; q++) sum += air[(a + q / 3) * m + b + q % 3] * (q == 4 ? 4 : (q & 1) == 1 ? 2 : 1) / 16;
                // Air from the sea is mild: less frost and less heat where it comes in.
                double heat = seaLevelTemperature(x, z);
                temperature[a * n + b] = (float) (heat + 0.3 * MathUtil.clamp(sum, 0, 1) * (MILD - heat));
                humidity[a * n + b] = (float) MathUtil.clamp(0.465 + 0.95 * (sum - 0.35) + 0.6 * (chance(x, z) - 0.5), 0, 1);
            }
        }
        return new Tile(ti, tj, temperature, humidity);
    }

    private static int tileOf(double x) {
        return (int) Math.floor(x / (STEP * TILE));
    }

    private static long key(int ti, int tj) {
        return (long) ti << 32 | tj & 0xffffffffL;
    }

    /** Where the wind blows to at a place: an angle that turns slowly over tens of thousands of blocks. */
    double wind(double x, double z) {
        return trade + 2.1 * winds.fbm(x, z, 1.0 / 21_000, 2);
    }

    /** The way of the air that comes to (x, z), from there back against the wind, into px and pz from {@code at} on. */
    private void follow(double x, double z, double[] px, double[] pz, int at) {
        for (int s = 0; s <= LEGS.length; s++) {
            px[at + s] = x;
            pz[at + s] = z;
            if (s == LEGS.length) return;
            double wind = wind(x, z);
            x -= LEGS[s] * StrictMath.cos(wind);
            z -= LEGS[s] * StrictMath.sin(wind);
        }
    }

    /** How wet the wind makes the place at the start of such a way: 0 behind mountains and far inland, 1 on a slope by the sea that faces it. */
    private double carried(double[] px, double[] pz, int at) {
        double air = 0, crest = 0, before = 0;
        for (int s = LEGS.length; s >= 0; s--) {
            double x = px[at + s], z = pz[at + s];
            Land l = land(tileOf(x), tileOf(z));
            double sea = l.at(l.sea, x, z), wall = l.at(l.wall, x, z) - EngineSettings.SEA_LEVEL;
            if (s == LEGS.length) {
                air = MathUtil.lerp(sea, 0.4, 0.95);
                crest = wall;
                continue;
            }
            air += (1 - air) * sea * (1 - FILL[s]);
            air -= Math.max(0, air - DRIEST) * (1 - sea) * (1 - KEEP[s]);
            // The rain falls where the air climbs higher than it has been. Behind the ridge it sinks
            // and is dry; a second ridge as high as the first gets little.
            if (wall > crest) {
                air *= StrictMath.exp((crest - wall) / 420);
                crest = wall;
            } else {
                crest = wall + (crest - wall) * SINK[s];
            }
            if (s >= 1 && s <= 4) before += l.at(l.height, x, z) / 4;
        }
        Land here = land(tileOf(px[at]), tileOf(pz[at]));
        double climb = MathUtil.clamp((here.at(here.height, px[at], pz[at]) - before) / 130, -1, 1);
        double shore = 1 - MathUtil.smoothstep(0, 0.3, here.at(here.inland, px[at], pz[at]));
        return MathUtil.clamp(air + (climb > 0 ? 0.5 * climb * Math.sqrt(air) : 0.1 * climb) + 0.08 * shore, 0, 1);
    }

    /** The half of the humidity that is chance, 0..1. */
    private double chance(double x, double z) {
        return MathUtil.clamp(0.5 + 0.5 * wet.fbm(x, z, 1.0 / 10_000, 2) / 0.5, 0, 1);
    }

    private Land land(int ti, int tj) {
        int slot = (ti & (SLOTS - 1)) * SLOTS + (tj & (SLOTS - 1));
        Land l = keptLand(slot, ti, tj);
        return l != null ? l : surveys.get(key(ti, tj), () -> keptLand(slot, ti, tj), team -> {
            Land made = survey(ti, tj);
            lands.set(slot, made);
            return made;
        });
    }

    private Land keptLand(int slot, int ti, int tj) {
        Land l = lands.get(slot);
        return l != null && l.ti == ti && l.tj == tj ? l : null;
    }

    private Land survey(int ti, int tj) {
        int n = TILE + 1, p = 2 * n + 1;
        double x0 = ti * TILE * (double) STEP - PART, z0 = tj * TILE * (double) STEP - PART;
        // Two points per grid step, and one more on every side.
        float[] ground = new float[p * p], away = new float[p * p];
        TerrainEngine.Column c = new TerrainEngine.Column();
        Lines.Near[] around = engine.around(x0, z0, n * (double) STEP);
        for (int a = 0; a < p; a++) {
            for (int b = a & 1; b < p; b += 2) { // the grid points and the middles between four of them
                engine.rough((int) x0 + a * PART, (int) z0 + b * PART, around, c);
                ground[a * p + b] = (float) Math.max(EngineSettings.SEA_LEVEL, c.height + 0.5 * c.hillSize);
                away[a * p + b] = (float) c.continent;
            }
        }
        Land l = new Land(ti, tj, new float[n * n], new float[n * n], new float[n * n], new float[n * n]);
        for (int q = 0; q < n * n; q++) {
            double sum = 0, far = 0, sea = 0, top = 0;
            for (int k = 0; k < 9; k += 2) {
                int at = (2 * (q / n) + k / 3) * p + 2 * (q % n) + k % 3;
                sum += ground[at] / 5;
                far += away[at] / 5;
                sea += (1 - MathUtil.smoothstep(-0.05, 0.03, away[at])) / 5;
                top = Math.max(top, ground[at]);
            }
            l.height[q] = (float) sum;
            // (Ridges count more than the valleys between.)
            l.wall[q] = (float) (0.5 * (sum + top));
            l.sea[q] = (float) sea;
            l.inland[q] = (float) far;
        }
        return l;
    }

    /** For maps and tools: the half of the humidity that comes with the wind, and the half that is chance. */
    double[] parts(double x, double z) {
        double[] px = new double[LEGS.length + 1], pz = new double[LEGS.length + 1];
        follow(x, z, px, pz, 0);
        return new double[]{carried(px, pz, 0), chance(x, z)};
    }

    /** Degrees between the cold zones and the hot ones. */
    private static final double MILD = 12.5;

    /**
     * Degrees at sea level: about -6 in the cold zones, 12 in between, 31 in the hot ones. (Real cold is rare: only
     * the hearts of the cold zones lie under snow all year.)
     */
    double seaLevelTemperature(double x, double z) {
        double zone = MathUtil.clamp(zones.fbm(x, z, 1.0 / 23_000, 2) / 0.6, -1, 1);
        // Mild around the middle of the world, where players start.
        double away = MathUtil.smoothstep(1000, 9000, Math.sqrt(x * x + z * z));
        if (zone < 0) zone *= 0.6 - 0.4 * zone;
        return MILD + 18.5 * zone * MathUtil.lerp(away, 0.3, 1);
    }
}
