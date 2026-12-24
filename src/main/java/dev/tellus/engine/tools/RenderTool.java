package dev.tellus.engine.tools;

import dev.tellus.engine.Biomes;
import dev.tellus.engine.Crumbs;
import dev.tellus.engine.EngineSettings;
import dev.tellus.engine.Hash;
import dev.tellus.engine.Surface;
import dev.tellus.engine.TerrainEngine;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.stream.IntStream;

/**
 * A "photo" of the world: ray-traces the block columns of an area with sun light, shadows,
 * soft corner shading, translucent water with sky reflections, falls and distance haze.
 * The blocks come from the same {@link Surface} rules as the game, so the terrain, water and
 * surface blocks are what a new world gets. Vegetation is placed by the game later; here trees
 * are only hinted at by simple crowns (trees=0 leaves them out).
 *
 * <pre>java -cp build/classes/java/main dev.tellus.engine.tools.RenderTool seed=42 x=0 z=0 dist=300 yaw=30 pitch=25</pre>
 * <p>Arguments: seed (engine seed) or world (seed typed into the game, needs Minecraft on the
 * class path), x z (point looked at), dist (camera distance), yaw (direction the camera looks
 * from, degrees, 0 = from the south), pitch (degrees down), fov, w h (image size), area (half
 * size of the drawn area), sun (azimuth), sunup (elevation), out (file).
 */
public final class RenderTool {
    private static final int SEA = EngineSettings.SEA_LEVEL;

    // Linear colours of the materials, by Surface id.
    private static final double[][] MAT = {
            lin(0.47, 0.70, 0.27), // grass
            lin(0.53, 0.38, 0.26), // dirt
            lin(0.86, 0.80, 0.60), // sand
            lin(0.55, 0.52, 0.50), // gravel
            lin(0.50, 0.50, 0.50), // stone
            lin(0.95, 0.97, 1.00), // snow
            lin(0.62, 0.65, 0.71), // clay
            lin(0.25, 0.22, 0.23), // mud
            lin(0.40, 0.50, 0.36), // mossy cobblestone
            lin(0.47, 0.34, 0.24), // coarse dirt
            lin(0.46, 0.46, 0.46), // cobblestone
            lin(0.85, 0.79, 0.61), // sandstone
            lin(0.74, 0.40, 0.13), // red sand
            lin(0.41, 0.30, 0.17), // podzol
            lin(0.55, 0.70, 0.95), // packed ice
            lin(0.53, 0.53, 0.54), // andesite
            lin(0.58, 0.42, 0.36), // granite
            lin(0.72, 0.72, 0.73), // diorite
            lin(0.87, 0.88, 0.86), // calcite
            lin(0.42, 0.43, 0.40), // tuff
            lin(0.60, 0.37, 0.26), // terracotta
            lin(0.63, 0.33, 0.15), // orange
            lin(0.73, 0.52, 0.14), // yellow
            lin(0.82, 0.70, 0.63), // white
            lin(0.53, 0.42, 0.38), // light gray
            lin(0.56, 0.24, 0.18), // red
            lin(0.30, 0.20, 0.14), // brown
            lin(0.36, 0.45, 0.17), // moss
            lin(0.52, 0.38, 0.28), // rooted dirt
            lin(0.55, 0.42, 0.31), // packed mud
            lin(0.29, 0.29, 0.31), // basalt
            lin(0.28, 0.28, 0.30), // smooth basalt
            lin(0.55, 0.25, 0.12), // magma
            lin(1.00, 0.45, 0.08), // lava
            lin(0.30, 0.48, 0.18), // leaves (coloured by biome)
    };
    private static final int LEAVES = 34;
    private static final double[] WATER = lin(0.20, 0.40, 0.78);
    private static final double[] FOAM = lin(0.82, 0.88, 0.95);
    private static final double[] SKY_TOP = lin(0.38, 0.58, 0.92), SKY_HORIZON = lin(0.78, 0.86, 0.95);

    private final int n, x0, z0;
    private final int[] top, fluid, wtop, mat, plant;
    /** Ground under the trees, and the block layers below it. */
    private final int[] ground;
    private final byte[] biome;
    private final Surface.Result[] column;
    private final double[] sun;
    /** Far field: a coarse grid of heights around the area, for the distance. */
    private static final int FAR_CELL = 8;
    private final int fn, fx0, fz0;
    private final float[] farH, farW;
    private final byte[] farB;

