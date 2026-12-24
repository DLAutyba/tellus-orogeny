package dev.tellus.engine.tools;

import dev.tellus.engine.Biomes;
import dev.tellus.engine.EngineSettings;
import dev.tellus.engine.Hash;
import dev.tellus.engine.Surface;
import dev.tellus.engine.TerrainEngine;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.stream.IntStream;

/**
 * Large pictures of a world: a map as seen from a satellite (natural colours, sun with cast
 * shadows, sea depth, rivers as wide as they are), and views from the air over the same ground.
 *
 * <pre>java -Xmx6G -cp build/classes/java/main dev.tellus.engine.tools.WorldTool seed=42 x=0 z=0 size=8192 scale=4.5 out=map.jpg</pre>
 * <p>Arguments: seed (engine seed), x z (centre), size (samples along each side), scale (blocks per
 * sample), out (the map; none: no map), view=file,camX,camY,camZ,yaw,pitch,fov,w,h (yaw and pitch as
 * in the game; may be repeated).
 */
public final class WorldTool {
    private static final int SEA = EngineSettings.SEA_LEVEL;
    private final int n;
    private final double scale, x0, z0;
    private final float[] h;
    /** Lit colours, linear, per sample. */
    private final float[] r, g, b;
    private final boolean[] water;

    public static void main(String[] args) throws IOException {
        long seed = 42;
        double x = 0, z = 0, scale = 4.5;
        int size = 4096;
        String out = "map.jpg";
        java.util.List<String> views = new java.util.ArrayList<>();
        for (String a : args) {
            String[] kv = a.split("=", 2);
            if (kv.length != 2) continue;
            switch (kv[0]) {
                case "seed" -> seed = Long.parseLong(kv[1]);
                case "x" -> x = Double.parseDouble(kv[1]);
                case "z" -> z = Double.parseDouble(kv[1]);
                case "size" -> size = Integer.parseInt(kv[1]);
                case "scale" -> scale = Double.parseDouble(kv[1]);
                case "out" -> out = kv[1];
                case "view" -> views.add(kv[1]);
                default -> System.err.println("Unknown argument " + kv[0]);
            }
        }
        WorldTool t = new WorldTool(new TerrainEngine(seed, EngineSettings.defaults()), x, z, size, scale);
        if (!out.equals("none")) t.map(new File(out));
        for (String v : views) t.view(v.split(","));
    }

