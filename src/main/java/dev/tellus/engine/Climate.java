package dev.tellus.engine;

import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * How warm and how wet a place is.
 *
 * <p>Temperature: large zones (cold, temperate, hot) at sea level, and it gets colder with height,
 * see {@link #at}. The wind carries warmth and cold out of one zone into the next: a country lies half
 * under the sky of its own zone and half in the air that comes to it. Behind a range the air is warmer than in front of it.
 *
 * <p>Humidity: most of it is the place, a little is chance. Every world has its own map of winds, which
 * turn slowly from country to country. The air fills with water over the sea and loses it over the
 * land: a little all the way, much where it has to climb. So the coast that the wind blows to is
 * green and the slopes that face it greener still, while the land behind a range is dry. Woods, lakes and
 * wet ground give some of the rain back to the air: a few thousand blocks behind the range the country
 * grows green again, and the middle of a continent is no desert either.
 *
 * <p>All this changes slowly, so it is worked out on a coarse grid and interpolated. The land that
 * makes the weather is the average of a square 384 blocks wide around each grid point: a single
 * peak or gorge that happens to lie right at the point decides nothing. A grid tile
 * depends only on the seed and its place, never on which chunk asked first.
 */
final class Climate {
    /** Degrees lost per block of height. (Real air: 0.6 per 100 m; the world's mountains are lower.) */
    private static final double LAPSE = 0.058;
    /** The same in this world. Where the mountains are two or three times as high the belts on them are as much broader: else all above their feet was ice. */
    private final double lapse;

    private static final int STEP = 256;
    /** The land around a grid point is looked at in its middle and at four corners this far away: a square of 384 blocks. */
    private static final int PART = STEP / 2;
    private static final int TILE = 16;
    private static final int SLOTS = 32;
    /** How far back along the wind we follow the air, leg by leg (blocks): almost ten thousand in all. */
    private static final int[] LEGS = new int[24];
    /** What is left of the dry share of the air after such a leg over the sea, and of its water after one over land. */
    private static final double[] FILL = new double[LEGS.length], KEEP = new double[LEGS.length], SINK = new double[LEGS.length], BACK = new double[LEGS.length], HOLD = new double[LEGS.length];
    /** Water in the air far inland: what the land itself gives back to it, on the whole (see {@link #gives}). */
    private static final double INLAND = 0.42;

    static {
        for (int s = 0; s < LEGS.length; s++) {
            LEGS[s] = s < 10 ? STEP : 2 * STEP;
            FILL[s] = StrictMath.exp(-LEGS[s] / 1500.0);
            KEEP[s] = StrictMath.exp(-LEGS[s] / 9000.0);
            SINK[s] = StrictMath.exp(-LEGS[s] / 4000.0);
            BACK[s] = StrictMath.exp(-LEGS[s] / 4000.0);
            HOLD[s] = StrictMath.exp(-LEGS[s] / 3500.0);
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

    void release() {
        for (int i = 0; i < SLOTS * SLOTS; i++) {
            tiles.set(i, null);
            lands.set(i, null);
        }
        for (int i = 0; i < spots.length(); i++) spots.set(i, null);
    }

    Climate(long seed, TerrainEngine engine) {
        this.engine = engine;
        this.lapse = engine.settings().room() == EngineSettings.Room.TALL ? 0.66 * LAPSE : LAPSE;
        this.zones = new Noise(Hash.derive(seed, 50));
        this.wet = new Noise(Hash.derive(seed, 51));
        this.edge = new Noise(Hash.derive(seed, 52));
        this.trade = Hash.unit(Hash.derive(seed, 53)) * 2 * Math.PI;
        this.winds = new Noise(Hash.derive(seed, 54));
    }

    /** At what height it is as cold in a world of the usual height as here at y. */
    double usual(double y) {
        return EngineSettings.SEA_LEVEL + (y - EngineSettings.SEA_LEVEL) * (lapse / LAPSE);
    }

    /** Temperature at height y where it is {@code seaLevel} degrees by the sea. */
    double at(double seaLevel, double y) {
        return seaLevel - lapse * Math.max(0, y - EngineSettings.SEA_LEVEL);
    }

    /** Fills in the column's sea-level temperature (degrees) and humidity (0 desert .. 1 rain forest). */
    void sample(double x, double z, TerrainEngine.Column out) {
        // (Moving the place bends every border into bays and tongues. Noise added to the numbers themselves tore them to islands
        // wherever the climate changes slowly.)
        double gx = (x + SWAY * edge.sample(x / 640 + 11.3, z / 640 - 4.7) + 0.4 * SWAY * edge.sample(x / 230 - 7.7, z / 230 + 1.9)) / STEP;
        double gz = (z + SWAY * edge.sample(x / 640 - 2.1, z / 640 + 9.4) + 0.4 * SWAY * edge.sample(x / 230 + 5.2, z / 230 - 3.3)) / STEP;
        int i = (int) Math.floor(gx), j = (int) Math.floor(gz);
        double fx = gx - i, fz = gz - j;
        Tile t = tile(Math.floorDiv(i, TILE), Math.floorDiv(j, TILE));
        int k = Math.floorMod(i, TILE) * (TILE + 1) + Math.floorMod(j, TILE);
        out.temperature = mix(t.temperature, k, fx, fz);
        out.rain = out.humidity = mix(t.humidity, k, fx, fz);
    }

    private static double mix(float[] v, int k, double fx, double fz) {
        double a = v[k] + (v[k + 1] - v[k]) * fz;
        double b = v[k + TILE + 1] + (v[k + TILE + 2] - v[k + TILE + 1]) * fz;
        return a + (b - a) * fx;
    }

    /** How far the climate of a place is moved to the side, in blocks. */
    private static final double SWAY = 150;

    /**
     * What {@link #wobble} adds to the temperature at height y, in degrees. On a mountain a belt between two heights
     * needs a ragged edge; in the lowlands a degree is a thousand blocks wide.
     */
    double ragged(double wobble, double y) {
        return (0.35 + 1.15 * MathUtil.smoothstep(90, 175, usual(y))) * wobble;
    }

    /** Wobble of climate borders, about -1..1: tongues and islands a few hundred blocks across. */
    double wobble(double x, double z) {
        return edge.fbm(x + aside(x, z), z + aside(z + 700, x - 300), 1.0 / 420, 2) * 1.5;
    }

    /** Which of several plant communities grows here, about -1..1: patches of 700 to 1500 blocks. */
    double variety(double x, double z) {
        return edge.fbm(x + 30_000 + aside(x - 5_000, z), z - 30_000 + aside(z + 4_000, x), 1.0 / 1500, 2) * 1.75;
    }

    /**
     * How far a border between biomes leaves its smooth line, in blocks: tongues of 20 to 70 blocks. (By moving it, not by
     * adding fine noise to the climate: that strewed both sides with thousands of patches a few dozen blocks wide.)
     */
    private double aside(double x, double z) {
        return 11 * edge.sample(x / 71 + 3.7, z / 71 - 8.1) + 3.5 * edge.sample(x / 21 - 6.4, z / 21 + 2.9);
    }

    /**
     * What the snow does on a column whose ground lies at y (see {@link TerrainEngine#snow}). A biome
     * knows only all or nothing; here the edge comes apart into patches: a few in hollows and on
     * the shady side, more and more further up, and all white where the snowy biomes begin.
     */
    int snow(double x, double z, double y, double north, double hollow, double slope, double seaLevel, double rain) {
        double t0 = seaLevel + ragged(wobble(x, z), y), colder = Biomes.snowLine(t0, rain) - at(t0, y);
        // In the lowlands the edge would be a thousand blocks wide with as many degrees as on a mountain: the whole tundra was speckled.
        double mountain = MathUtil.smoothstep(4, 7, t0), wide = MathUtil.lerp(mountain, 0.45, 2.6);
        if (colder < -wide - 2) return TerrainEngine.NO_SNOW;
        // (Patches some thirty to eighty blocks wide with a ragged edge, not single white blocks. On mountains the ground decides
        // more than chance: with small patches everywhere rock, grass and snow looked like camouflage.)
        double size = MathUtil.lerp(mountain, 58, 46);
        double patch = MathUtil.lerp(mountain, 0.8, 0.6) * edge.sample(x / size + 3.1, z / size - 8.7) + MathUtil.lerp(mountain, 0.3, 0.16) * edge.sample(x / 13 - 5.9, z / 13 + 2.3) + 0.08 * edge.sample(x / 5 + 1.7, z / 5 - 6.1);
        if (colder >= 0) {
            if (slope + 0.6 * patch > 1.25) return TerrainEngine.STEEP_SNOW;
            return colder / 1.7 + 0.85 * patch < 0.5 ? TerrainEngine.THIN_SNOW : TerrainEngine.SNOW;
        }
        colder += Math.min(1, -colder) * (1.2 * MathUtil.clamp(north, -1, 1) + MathUtil.lerp(mountain, 0.25, 0.42) * MathUtil.clamp(hollow, -4, 4));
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
        double[] px = new double[m * m * stops], pz = new double[m * m * stops], air = new double[m * m], mild = new double[m * m], brought = new double[m * m];
        java.util.Set<Long> needed = new java.util.LinkedHashSet<>();
        // (The wind asks for the land around: the tiles it most likely passes are surveyed side by side first.)
        for (int q = 0; q < m * m; q += q % m == m - 1 ? 2 * m + 1 : 3) {
            double x = (ti * TILE + q / m - 1) * (double) STEP, z = (tj * TILE + q % m - 1) * (double) STEP;
            for (int s = 0; s < NEAR; s++) {
                for (int k = 1; k < 8; k += 2) needed.add(key(tileOf(x + 1.42 * AROUND * COS[k]), tileOf(z + 1.42 * AROUND * SIN[k])));
                double wind = aloft(x, z);
                x -= LEGS[s] * StrictMath.cos(wind);
                z -= LEGS[s] * StrictMath.sin(wind);
            }
        }
        Long[] first = needed.toArray(new Long[0]);
        team.each(first.length, q -> land((int) (first[q] >> 32), (int) (long) first[q]));
        for (int q = 0; q < m * m; q++) {
            follow((ti * TILE + q / m - 1) * (double) STEP, (tj * TILE + q % m - 1) * (double) STEP, px, pz, q * stops);
            for (int s = q * stops; s < (q + 1) * stops; s++) needed.add(key(tileOf(px[s]), tileOf(pz[s])));
        }
        Long[] list = needed.toArray(new Long[0]);
        team.each(list.length, q -> land((int) (list[q] >> 32), (int) (long) list[q]));
        team.rows(m * m, 8, (from, to) -> {
            double[] got = new double[3];
            for (int q = from; q < to; q++) {
                carried(px, pz, q * stops, got);
                air[q] = got[0];
                mild[q] = got[1];
                brought[q] = got[2];
            }
        });
        float[] temperature = new float[n * n], humidity = new float[n * n];
        for (int a = 0; a < n; a++) {
            for (int b = 0; b < n; b++) {
                double x = (ti * TILE + a) * (double) STEP, z = (tj * TILE + b) * (double) STEP, sum = 0, soft = 0, warm = 0;
                // The air mixes sideways as well: no sharp line where one wind comes over the sea
                // and the one beside it along the coast.
                for (int q = 0; q < 9; q++) {
                    int at = (a + q / 3) * m + b + q % 3;
                    double part = (q == 4 ? 4 : (q & 1) == 1 ? 2 : 1) / 16.0;
                    sum += part * air[at];
                    soft += part * mild[at];
                    warm += part * brought[at];
                }
                // Air from the sea is mild: less frost and less heat where it comes in.
                double heat = MathUtil.lerp(WIND, seaLevelTemperature(x, z), warm);
                temperature[a * n + b] = (float) (heat + 0.3 * soft * (MILD - heat));
                humidity[a * n + b] = (float) moisture(sum + CHANCE * (chance(x, z) - 0.5));
            }
        }
        return new Tile(ti, tj, temperature, humidity);
    }

    /** How much of a place's warmth comes with the wind. */
    private static final double WIND = 0.5;

    /** How much of the humidity is chance, and how the rain of a place (see {@link #carried}) becomes its humidity. */
    private static final double CHANCE = 0.16;
    private static final double[] RAIN = {0.132, 0.158, 0.209, 0.273, 0.324, 0.372, 0.414, 0.459, 0.511, 0.561, 0.68, 0.84, 0.95},
            HUMID = {0, 0.02, 0.067, 0.168, 0.251, 0.332, 0.403, 0.478, 0.551, 0.616, 0.763, 0.913, 1};

    private static double moisture(double rain) {
        if (rain <= RAIN[0]) return 0;
        for (int i = 1; i < RAIN.length; i++) if (rain <= RAIN[i]) return MathUtil.lerp((rain - RAIN[i - 1]) / (RAIN[i] - RAIN[i - 1]), HUMID[i - 1], HUMID[i]);
        return 1;
    }

    private record Spot(int i, int j, boolean map, double height) {}

    private final java.util.concurrent.atomic.AtomicReferenceArray<Spot> spots = new java.util.concurrent.atomic.AtomicReferenceArray<>(4096);
    private static final double SPOT = 24;

    /** How many blocks the land rises and falls within some twenty-four blocks of a place, without the wear of the mountains. */
    double unevenness(double x, double z, boolean map) {
        double fx = x / SPOT, fz = z / SPOT;
        int i = (int) Math.floor(fx), j = (int) Math.floor(fz);
        fx -= i;
        fz -= j;
        return MathUtil.lerp(fz, MathUtil.lerp(fx, uneven(i, j, map), uneven(i + 1, j, map)), MathUtil.lerp(fx, uneven(i, j + 1, map), uneven(i + 1, j + 1, map)));
    }

    private double uneven(int i, int j, boolean map) {
        double h = spot(i, j, map), a = spot(i - 1, j, map), b = spot(i + 1, j, map), c = spot(i, j - 1, map), d = spot(i, j + 1, map);
        return Math.max(h, Math.max(Math.max(a, b), Math.max(c, d))) - Math.min(h, Math.min(Math.min(a, b), Math.min(c, d)));
    }

    /** ({@code map}: by the land that a map shows, without its rivers. They are worked out for whole countries, and a map asks all over the world.) */
    private double spot(int i, int j, boolean map) {
        int slot = (i * 0x9E3779B1 ^ j * 0x85EBCA6B) >>> 20;
        Spot s = spots.get(slot);
        if (s == null || s.i != i || s.j != j || s.map != map) {
            TerrainEngine.Column c = new TerrainEngine.Column();
            if (map) engine.sampleMap((int) (i * SPOT), (int) (j * SPOT), c);
            else engine.sampleFar((int) (i * SPOT), (int) (j * SPOT), c);
            spots.set(slot, s = new Spot(i, j, map, c.height));
        }
        return s.height;
    }

    private static int tileOf(double x) {
        return (int) Math.floor(x / (STEP * TILE));
    }

    private static long key(int ti, int tj) {
        return (long) ti << 32 | tj & 0xffffffffL;
    }

    /** Where the wind high above blows to: an angle that turns slowly over tens of thousands of blocks. */
    private double aloft(double x, double z) {
        return trade + 2.1 * winds.fbm(x, z, 1.0 / 21_000, 2);
    }

    /** Where the wind of this world blows to on the whole. */
    double trade() {
        return trade;
    }

    /** How high the land lies around a place, without its single peaks and gorges. */
    double relief(double x, double z) {
        Land l = land(tileOf(x), tileOf(z));
        return l.at(l.height, x, z);
    }

    /** Where the wind by the ground blows to at a place: see {@link #breeze}. */
    double wind(double x, double z) {
        double[] w = new double[2];
        breeze(x, z, w);
        return StrictMath.atan2(w[1], w[0]);
    }

    /** How strong the wind by the ground is: about 1 on open land. */
    double windForce(double x, double z) {
        double[] w = new double[2];
        breeze(x, z, w);
        return Math.sqrt(w[0] * w[0] + w[1] * w[1]);
    }

    /** How far around a place the land is looked at that turns its wind (blocks), and in how many directions. */
    private static final double AROUND = 1300;
    /** How many legs of the way of the air follow the wind by the ground. */
    private static final int NEAR = 6;
    private static final double[] COS = new double[8], SIN = new double[8];

    static {
        for (int k = 0; k < 8; k++) {
            COS[k] = StrictMath.cos(k * Math.PI / 4);
            SIN[k] = StrictMath.sin(k * Math.PI / 4);
        }
    }

    /**
     * The wind by the ground, as a vector. High ranges turn it aside, so that it runs along their foot, and low ones it
     * crosses; in a gap or a long valley between two ranges it follows the valley and blows harder; from the sea it is
     * drawn in over the land, the more the warmer the country; and over water it is faster than over woods and hills.
     */
    private void breeze(double x, double z, double[] out) {
        double angle = aloft(x, z), wx = StrictMath.cos(angle), wz = StrictMath.sin(angle);
        double upX = 0, upZ = 0, longX = 0, longZ = 0, inX = 0, inZ = 0, wet = 0;
        for (int k = 0; k < 8; k++) {
            double px = x + AROUND * COS[k], pz = z + AROUND * SIN[k];
            Land l = land(tileOf(px), tileOf(pz));
            double wall = l.at(l.wall, px, pz), sea = l.at(l.sea, px, pz);
            upX += wall * COS[k] / 4;
            upZ += wall * SIN[k] / 4;
            longX += wall * COS[2 * k & 7] / 4;
            longZ += wall * SIN[2 * k & 7] / 4;
            inX -= sea * COS[k] / 4;
            inZ -= sea * SIN[k] / 4;
            wet += sea / 8;
        }
        Land here = land(tileOf(x), tileOf(z));
        // The slope of the land: what of the wind runs up against it is held back.
        double rise = Math.sqrt(upX * upX + upZ * upZ);
        if (rise > 1) {
            double against = (wx * upX + wz * upZ) / rise, held = against * (against > 0 ? 0.85 : 0.3) * MathUtil.smoothstep(14, 85, rise);
            wx -= held * upX / rise;
            wz -= held * upZ / rise;
            // (The air held back has to go somewhere: along the range it blows on.)
            double left = Math.max(0.05, Math.sqrt(wx * wx + wz * wz)), on = (0.45 + 0.55 * left) / left;
            wx *= on;
            wz *= on;
        }
        // A valley: higher land on two sides across from each other.
        double sides = Math.sqrt(longX * longX + longZ * longZ), gap = MathUtil.smoothstep(12, 70, sides);
        if (gap > 0) {
            // (Half the angle, for a line has no front and no back.)
            double line = 0.5 * StrictMath.atan2(longZ, longX), hx = StrictMath.cos(line), hz = StrictMath.sin(line), across = 0.75 * gap * (wx * hx + wz * hz);
            double low = MathUtil.smoothstep(0, 60, sides - Math.max(0, here.at(here.wall, x, z) - EngineSettings.SEA_LEVEL - 40));
            wx = (wx - across * hx) * (1 + 0.45 * gap * low);
            wz = (wz - across * hz) * (1 + 0.45 * gap * low);
        }
        double drawn = 0.8 * MathUtil.lerp(MathUtil.smoothstep(4, 22, seaLevelTemperature(x, z)), 0.35, 1);
        wx += drawn * inX;
        wz += drawn * inZ;
        double fast = MathUtil.lerp(0.5 * (wet + here.at(here.sea, x, z)), 1, 1.35);
        out[0] = wx * fast;
        out[1] = wz * fast;
    }

    /** The way of the air that comes to (x, z), from there back against the wind, into px and pz from {@code at} on. */
    private void follow(double x, double z, double[] px, double[] pz, int at) {
        for (int s = 0; s <= LEGS.length; s++) {
            px[at + s] = x;
            pz[at + s] = z;
            if (s == LEGS.length) return;
            // (Far away the wind on high will do: the land around all the way would have to be looked at.)
            double wind = s < NEAR ? wind(x, z) : aloft(x, z);
            x -= LEGS[s] * StrictMath.cos(wind);
            z -= LEGS[s] * StrictMath.sin(wind);
        }
    }

    /** How wet the wind makes the place at the start of such a way: 0 behind high mountains, 1 on a slope by the sea that faces it. How much of its air comes from the sea, and how warm that air is. */
    private void carried(double[] px, double[] pz, int at, double[] out) {
        double air = 0, crest = 0, before = 0, salt = 0, warm = 0;
        for (int s = LEGS.length; s >= 0; s--) {
            double x = px[at + s], z = pz[at + s];
            Land l = land(tileOf(x), tileOf(z));
            double sea = l.at(l.sea, x, z), wall = l.at(l.wall, x, z) - EngineSettings.SEA_LEVEL, sky = seaLevelTemperature(x, z);
            if (s == LEGS.length) {
                air = MathUtil.lerp(sea, gives(x, z, sky), 0.95);
                salt = sea;
                crest = wall;
                warm = sky;
                continue;
            }
            air += (1 - air) * sea * (1 - FILL[s]);
            if (sea < 1) {
                double back = gives(x, z, sky);
                air += (back - air) * (1 - sea) * (1 - (air > back ? KEEP[s] : BACK[s]));
            }
            salt += (sea - salt) * (1 - (sea > salt ? FILL[s] : BACK[s]));
            warm += (sky - warm) * (1 - HOLD[s]);
            // The rain falls where the air climbs higher than it has been. Behind the ridge it sinks
            // and is dry; a second ridge as high as the first gets little.
            if (wall > crest) {
                air *= StrictMath.exp((crest - wall) / 190);
                crest = wall;
            } else {
                crest = wall + (crest - wall) * SINK[s];
            }
            if (s >= 1 && s <= 4) before += l.at(l.height, x, z) / 4;
        }
        Land here = land(tileOf(px[at]), tileOf(pz[at]));
        double climb = MathUtil.clamp((here.at(here.height, px[at], pz[at]) - before) / 110, -1, 1);
        double shore = 1 - MathUtil.smoothstep(0, 0.3, here.at(here.inland, px[at], pz[at]));
        // (Air that comes down a slope warms up and takes water from the ground instead of giving any.)
        out[0] = MathUtil.clamp(air + (climb > 0 ? 0.72 : 0.4) * climb * Math.sqrt(air) + 0.08 * shore, 0, 1);
        out[1] = salt;
        // (Air that has rained out over a range comes down warm on the other side.)
        out[2] = warm + 2.4 * MathUtil.smoothstep(25, 170, crest - (here.at(here.wall, px[at], pz[at]) - EngineSettings.SEA_LEVEL)) - 0.8 * Math.max(0, climb);
    }

    /**
     * How much water the land here keeps in the air that crosses it: country with woods and bogs gives back about half of its
     * rain, a hot desert next to nothing. So the wind makes the middle of a continent wet or dry as well, for thousands of blocks
     * behind such a country, and not only the coasts and the mountains.
     */
    private double gives(double x, double z, double sky) {
        return INLAND + 0.44 * (chance(x, z) - 0.5) - 0.08 * MathUtil.smoothstep(20, 28, sky);
    }

    /** The part of the humidity that is chance, 0..1. */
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

    /** For maps and tools: the part of the humidity that comes with the wind, and the part that is chance. */
    double[] parts(double x, double z) {
        double[] px = new double[LEGS.length + 1], pz = new double[LEGS.length + 1], out = new double[3];
        follow(x, z, px, pz, 0);
        carried(px, pz, 0, out);
        return new double[]{out[0], chance(x, z)};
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