    private RenderTool(TerrainEngine e, int cx, int cz, int half, int far, double[] sun, boolean trees) {
        this.sun = sun;
        fn = 2 * (far / FAR_CELL) + 1;
        fx0 = cx - (fn / 2) * FAR_CELL;
        fz0 = cz - (fn / 2) * FAR_CELL;
        farH = new float[fn * fn];
        farW = new float[fn * fn];
        farB = new byte[fn * fn];
        IntStream.range(0, fn).parallel().forEach(j -> {
            TerrainEngine.Column c = new TerrainEngine.Column();
            for (int i = 0; i < fn; i++) {
                e.sample(fx0 + i * FAR_CELL, fz0 + j * FAR_CELL, c);
                farH[j * fn + i] = (float) c.height;
                farW[j * fn + i] = c.waterTop;
                farB[j * fn + i] = (byte) e.biome(fx0 + i * FAR_CELL, fz0 + j * FAR_CELL, c);
            }
        });
        n = 2 * half + 3;
        x0 = cx - half - 1;
        z0 = cz - half - 1;
        double[] h = new double[n * n];
        int[] water = new int[n * n];
        byte[] kind = new byte[n * n];
        boolean[] beach = new boolean[n * n];
        biome = new byte[n * n];
        byte[] country = new byte[n * n];
        IntStream.range(0, n).parallel().forEach(j -> {
            TerrainEngine.Column c = new TerrainEngine.Column();
            for (int i = 0; i < n; i++) {
                e.sample(x0 + i, z0 + j, c);
                int k = j * n + i;
                h[k] = c.height;
                water[k] = c.waterTop;
                kind[k] = Surface.kind(c);
                beach[k] = Surface.isBeach(c);
                biome[k] = (byte) e.biome(x0 + i, z0 + j, c);
                country[k] = (byte) c.country;
            }
        });
        // (Chunk by chunk, as the game does it.)
        for (int j = Math.floorMod(-z0 - 1, 16) + 1; j + 16 < n; j += 16) {
            for (int i = Math.floorMod(-x0 - 1, 16) + 1; i + 16 < n; i += 16) Crumbs.clear(h, water, kind, j * n + i, n);
        }
        top = new int[n * n];
        fluid = new int[n * n];
        wtop = new int[n * n];
        mat = new int[n * n];
        plant = new int[n * n];
        ground = new int[n * n];
        column = new Surface.Result[n * n];
        IntStream.range(0, n).parallel().forEach(j -> {
            for (int i = 0; i < n; i++) {
                Surface.Result r = new Surface.Result();
                int k = j * n + i;
                column[k] = r;
                if (i == 0 || j == 0 || i == n - 1 || j == n - 1) {
                    r.top = top[k] = ground[k] = (int) Math.floor(h[k]);
                    wtop[k] = fluid[k] = Math.max(water[k], top[k]);
                    continue;
                }
                Surface.decide(h, water, null, kind, beach, country, k, n, x0 + i, z0 + j, r);
                top[k] = ground[k] = r.top;
                wtop[k] = Math.max(r.waterTop, r.top);
                fluid[k] = Math.max(wtop[k], r.pour);
                mat[k] = r.topBlock;
                plant[k] = r.plant;
            }
        });
        if (trees) plantTrees();
    }

    /** Simple tree crowns by biome, only to judge how a landscape will look; the game plants its own. */
    private void plantTrees() {
        int cell = 5;
        for (int a = 0; a < n / cell; a++) {
            for (int b = 0; b < n / cell; b++) {
                long r = Hash.cell(0x73EE5L, (x0 + b * cell) / cell, (z0 + a * cell) / cell);
                int i = b * cell + (int) (r & 3), j = a * cell + (int) (r >>> 2 & 3), k = j * n + i;
                if (i < 4 || j < 4 || i > n - 5 || j > n - 5) continue;
                int bi = biome[k], m = mat[k];
                if (Hash.unit(Hash.mix(r)) * 100 > MapColors.trees(bi) * 1.25 || wtop[k] > ground[k]) continue;
                if (m != Surface.GRASS && m != Surface.PODZOL && m != Surface.COARSE && m != Surface.MUD) continue;
                boolean conifer = switch (bi) {
                    case Biomes.TAIGA, Biomes.OLD_SPRUCE, Biomes.OLD_PINE, Biomes.SNOWY_TAIGA, Biomes.MONTANE_FOREST,
                         Biomes.GROVE, Biomes.ALPINE_MEADOW, Biomes.SNOWY_PLAINS -> true;
                    default -> false;
                };
                int tall = (bi == Biomes.OLD_SPRUCE || bi == Biomes.JUNGLE ? 14 : conifer ? 8 : 5) + (int) (r >>> 8 & 3);
                int rad = conifer ? 2 : 3;
                for (int dz = -rad; dz <= rad; dz++) {
                    for (int dx = -rad; dx <= rad; dx++) {
                        double d = Math.sqrt(dx * dx + dz * dz);
                        if (d > rad + 0.3) continue;
                        int q = k + dz * n + dx;
                        int y = ground[k] + (conifer ? (int) (tall * (1 - d / (rad + 0.9))) : tall - (int) (d * d * 0.35));
                        if (y > top[q] && y > ground[q] + 1 && wtop[q] <= ground[q]) {
                            top[q] = y;
                            wtop[q] = fluid[q] = y;
                            mat[q] = LEAVES;
                            biome[q] = (byte) bi;
                        }
                    }
                }
            }
        }
    }