    private WorldTool(TerrainEngine engine, double cx, double cz, int n, double scale) {
        this.n = n;
        this.scale = scale;
        x0 = cx - n * scale / 2;
        z0 = cz - n * scale / 2;
        h = new float[n * n];
        r = new float[n * n];
        g = new float[n * n];
        b = new float[n * n];
        water = new boolean[n * n];
        float[] depth = new float[n * n], temp = new float[n * n];
        byte[] biome = new byte[n * n];
        boolean[] beach = new boolean[n * n], ash = new boolean[n * n], lava = new boolean[n * n];
        IntStream.range(0, n).parallel().forEach(j -> {
            TerrainEngine.Column c = new TerrainEngine.Column();
            for (int i = 0; i < n; i++) {
                int k = j * n + i, x = (int) Math.floor(x0 + (i + 0.5) * scale), z = (int) Math.floor(z0 + (j + 0.5) * scale);
                engine.sample(x, z, c);
                boolean wet = c.waterTop > Math.floor(c.height);
                water[k] = wet;
                h[k] = (float) (wet ? c.waterTop + 0.9 : c.height);
                depth[k] = wet ? (float) (c.waterTop + 1 - c.height) : 0;
                biome[k] = (byte) engine.biome(x, z, c);
                temp[k] = (float) c.temperature;
                ash[k] = c.ash && !wet;
                lava[k] = c.lava && !wet;
                beach[k] = !wet && (Surface.isBeach(c) || Surface.kind(c) == Surface.SHORE || Surface.kind(c) == Surface.DRY_BED);
            }
        });
        // Rivers narrower than a sample still show, fainter.
        float[] stream = new float[n * n];
        double x1 = x0 + n * scale, z1 = z0 + n * scale;
        engine.forEachRiver((int) x0, (int) z0, (int) x1, (int) z1, (ax, az, bx, bz, w, dry) -> {
            if (dry || w <= 0.5) return;
            double len = Math.hypot(bx - ax, bz - az), cover = Math.min(1, 1.5 * w / scale);
            for (double t = 0; t <= len; t += scale * 0.5) {
                double f = len == 0 ? 0 : t / len;
                int i = (int) Math.floor((ax + (bx - ax) * f - x0) / scale), j = (int) Math.floor((az + (bz - az) * f - z0) / scale);
                if (i < 0 || j < 0 || i >= n || j >= n) continue;
                stream[j * n + i] = Math.max(stream[j * n + i], (float) cover);
            }
        });
        float[] small = blur(h, Math.max(1, (int) (30 / scale))), large = blur(h, Math.max(2, (int) (220 / scale)));
        // Sun from the north-west, 38 degrees up.
        double el = Math.toRadians(38), ux = -Math.sqrt(0.5), uz = -Math.sqrt(0.5), sy = Math.sin(el), sh = Math.cos(el), rise = Math.tan(el);
        IntStream.range(0, n).parallel().forEach(j -> {
            double[] col = new double[3];
            TerrainEngine.Column c = new TerrainEngine.Column();
            for (int i = 0; i < n; i++) {
                int k = j * n + i;
                int il = Math.max(0, i - 1), ir = Math.min(n - 1, i + 1), ju = Math.max(0, j - 1), jd = Math.min(n - 1, j + 1);
                double gx = (h[j * n + ir] - h[j * n + il]) / ((ir - il) * scale), gz = (h[jd * n + i] - h[ju * n + i]) / ((jd - ju) * scale);
                double slope = Math.hypot(gx, gz);
                int wx = (int) (x0 + i * scale), wz = (int) (z0 + j * scale);
                double grain = Hash.unit(Hash.cell(0x51A7L, wx, wz));
                double patch = wave(0x51A8L, wx / 160.0, wz / 160.0) * 0.6 + wave(0x51A9L, wx / 37.0, wz / 37.0) * 0.4;
                if (water[k]) sea(depth[k], temp[k], patch, h[k] > SEA + 1, col);
                else land(snowed(engine, biome[k] & 255, wx, wz, h[k], gz, slope, c), slope, h[k], beach[k], grain, patch, wave(0x51AAL, wx / 700.0, wz / 700.0), col);
                if (ash[k] && (slope > 1 || !Biomes.snowy(biome[k] & 255))) mix(col, 0.075, 0.07, 0.072, 0.65 + 0.3 * patch);
                if (lava[k]) mix(col, 1.4, 0.35, 0.04, 1);
                if (stream[k] > 0 && !water[k]) mix(col, 0.045, 0.10, 0.15, stream[k] * 0.85);
                // Light: sun on the slope, shadows of the mountains, light of the sky in the open.
                double nl = 1 / Math.sqrt(1 + gx * gx + gz * gz);
                double sun = water[k] ? sy : Math.max(0, (-gx * ux * sh - gz * uz * sh + sy) * nl);
                double lit = 1;
                for (double t = 1.5, step = 1; t * scale < 900; t += step, step = Math.min(6, step * 1.06)) {
                    int pi = (int) (i + ux * t), pj = (int) (j + uz * t);
                    if (pi < 0 || pj < 0 || pi >= n || pj >= n) break;
                    double over = h[k] + 0.6 + t * scale * rise - h[pj * n + pi];
                    if (over > 640) break;
                    lit = Math.min(lit, 0.5 + over / (0.05 * t * scale + 1.5));
                    if (lit <= 0) break;
                }
                sun *= clamp(lit);
                double open = clamp(0.86 + (h[k] - small[k]) * 0.022 + (h[k] - large[k]) * 0.0032);
                double sr = 1.72 * sun + 0.27 * open, sg = 1.63 * sun + 0.32 * open, sb = 1.46 * sun + 0.43 * open;
                r[k] = (float) (col[0] * sr);
                g[k] = (float) (col[1] * sg);
                b[k] = (float) (col[2] * sb);
            }
        });
    }

    /** The biome, or a snowy one like it where a patch of snow lies. */
    private static int snowed(TerrainEngine engine, int biome, int x, int z, double y, double south, double slope, TerrainEngine.Column c) {
        if (Biomes.snowy(biome) || engine.snow(x, z, y, south, 0, slope, c) != TerrainEngine.PATCH_OF_SNOW) return biome;
        return MapColors.trees(biome) > 30 ? Biomes.SNOWY_TAIGA : Biomes.SNOWY_PLAINS;
    }