    public static void main(String[] args) throws IOException {
        long seed = 42;
        int cx = 0, cz = 0, w = 1920, hgt = 1080, area = 700, far = 6000;
        double dist = 320, yaw = 30, pitch = 28, fov = 60, sunAz = 135, sunUp = 38;
        String out = "render.png";
        boolean trees = true;
        for (String a : args) {
            String[] kv = a.split("=", 2);
            if (kv.length != 2) continue;
            switch (kv[0]) {
                case "seed" -> seed = Long.parseLong(kv[1]);
                case "world" -> seed = dev.tellus.world.EngineSeed.of(Long.parseLong(kv[1]));
                case "x" -> cx = Integer.parseInt(kv[1]);
                case "z" -> cz = Integer.parseInt(kv[1]);
                case "dist" -> dist = Double.parseDouble(kv[1]);
                case "yaw" -> yaw = Double.parseDouble(kv[1]);
                case "pitch" -> pitch = Double.parseDouble(kv[1]);
                case "fov" -> fov = Double.parseDouble(kv[1]);
                case "w" -> w = Integer.parseInt(kv[1]);
                case "h" -> hgt = Integer.parseInt(kv[1]);
                case "area" -> area = Integer.parseInt(kv[1]);
                case "far" -> far = Integer.parseInt(kv[1]);
                case "sun" -> sunAz = Double.parseDouble(kv[1]);
                case "sunup" -> sunUp = Double.parseDouble(kv[1]);
                case "trees" -> trees = !kv[1].equals("0");
                case "out" -> out = kv[1];
                default -> System.err.println("unknown argument: " + kv[0]);
            }
        }
        long t0 = System.nanoTime();
        TerrainEngine engine = new TerrainEngine(seed, EngineSettings.defaults());
        double sa = Math.toRadians(sunAz), su = Math.toRadians(sunUp);
        double[] sun = {Math.cos(su) * Math.sin(sa), Math.sin(su), -Math.cos(su) * Math.cos(sa)};
        RenderTool r = new RenderTool(engine, cx, cz, area, far, sun, trees);
        long t1 = System.nanoTime();

        // Camera: dist blocks from the target, looking at it from the yaw direction, pitched down.
        int ck = (cz - r.z0) * r.n + (cx - r.x0);
        double ty = Math.max(r.top[ck], r.wtop[ck]) + 1;
        double yr = Math.toRadians(yaw), pr = Math.toRadians(pitch);
        double[] fwd = {-Math.sin(yr) * Math.cos(pr), -Math.sin(pr), -Math.cos(yr) * Math.cos(pr)};
        // yaw 0: camera south of the target (larger z), looking north (-z).
        fwd[2] = -Math.cos(yr) * Math.cos(pr);
        double[] cam = {cx + 0.5 - fwd[0] * dist, ty - fwd[1] * dist, cz + 0.5 - fwd[2] * dist};
        // A camera inside a hill is lifted above it and turned back to the target.
        int ci = (int) Math.floor(cam[0]) - r.x0, cj = (int) Math.floor(cam[2]) - r.z0;
        if (ci >= 0 && cj >= 0 && ci < r.n && cj < r.n) {
            int k = cj * r.n + ci;
            double floor = Math.max(r.top[k], r.fluid[k]) + 12;
            if (cam[1] < floor) {
                cam[1] = floor;
                double[] to = norm(new double[]{cx + 0.5 - cam[0], ty - cam[1], cz + 0.5 - cam[2]});
                System.arraycopy(to, 0, fwd, 0, 3);
                System.out.println("camera lifted to y " + (int) floor);
            }
        }
        double[] right = norm(new double[]{-fwd[2], 0, fwd[0]});
        double[] up = cross(right, fwd);
        double scale = Math.tan(Math.toRadians(fov) / 2);
        final int W = w, H = hgt;
        int[] rgb = new int[W * H];
        IntStream.range(0, H).parallel().forEach(py -> {
            for (int px = 0; px < W; px++) {
                double[] acc = new double[3];
                // 2x2 samples per pixel against jagged block edges.
                for (int s = 0; s < 4; s++) {
                    double sx = (px + 0.25 + 0.5 * (s & 1)) / W * 2 - 1, sy = 1 - (py + 0.25 + 0.5 * (s >> 1)) / H * 2;
                    double u = sx * scale * W / H, v = sy * scale;
                    double[] d = norm(new double[]{fwd[0] + u * right[0] + v * up[0], fwd[1] + u * right[1] + v * up[1],
                            fwd[2] + u * right[2] + v * up[2]});
                    double[] c = r.trace(cam, d, 0);
                    acc[0] += c[0];
                    acc[1] += c[1];
                    acc[2] += c[2];
                }
                rgb[py * W + px] = toRgb(acc[0] / 4, acc[1] / 4, acc[2] / 4);
            }
        });
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        img.setRGB(0, 0, W, H, rgb, 0, W);
        File f = new File(out);
        if (f.getParentFile() != null) f.getParentFile().mkdirs();
        ImageIO.write(img, "png", f);
        long t2 = System.nanoTime();
        System.out.printf("terrain %.1f s, render %.1f s, written to %s%n", (t1 - t0) / 1e9, (t2 - t1) / 1e9, f.getAbsolutePath());
    }

    // ------------------------------------------------------------------ tracing

    /** Result of marching a ray: what it hit first. */
    private static final class Hit {
        int kind; // 0 nothing, 1 block, 2 water surface, 3 falling water
        double t;
        int cell, normal; // normal: 0 up, 1 -x, 2 +x, 3 -z, 4 +z
        double x, y, z;
    }

    private static final int NONE = 0, BLOCK = 1, WATER_TOP = 2, FALL = 3;

    /**
     * Marches the ray o + t d over the columns (2D DDA). With ignoreWater the ray passes water
     * (used under the water surface and for shadows).
     */
    private Hit march(double[] o, double[] d, boolean ignoreWater, double maxT) {
        Hit hit = new Hit();
        double gx = o[0] - x0, gz = o[2] - z0;
        // Clip the ray to the grid (inside the 1-column border).
        double tMin = 0, tMax = maxT;
        double[] lo = {1, 1}, hi = {n - 1, n - 1};
        double[] p = {gx, gz}, dir = {d[0], d[2]};
        for (int a = 0; a < 2; a++) {
            if (Math.abs(dir[a]) < 1e-12) {
                if (p[a] < lo[a] || p[a] > hi[a]) return hit;
            } else {
                double t1 = (lo[a] - p[a]) / dir[a], t2 = (hi[a] - p[a]) / dir[a];
                tMin = Math.max(tMin, Math.min(t1, t2));
                tMax = Math.min(tMax, Math.max(t1, t2));
            }
        }
        if (tMin >= tMax) return hit;
        double t = tMin + 1e-7;
        int i = (int) Math.floor(gx + d[0] * t), j = (int) Math.floor(gz + d[2] * t);
        int stepI = d[0] > 0 ? 1 : -1, stepJ = d[2] > 0 ? 1 : -1;
        double nextI = d[0] == 0 ? Double.MAX_VALUE : ((d[0] > 0 ? i + 1 : i) - gx) / d[0];
        double nextJ = d[2] == 0 ? Double.MAX_VALUE : ((d[2] > 0 ? j + 1 : j) - gz) / d[2];
        double dI = d[0] == 0 ? Double.MAX_VALUE : Math.abs(1 / d[0]), dJ = d[2] == 0 ? Double.MAX_VALUE : Math.abs(1 / d[2]);
        int enterNormal = -1; // face through which the ray entered the current cell
        // Entering at the edge of the grid: no side face there.
        while (t < tMax && i >= 1 && j >= 1 && i < n - 1 && j < n - 1) {
            int k = j * n + i;
            double tExit = Math.min(Math.min(nextI, nextJ), tMax);
            double yIn = o[1] + d[1] * t, yOut = o[1] + d[1] * tExit;
            double solid = top[k] + 1;
            if (!ignoreWater && fluid[k] > top[k]) {
                double fallTop = fluid[k] + 1, still = wtop[k] + 0.9;
                // Falling water: a curtain from the pool up to the lip, entered through a side.
                if (fluid[k] > wtop[k] && yIn <= fallTop && yIn > still && enterNormal >= 1) {
                    return set(hit, FALL, t, k, enterNormal, o, d);
                }
                if (yIn <= still && yIn > solid && enterNormal >= 1) {
                    return set(hit, WATER_TOP, t, k, enterNormal, o, d);
                }
                if (yIn > still && yOut <= still && d[1] < 0) {
                    return set(hit, WATER_TOP, (still - o[1]) / d[1], k, 0, o, d);
                }
            }
            if (yIn <= solid && enterNormal >= 1) return set(hit, BLOCK, t, k, enterNormal, o, d);
            if (yIn > solid && yOut <= solid && d[1] < 0) return set(hit, BLOCK, (solid - o[1]) / d[1], k, 0, o, d);
            if (nextI < nextJ) {
                t = nextI;
                nextI += dI;
                i += stepI;
                enterNormal = stepI > 0 ? 1 : 2;
            } else {
                t = nextJ;
                nextJ += dJ;
                j += stepJ;
                enterNormal = stepJ > 0 ? 3 : 4;
            }
        }
        return hit;
    }