    /** Sea and lakes by depth: turquoise shallows (greyer in the cold), then deep blue. */
    private static void sea(double d, double temp, double patch, boolean fresh, double[] c) {
        double warm = clamp((temp - 2) / 18);
        double s = Math.exp(-d / (fresh ? 3.5 : 7)), m = Math.exp(-d / (fresh ? 14 : 34));
        double sr = 0.09 + 0.05 * warm, sg = 0.20 + 0.17 * warm, sb = 0.24 + 0.13 * warm;
        double mr = 0.022, mg = 0.085 + 0.03 * warm, mb = 0.15 + 0.03 * warm;
        double dr = 0.008, dg = 0.026, db = 0.068;
        double k = 0.94 + 0.12 * patch;
        c[0] = (dr + (mr - dr) * m + (sr - mr) * s) * k;
        c[1] = (dg + (mg - dg) * m + (sg - mg) * s) * k;
        c[2] = (db + (mb - db) * m + (sb - mb) * s) * k;
    }

    private static void land(int biome, double slope, double y, boolean beach, double grain, double patch, double region, double[] c) {
        int ground = MapColors.ground(biome), leaves = MapColors.leaves(biome);
        double[] soil = lin(ground), crown = lin(leaves);
        // Ground from above is browner than a block of grass; crowns are dark, with gaps.
        boolean snow = Biomes.snowy(biome);
        if (!snow) {
            double grey = 0.3 * soil[0] + 0.6 * soil[1] + 0.1 * soil[2];
            for (int q = 0; q < 3; q++) soil[q] = 0.88 * (0.55 * soil[q] + 0.45 * grey * (q == 0 ? 1.12 : q == 1 ? 1.0 : 0.55));
        }
        double tone = 0.72 + 0.36 * patch + 0.12 * (grain - 0.5);
        for (int q = 0; q < 3; q++) c[q] = soil[q] * (snow ? 0.9 + 0.1 * tone : tone);
        double trees = MapColors.trees(biome) / 100.0;
        double cover = clamp((trees * 1.5 - 0.15 + 0.7 * (patch - 0.5)) * (1 - smooth(0.9, 1.6, slope)));
        if (trees > 0) {
            double k = (0.42 + 0.34 * grain) * (snow ? 1.15 : 1);
            mix(c, crown[0] * k, crown[1] * k, crown[2] * k * 0.9, cover * (grain < 0.12 ? 0.55 : 0.94));
        }
        // Bare rock where it is steep, and high up.
        double rock = smooth(0.85, 1.45, slope + 0.35 * (patch - 0.5));
        double warm = smooth(0.45, 0.7, region);
        if (rock > 0) mix(c, 0.20 + 0.07 * warm, 0.19 + 0.02 * warm, 0.175 - 0.01 * warm, rock * (snow ? 0.8 : 0.9) * (0.8 + 0.2 * grain));
        if (beach && !snow) mix(c, 0.56, 0.48, 0.34, 0.85);
    }

    private void map(File out) throws IOException {
        BufferedImage img = new BufferedImage(n, n, BufferedImage.TYPE_INT_RGB);
        IntStream.range(0, n).parallel().forEach(j -> {
            int[] row = new int[n];
            for (int i = 0; i < n; i++) row[i] = tone(r[j * n + i], g[j * n + i], b[j * n + i]);
            synchronized (img) {
                img.setRGB(0, j, n, 1, row, 0, n);
            }
        });
        write(img, out);
    }