    private Hit set(Hit h, int kind, double t, int k, int normal, double[] o, double[] d) {
        h.kind = kind;
        h.t = t;
        h.cell = k;
        h.normal = normal;
        h.x = o[0] + d[0] * t;
        h.y = o[1] + d[1] * t;
        h.z = o[2] + d[2] * t;
        return h;
    }

    private double[] trace(double[] o, double[] d, int depth) {
        Hit h = march(o, d, false, 5000);
        if (h.kind == NONE) return depth == 0 ? far(o, d) : sky(d);
        double[] c;
        if (h.kind == BLOCK) {
            c = shadeBlock(h);
        } else if (h.kind == FALL) {
            double[] n = normalOf(h.normal);
            double light = 0.55 + 0.45 * Math.max(0, dot(n, sun));
            double streak = 0.85 + 0.15 * Hash.unit(Hash.cell(77, (int) Math.floor(h.x * 4 + h.z * 4), (int) Math.floor(h.y * 0.5)));
            c = new double[]{FOAM[0] * light * streak, FOAM[1] * light * streak, FOAM[2] * light * streak};
        } else {
            c = shadeWater(h, d, depth);
        }
        return haze(c, h.t, d);
    }

    private double[] shadeBlock(Hit h) {
        int k = h.cell;
        int i = k % n, j = k / n;
        int wx = x0 + i, wz = z0 + j;
        int by = h.normal == 0 ? top[k] : (int) Math.floor(h.y - 1e-6);
        double fy = h.y - Math.floor(h.y);
        // Which block of the column, and its material.
        int m;
        boolean grassSide = false;
        if (mat[k] == LEAVES && by > ground[k]) {
            m = LEAVES;
        } else if (by >= ground[k]) {
            m = mat[k] == LEAVES ? column[k].topBlock : mat[k];
            if (h.normal != 0 && m == Surface.GRASS) {
                grassSide = true;
                // The grass hangs over the top of the side, raggedly.
                double fringe = 0.78 - 0.12 * Hash.unit(Hash.cell(91, (int) Math.floor((h.x + h.z) * 16), by));
                m = fy > fringe ? Surface.GRASS : Surface.DIRT;
            }
        } else {
            m = Surface.below(column[k], wx, wz, by);
        }
        double[] grass = grassColour(biome[k]);
        double[] base = m == Surface.GRASS ? grass : m == LEAVES ? leafColour(biome[k]) : MAT[m];
        // Snow lying on the ground (and on the trees) of cold biomes.
        if (h.normal == 0 && Biomes.snowy(biome[k]) && wtop[k] <= top[k]) {
            base = m == LEAVES ? blend(base, MAT[Surface.SNOW], 0.45) : slopeOf(k) > 1.3 ? base : MAT[Surface.SNOW];
        }
        if (h.normal == 0 && by == top[k] && plant[k] != Surface.NO_PLANT) {
            // Water plants on the bed, seen from above as green tufts.
            double tuft = Hash.unit(Hash.cell(33, (int) Math.floor(h.x * 4), (int) Math.floor(h.z * 4)));
            double g = tuft < 0.6 ? 0.8 : 0.2;
            base = new double[]{base[0] * (1 - g) + 0.04 * g, base[1] * (1 - g) + 0.20 * g, base[2] * (1 - g) + 0.03 * g};
        }
        if (grassSide && m == Surface.DIRT && h.t > 120) {
            // From afar a grassy slope reads green: blend the dirt sides towards the grass.
            double g = Math.min(0.6, (h.t - 120) / 400);
            base = new double[]{MAT[Surface.DIRT][0] * (1 - g) + grass[0] * g * 0.8,
                    MAT[Surface.DIRT][1] * (1 - g) + grass[1] * g * 0.8,
                    MAT[Surface.DIRT][2] * (1 - g) + grass[2] * g * 0.8};
        }
        // Texture: per-block tint and 16x16 texels, like block textures.
        double u, v;
        if (h.normal == 0) {
            u = h.x;
            v = h.z;
        } else if (h.normal <= 2) {
            u = h.z;
            v = h.y;
        } else {
            u = h.x;
            v = h.y;
        }
        int tu = (int) Math.floor(u * 16), tv = (int) Math.floor(v * 16);
        // Far away the texels blur together (as mipmaps do in the game).
        double sharp = Math.max(0, 1 - h.t / 250);
        double texel = 1 + 0.28 * sharp * (Hash.unit(Hash.cell(m * 131 + 7, tu, tv)) - 0.5);
        double tint = 0.93 + 0.14 * Hash.unit(Hash.cell(5, wx, wz));
        if (m == Surface.GRASS) {
            // Large soft patches of lighter and darker grass, as biome blending gives.
            double patch = 0.5 + 0.5 * Math.sin(wx * 0.05 + Math.sin(wz * 0.031) * 3) * Math.cos(wz * 0.043);
            tint *= 0.9 + 0.2 * patch;
        }
        double[] nrm = normalOf(h.normal);
        double[] p = {h.x + nrm[0] * 1e-4, h.y + nrm[1] * 1e-4, h.z + nrm[2] * 1e-4};
        double ndl = Math.max(0, dot(nrm, sun));
        double shadow = ndl > 0 ? shadow(p) : 0;
        double ao = ao(h, k);
        // Minecraft-like face brightness plus sun and sky light.
        double face = h.normal == 0 ? 1.0 : h.normal <= 2 ? 0.8 : 0.7;
        double sky = 0.34 * face * ao, direct = 1.15 * ndl * shadow;
        double f = texel * tint;
        double[] skyCol = {0.80, 0.88, 1.05}, sunCol = {1.05, 0.98, 0.88};
        return new double[]{base[0] * f * (sky * skyCol[0] + direct * sunCol[0]), base[1] * f * (sky * skyCol[1] + direct * sunCol[1]),
                base[2] * f * (sky * skyCol[2] + direct * sunCol[2])};
    }

    private static final double[][] GRASS_OF = new double[Biomes.count()][], LEAF_OF = new double[Biomes.count()][];

    static {
        for (int b = 0; b < GRASS_OF.length; b++) {
            GRASS_OF[b] = lin(MapColors.ground(b));
            LEAF_OF[b] = lin(MapColors.leaves(b));
        }
    }

    private static double[] grassColour(int b) {
        return GRASS_OF[b];
    }

    private static double[] leafColour(int b) {
        return LEAF_OF[b];
    }

    private static double[] lin(int rgb) {
        return lin((rgb >> 16 & 255) / 255.0, (rgb >> 8 & 255) / 255.0, (rgb & 255) / 255.0);
    }

    private static double[] blend(double[] a, double[] b, double t) {
        return new double[]{a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, a[2] + (b[2] - a[2]) * t};
    }

    private double slopeOf(int k) {
        return 0.5 * Math.max(Math.abs(ground[k + 1] - ground[k - 1]), Math.abs(ground[k + n] - ground[k - n]));
    }

    /** Soft shading in corners: darker next to higher neighbours (like smooth lighting). */
    private double ao(Hit h, int k) {
        double fx = h.x - Math.floor(h.x), fz = h.z - Math.floor(h.z);
        if (h.normal == 0) {
            int t = top[k];
            double occ = 0;
            occ += (top[k + 1] > t ? 1 : 0) * fx * fx;
            occ += (top[k - 1] > t ? 1 : 0) * (1 - fx) * (1 - fx);
            occ += (top[k + n] > t ? 1 : 0) * fz * fz;
            occ += (top[k - n] > t ? 1 : 0) * (1 - fz) * (1 - fz);
            return 1 - 0.35 * Math.min(1, occ);
        }
        // Side faces: darker down where the face meets the ground in front of it.
        int front = h.normal == 1 ? k - 1 : h.normal == 2 ? k + 1 : h.normal == 3 ? k - n : k + n;
        double above = h.y - (top[front] + 1);
        return 1 - 0.35 * Math.exp(-Math.max(0, above) * 1.5);
    }