    /** A view from the air: rays over the height field, haze with distance, the sky mirrored in water. */
    private void view(String[] a) throws IOException {
        double cx = Double.parseDouble(a[1]), cy = Double.parseDouble(a[2]), cz = Double.parseDouble(a[3]);
        double yaw = Math.toRadians(Double.parseDouble(a[4])), pitch = Math.toRadians(Double.parseDouble(a[5]));
        double fov = Math.tan(Math.toRadians(Double.parseDouble(a[6])) / 2);
        int w = Integer.parseInt(a[7]), ht = Integer.parseInt(a[8]);
        double fx = -Math.sin(yaw) * Math.cos(pitch), fy = -Math.sin(pitch), fz = Math.cos(yaw) * Math.cos(pitch);
        double rx = -Math.cos(yaw), rz = -Math.sin(yaw);
        double px = -fy * -Math.sin(yaw), py = Math.cos(pitch), pz = -fy * Math.cos(yaw);
        BufferedImage img = new BufferedImage(w, ht, BufferedImage.TYPE_INT_RGB);
        IntStream.range(0, ht).parallel().forEach(v -> {
            int[] row = new int[w];
            float[] s = new float[4];
            for (int u = 0; u < w; u++) {
                double sr = 0, sg = 0, sb = 0;
                for (int q = 0; q < 2; q++) {
                    double sx = ((u + (q == 0 ? 0.25 : 0.75)) / w * 2 - 1) * fov, syy = (1 - (v + (q == 0 ? 0.3 : 0.8)) / ht * 2) * fov * ht / w;
                    double dx = fx + rx * sx + px * syy, dy = fy + py * syy, dz = fz + rz * sx + pz * syy, l = Math.sqrt(dx * dx + dy * dy + dz * dz);
                    dx /= l;
                    dy /= l;
                    dz /= l;
                    double t = cy > 700 ? dy >= 0 ? 1e9 : (cy - 700) / -dy : 0, prev = t, end = 60000;
                    boolean hit = false;
                    while (t < end) {
                        double hh = height(cx + dx * t, cz + dz * t), y = cy + dy * t;
                        if (Double.isNaN(hh)) {
                            if (inside(cx + dx * prev, cz + dz * prev) && t > 1) break;
                            prev = t;
                            t += 40;
                            continue;
                        }
                        if (y <= hh) {
                            double lo = prev, hi = t;
                            for (int it = 0; it < 14; it++) {
                                double m = (lo + hi) / 2;
                                double hm = height(cx + dx * m, cz + dz * m);
                                if (!Double.isNaN(hm) && cy + dy * m <= hm) hi = m;
                                else lo = m;
                            }
                            t = hi;
                            hit = true;
                            break;
                        }
                        prev = t;
                        t += Math.max(scale * 0.6, Math.min((y - hh) * 0.35, 60) + t * 0.0004);
                        if (dy > 0 && y > 720) break;
                    }
                    double up = clamp(dy * 2.2 + 0.05);
                    double kr = 0.62 - 0.47 * Math.sqrt(up), kg = 0.76 - 0.42 * Math.sqrt(up), kb = 0.92 - 0.24 * up;
                    double cr = kr, cg = kg, cb = kb;
                    if (hit) {
                        colour(cx + dx * t, cz + dz * t, s);
                        cr = s[0];
                        cg = s[1];
                        cb = s[2];
                        if (s[3] > 0.5) {
                            double fr = 0.03 + 0.75 * Math.pow(1 - Math.abs(dy), 5);
                            cr += (0.34 - cr) * fr;
                            cg += (0.50 - cg) * fr;
                            cb += (0.74 - cb) * fr;
                        }
                        double haze = 1 - Math.exp(-Math.pow(t / (15000 + 5 * Math.max(0, cy - 700)), 1.25)); // the air is thin high up
                        cr += (0.60 - cr) * haze;
                        cg += (0.72 - cg) * haze;
                        cb += (0.88 - cb) * haze;
                    }
                    sr += cr;
                    sg += cg;
                    sb += cb;
                }
                row[u] = tone(sr / 2, sg / 2, sb / 2);
            }
            synchronized (img) {
                img.setRGB(0, v, w, 1, row, 0, w);
            }
        });
        write(img, new File(a[0]));
    }

    private boolean inside(double x, double z) {
        double i = (x - x0) / scale - 0.5, j = (z - z0) / scale - 0.5;
        return i >= 0 && j >= 0 && i < n - 1 && j < n - 1;
    }

    private double height(double x, double z) {
        double i = (x - x0) / scale - 0.5, j = (z - z0) / scale - 0.5;
        if (i < 0 || j < 0 || i >= n - 1 || j >= n - 1) return Double.NaN;
        int a = (int) i, c = (int) j, k = c * n + a;
        double fx = i - a, fz = j - c;
        return (h[k] * (1 - fx) + h[k + 1] * fx) * (1 - fz) + (h[k + n] * (1 - fx) + h[k + n + 1] * fx) * fz;
    }