    private double shadow(double[] p) {
        Hit h = march(p, sun, true, 400);
        return h.kind == NONE ? 1 : 0;
    }

    private double[] shadeWater(Hit h, double[] d, int depth) {
        int k = h.cell;
        double[] nrm = normalOf(h.normal);
        // Small ripples on the surface.
        if (h.normal == 0) {
            double wx = h.x, wz = h.z;
            nrm = norm(new double[]{0.03 * Math.sin(wx * 1.7 + wz * 0.6), 1, 0.03 * Math.sin(wz * 1.9 - wx * 0.4)});
        }
        double cos = Math.max(0, -dot(d, nrm));
        double fresnel = 0.02 + 0.98 * Math.pow(1 - cos, 5);
        // Reflection: the sky (and the sun's glint); a second bounce off nearby land for steep views.
        double[] rd = {d[0] - 2 * dot(d, nrm) * nrm[0], d[1] - 2 * dot(d, nrm) * nrm[1], d[2] - 2 * dot(d, nrm) * nrm[2]};
        double[] refl;
        if (depth == 0 && rd[1] < 0.35) {
            double[] ro = {h.x, h.y + 0.01, h.z};
            Hit rh = march(ro, rd, true, 600);
            refl = rh.kind == NONE ? sky(rd) : haze(shadeBlock(rh), rh.t, rd);
        } else {
            refl = sky(rd);
        }
        double spec = Math.pow(Math.max(0, dot(rd, sun)), 400) * 6 * shadow(new double[]{h.x, h.y + 0.01, h.z});
        // Under the surface: the bed, dimmed and tinted by the water it is seen through.
        double[] o = {h.x, h.y - 0.01, h.z};
        Hit bed = march(o, d, true, 300);
        double through = bed.kind == NONE ? 60 : bed.t;
        double[] bedCol = bed.kind == NONE ? WATER : shadeBlock(bed);
        // Like the game's water: a blue tint over whatever is under it, thicker with depth.
        double[] absorb = {0.35, 0.16, 0.08};
        double[] under = new double[3];
        double light = 0.35 + 0.75 * Math.max(0, sun[1]);
        for (int c = 0; c < 3; c++) {
            double tr = Math.exp(-absorb[c] * through) * 0.55;
            under[c] = bedCol[c] * tr + WATER[c] * light * (1 - tr);
        }
        if (fluid[k] > wtop[k] && h.normal != 0) {
            fresnel = 0.3; // rapids: rough water
        }
        return new double[]{under[0] * (1 - fresnel) + refl[0] * fresnel + spec, under[1] * (1 - fresnel) + refl[1] * fresnel + spec,
                under[2] * (1 - fresnel) + refl[2] * fresnel + spec};
    }

    /**
     * Beyond the area: march the coarse far grid (heights between its points blend linearly)
     * and shade it simply: grass, rock on steep ground, snow up high, water.
     */
    private double[] far(double[] o, double[] d) {
        double step = 4, t = 0;
        double limit = (fn / 2.0) * FAR_CELL * 1.5;
        while (t < limit) {
            t += step;
            step = Math.min(24, step * 1.02);
            double x = o[0] + d[0] * t, y = o[1] + d[1] * t, z = o[2] + d[2] * t;
            double gx = (x - fx0) / FAR_CELL, gz = (z - fz0) / FAR_CELL;
            if (gx < 0 || gz < 0 || gx >= fn - 1 || gz >= fn - 1) {
                if (y < SEA) return haze(WATER, t, d);
                continue;
            }
            double ground = farSample(farH, gx, gz), water = farSample(farW, gx, gz);
            double surf = Math.max(ground + 1, water + 0.9);
            if (y > surf) continue;
            // Inside the area the fine grid already answered; only count hits outside it.
            double ix = x - x0, iz = z - z0;
            if (ix >= 1 && iz >= 1 && ix < n - 1 && iz < n - 1) continue;
            double[] c;
            if (water + 0.9 > ground + 1) {
                double[] sk = sky(new double[]{d[0], -d[1], d[2]});
                c = new double[]{WATER[0] * 0.45 + sk[0] * 0.3, WATER[1] * 0.45 + sk[1] * 0.3, WATER[2] * 0.45 + sk[2] * 0.3};
            } else {
                double hx = farSample(farH, gx + 0.5, gz) - farSample(farH, gx - 0.5, gz);
                double hz = farSample(farH, gx, gz + 0.5) - farSample(farH, gx, gz - 0.5);
                double[] nrm = norm(new double[]{-hx / FAR_CELL, 1, -hz / FAR_CELL});
                double slope = Math.sqrt(hx * hx + hz * hz) / FAR_CELL;
                int fb = farB[Math.min(fn - 1, (int) Math.round(gz)) * fn + Math.min(fn - 1, (int) Math.round(gx))];
                double[] base = slope > 1.15 ? fb == Biomes.BADLANDS || fb == Biomes.WOODED_BADLANDS ? MAT[Surface.TERRACOTTA]
                        : fb == Biomes.DESERT ? MAT[Surface.SANDSTONE] : MAT[Surface.STONE]
                        : fb == Biomes.RIVER || fb >= Biomes.OCEAN ? grassColour(Biomes.PLAINS)
                        : blend(grassColour(fb), leafColour(fb), MapColors.trees(fb) / 100.0);
                double light = 0.34 + 1.15 * Math.max(0, dot(nrm, sun)) * 0.8;
                c = new double[]{base[0] * light, base[1] * light, base[2] * light};
            }
            return haze(c, t, d);
        }
        return sky(d);
    }

    private double farSample(float[] a, double gx, double gz) {
        int i = (int) Math.floor(gx), j = (int) Math.floor(gz);
        i = Math.max(0, Math.min(fn - 2, i));
        j = Math.max(0, Math.min(fn - 2, j));
        double fx = gx - i, fz = gz - j;
        double a0 = a[j * fn + i] * (1 - fx) + a[j * fn + i + 1] * fx;
        double a1 = a[(j + 1) * fn + i] * (1 - fx) + a[(j + 1) * fn + i + 1] * fx;
        return a0 * (1 - fz) + a1 * fz;
    }

    private double[] sky(double[] d) {
        double up = Math.max(0, d[1]);
        double tt = Math.pow(up, 0.6);
        double[] c = new double[3];
        for (int i = 0; i < 3; i++) c[i] = SKY_HORIZON[i] * (1 - tt) + SKY_TOP[i] * tt;
        double s = Math.max(0, dot(d, sun));
        double glow = Math.pow(s, 8) * 0.25 + Math.pow(s, 2000) * 30;
        c[0] += glow * 1.0;
        c[1] += glow * 0.9;
        c[2] += glow * 0.7;
        if (d[1] < 0) {
            // Below the horizon beyond the drawn area: hazy distance.
            for (int i = 0; i < 3; i++) c[i] = SKY_HORIZON[i] * 0.92;
        }
        return c;
    }

    /** Aerial perspective: far things fade into the haze of the horizon. */
    private double[] haze(double[] c, double t, double[] d) {
        double f = 1 - Math.exp(-t / 3200);
        f = f * f * 0.8 + 0.08 * (1 - Math.exp(-t / 500));
        double[] s = sky(new double[]{d[0], Math.max(0.02, d[1] * 0.2), d[2]});
        return new double[]{c[0] * (1 - f) + s[0] * f, c[1] * (1 - f) + s[1] * f, c[2] * (1 - f) + s[2] * f};
    }

    // ------------------------------------------------------------------ math

    private static double[] normalOf(int n) {
        return switch (n) {
            case 0 -> new double[]{0, 1, 0};
            case 1 -> new double[]{-1, 0, 0};
            case 2 -> new double[]{1, 0, 0};
            case 3 -> new double[]{0, 0, -1};
            default -> new double[]{0, 0, 1};
        };
    }

    private static double[] lin(double r, double g, double b) {
        return new double[]{Math.pow(r, 2.2), Math.pow(g, 2.2), Math.pow(b, 2.2)};
    }

    private static int toRgb(double r, double g, double b) {
        return (enc(r) << 16) | (enc(g) << 8) | enc(b);
    }

    private static int enc(double v) {
        // Gentle filmic curve, then sRGB gamma.
        v = v / (1 + 0.35 * v) * 1.2;
        return (int) Math.max(0, Math.min(255, Math.round(Math.pow(Math.max(0, v), 1 / 2.2) * 255)));
    }

    private static double dot(double[] a, double[] b) {
        return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
    }

    private static double[] norm(double[] a) {
        double l = Math.sqrt(dot(a, a));
        return new double[]{a[0] / l, a[1] / l, a[2] / l};
    }

    private static double[] cross(double[] a, double[] b) {
        return new double[]{a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
    }
}