    private void colour(double x, double z, float[] out) {
        double i = Math.max(0, Math.min(n - 1.001, (x - x0) / scale - 0.5)), j = Math.max(0, Math.min(n - 1.001, (z - z0) / scale - 0.5));
        int a = (int) i, c = (int) j, k = c * n + a;
        float fx = (float) (i - a), fz = (float) (j - c), p = (1 - fx) * (1 - fz), q = fx * (1 - fz), s = (1 - fx) * fz, t = fx * fz;
        out[0] = r[k] * p + r[k + 1] * q + r[k + n] * s + r[k + n + 1] * t;
        out[1] = g[k] * p + g[k + 1] * q + g[k + n] * s + g[k + n + 1] * t;
        out[2] = b[k] * p + b[k + 1] * q + b[k + n] * s + b[k + n + 1] * t;
        out[3] = water[k] ? 1 : 0;
    }

    /** Box blur of a square field. */
    private float[] blur(float[] f, int rad) {
        float[] t = new float[n * n], o = new float[n * n];
        IntStream.range(0, n).parallel().forEach(j -> line(f, t, j * n, 1, rad));
        IntStream.range(0, n).parallel().forEach(i -> line(t, o, i, n, rad));
        return o;
    }

    private void line(float[] from, float[] to, int at, int step, int rad) {
        double sum = 0;
        for (int q = -rad; q <= rad; q++) sum += from[at + Math.max(0, Math.min(n - 1, q)) * step];
        for (int i = 0; i < n; i++) {
            to[at + i * step] = (float) (sum / (2 * rad + 1));
            sum += from[at + Math.min(n - 1, i + rad + 1) * step] - from[at + Math.max(0, i - rad) * step];
        }
    }

    private static double wave(long salt, double x, double z) {
        int ix = (int) Math.floor(x), iz = (int) Math.floor(z);
        double fx = x - ix, fz = z - iz;
        fx = fx * fx * (3 - 2 * fx);
        fz = fz * fz * (3 - 2 * fz);
        double a = Hash.unit(Hash.cell(salt, ix, iz)), b = Hash.unit(Hash.cell(salt, ix + 1, iz));
        double c = Hash.unit(Hash.cell(salt, ix, iz + 1)), d = Hash.unit(Hash.cell(salt, ix + 1, iz + 1));
        return (a + (b - a) * fx) * (1 - fz) + (c + (d - c) * fx) * fz;
    }

    private static void mix(double[] c, double r, double g, double b, double t) {
        c[0] += (r - c[0]) * t;
        c[1] += (g - c[1]) * t;
        c[2] += (b - c[2]) * t;
    }

    private static double[] lin(int rgb) {
        return new double[]{Math.pow((rgb >> 16 & 255) / 255.0, 2.2), Math.pow((rgb >> 8 & 255) / 255.0, 2.2), Math.pow((rgb & 255) / 255.0, 2.2)};
    }

    private static double clamp(double v) {
        return v < 0 ? 0 : v > 1 ? 1 : v;
    }

    private static double smooth(double a, double b, double v) {
        double t = clamp((v - a) / (b - a));
        return t * t * (3 - 2 * t);
    }

    private static int tone(double r, double g, double b) {
        return channel(r) << 16 | channel(g) << 8 | channel(b);
    }

    private static int channel(double v) {
        v = v <= 0.6 ? v : 0.6 + 0.4 * (1 - Math.exp(-(v - 0.6) / 0.4)); // bright snow keeps its shape
        return (int) (255 * Math.pow(Math.min(1, v), 1 / 2.2) + 0.5);
    }

    private static void write(BufferedImage img, File f) throws IOException {
        if (f.getName().endsWith(".png")) {
            ImageIO.write(img, "png", f);
        } else {
            ImageWriter w = ImageIO.getImageWritersByFormatName("jpg").next();
            ImageWriteParam p = w.getDefaultWriteParam();
            p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            p.setCompressionQuality(0.92f);
            if (f.exists() && !f.delete()) throw new IOException("Cannot replace " + f);
            try (ImageOutputStream o = ImageIO.createImageOutputStream(f)) {
                w.setOutput(o);
                w.write(null, new IIOImage(img, null, null), p);
            }
            w.dispose();
        }
        System.out.println(f + " " + img.getWidth() + "x" + img.getHeight() + " " + f.length() / 1024 + "K");
    }
}
