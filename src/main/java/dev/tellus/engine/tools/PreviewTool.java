package dev.tellus.engine.tools;

import dev.tellus.engine.EngineSettings;
import dev.tellus.engine.TerrainEngine;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.stream.IntStream;

/**
 * Renders the terrain of a seed to PNG without starting Minecraft.
 *
 * <pre>gradlew preview --args="seed=42 size=1024 scale=16 x=0 z=0 out=preview"</pre>
 *
 * size: image width/height in pixels; scale: blocks per pixel; x, z: map center.
 * Writes height.png (shaded relief), biomes.png and plates.png (plates, uplift and rifts).
 */
public final class PreviewTool {
    public static void main(String[] args) throws IOException {
        long seed = 42;
        int size = 1024;
        int scale = 16;
        int cx = 0, cz = 0;
        String out = "preview";
        for (String a : args) {
            String[] kv = a.split("=", 2);
            if (kv.length != 2) continue;
            switch (kv[0]) {
                case "seed" -> seed = Long.parseLong(kv[1]);
                // The seed typed into the game: needs the Minecraft classes on the class path.
                case "world" -> seed = dev.tellus.world.EngineSeed.of(Long.parseLong(kv[1]));
                case "size" -> size = Integer.parseInt(kv[1]);
                case "scale" -> scale = Integer.parseInt(kv[1]);
                case "x" -> cx = Integer.parseInt(kv[1]);
                case "z" -> cz = Integer.parseInt(kv[1]);
                case "out" -> out = kv[1];
                default -> System.err.println("unknown argument: " + kv[0]);
            }
        }

        TerrainEngine engine = new TerrainEngine(seed, EngineSettings.defaults());
        int n = size;
        double[] height = new double[n * n];
        int[] plateRgb = new int[n * n];
        int[] biomeRgb = new int[n * n];
        java.util.concurrent.atomic.AtomicIntegerArray biomes = new java.util.concurrent.atomic.AtomicIntegerArray(dev.tellus.engine.Biomes.count());
        final int fScale = scale, x0 = cx - n * scale / 2, z0 = cz - n * scale / 2;

        long t0 = System.nanoTime();
        // Close up: the real terrain with carved valleys. Far out: base terrain plus a river overlay.
        final boolean full = scale <= 8;
        boolean[] lake = new boolean[n * n];
        IntStream.range(0, n).parallel().forEach(py -> {
            TerrainEngine.Column col = new TerrainEngine.Column();
            for (int px = 0; px < n; px++) {
                int x = x0 + px * fScale, z = z0 + py * fScale;
                int i = py * n + px;
                if (full) {
                    engine.sample(x, z, col);
                    lake[i] = col.waterTop >= col.height && col.height >= EngineSettings.SEA_LEVEL - 1;
                } else {
                    engine.sampleMap(x, z, col);
                    double level = engine.lakeLevel(x, z);
                    lake[i] = !Double.isNaN(level) && col.height - col.hills < level;
                    if (lake[i]) col.height -= col.hills;
                }
                height[i] = col.height;
                int biome = engine.biome(x, z, col);
                biomes.incrementAndGet(biome);
                biomeRgb[i] = MapColors.biome(biome);
                engine.plateInfo(x, z, col);
                plateRgb[i] = plateColor(col);
            }
        });
        long ms = (System.nanoTime() - t0) / 1_000_000;
        java.util.List<double[]> rivers = new java.util.ArrayList<>();
        long t1 = System.nanoTime();
        if (!full) {
            engine.forEachRiver(x0, z0, x0 + n * scale, z0 + n * scale,
                    (ax, az, bx, bz, w, dry) -> rivers.add(new double[]{ax, az, bx, bz, w, dry ? 1 : 0}));
        }
        long riverMs = (System.nanoTime() - t1) / 1_000_000;
        java.util.List<double[]> falls = new java.util.ArrayList<>();
        engine.forEachFall(x0, z0, x0 + n * scale, z0 + n * scale,
                (fx, fz, fh, tiers, fw) -> falls.add(new double[]{fx, fz, fh, tiers, fw}));

        File dir = new File(out);
        dir.mkdirs();
        BufferedImage relief = new BufferedImage(n, n, BufferedImage.TYPE_INT_RGB);
        BufferedImage plates = new BufferedImage(n, n, BufferedImage.TYPE_INT_RGB);
        BufferedImage biomeMap = new BufferedImage(n, n, BufferedImage.TYPE_INT_RGB);
        double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
        for (int py = 0; py < n; py++) {
            for (int px = 0; px < n; px++) {
                double h = height[py * n + px];
                min = Math.min(min, h);
                max = Math.max(max, h);
                // Light from the north-west; slope measured in blocks per block.
                double hx = height[py * n + Math.min(n - 1, px + 1)] - height[py * n + Math.max(0, px - 1)];
                double hz = height[Math.min(n - 1, py + 1) * n + px] - height[Math.max(0, py - 1) * n + px];
                double shade = MapColors.light(hx, hz, fScale);
                int color = lake[py * n + px] ? rgb(60, 110, 200) : MapColors.height(h);
                relief.setRGB(px, py, shadeRgb(color, lake[py * n + px] ? 1 : shade));
                boolean wet = lake[py * n + px] || h < EngineSettings.SEA_LEVEL - 1;
                biomeMap.setRGB(px, py, shadeRgb(lake[py * n + px] ? rgb(60, 110, 200) : biomeRgb[py * n + px], wet ? 1 : shade));
                plates.setRGB(px, py, shadeRgb(plateRgb[py * n + px], 0.75 + 0.25 * shade));
            }
        }
        java.awt.Graphics2D g = relief.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(new java.awt.Color(40, 90, 210));
        for (double[] r : rivers) {
            g.setColor(r[5] > 0 ? new java.awt.Color(214, 178, 112) : new java.awt.Color(40, 90, 210)); // dry beds are sandy
            g.setStroke(new java.awt.BasicStroke((float) Math.max(0.8, r[4] / scale),
                    java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND));
            g.draw(new java.awt.geom.Line2D.Double((r[0] - x0) / scale, (r[1] - z0) / scale,
                    (r[2] - x0) / scale, (r[3] - z0) / scale));
        }
        // Waterfalls: white small, yellow tall, red huge; a ring marks several tiers.
        int[] classes = new int[4];
        int tiered = 0, horseshoes = 0;
        for (double[] f : falls) {
            double fh = f[2];
            int cls = fh < 15 ? 0 : fh < 30 ? 1 : fh < 50 ? 2 : 3;
            classes[cls]++;
            if (f[3] > 1) tiered++;
            if (f[3] == 1 && f[4] >= 20) horseshoes++;
            java.awt.Color c = cls == 0 ? java.awt.Color.WHITE : cls == 1 ? new java.awt.Color(255, 230, 60)
                    : cls == 2 ? new java.awt.Color(255, 140, 0) : new java.awt.Color(230, 20, 20);
            double r = 2 + cls;
            double px = (f[0] - x0) / scale, py = (f[1] - z0) / scale;
            g.setColor(c);
            g.fill(new java.awt.geom.Ellipse2D.Double(px - r, py - r, 2 * r, 2 * r));
            if (f[3] > 1) {
                g.setColor(java.awt.Color.BLACK);
                g.setStroke(new java.awt.BasicStroke(1f));
                g.draw(new java.awt.geom.Ellipse2D.Double(px - r - 1.5, py - r - 1.5, 2 * r + 3, 2 * r + 3));
            }
        }
        g.dispose();
        ImageIO.write(relief, "png", new File(dir, "height.png"));
        ImageIO.write(plates, "png", new File(dir, "plates.png"));
        ImageIO.write(biomeMap, "png", new File(dir, "biomes.png"));
        StringBuilder share = new StringBuilder("biomes (% of land):");
        int land = 0;
        for (int b = 0; b < dev.tellus.engine.Biomes.OCEAN; b++) land += biomes.get(b);
        for (int b = 0; b < dev.tellus.engine.Biomes.OCEAN; b++) {
            if (biomes.get(b) * 200L >= land) share.append(String.format(" %s %.0f", dev.tellus.engine.Biomes.name(b).replaceAll(".*:", ""), 100.0 * biomes.get(b) / land));
        }
        System.out.println(share);
        System.out.printf("seed %d: %dx%d px, %d blocks/px (%d x %d blocks), %d ms, height %.0f..%.0f%n",
                seed, n, n, scale, n * scale, n * scale, ms, min, max);
        System.out.printf("rivers: %d segments, %d ms%n", rivers.size(), riverMs);
        System.out.printf("falls: %d (<15: %d, 15-30: %d, 30-50: %d, 50+: %d), tiered %d, horseshoe %d%n",
                falls.size(), classes[0], classes[1], classes[2], classes[3], tiered, horseshoes);
        System.out.println("written to " + dir.getAbsolutePath());
    }

    /** (Needs plateInfo to have been called for the column.) */
    private static int plateColor(TerrainEngine.Column c) {
        long id = c.plateId;
        int r = 90 + (int) ((id >>> 8) & 63), g = 90 + (int) ((id >>> 16) & 63), b = 90 + (int) ((id >>> 24) & 63);
        if (c.continent < 0) {
            r /= 2;
            g /= 2;
            b = Math.min(255, b + 60);
        }
        double u = Math.min(1, c.uplift);
        r = (int) lerp(u, r, 230);
        g = (int) lerp(u, g, 60);
        b = (int) lerp(u, b, 40);
        double rf = Math.min(1, c.rift);
        g = (int) lerp(rf, g, 220);
        if (c.boundaryDistance < 40) return rgb(255, 255, 255);
        return rgb(r, g, b);
    }

    private static int shadeRgb(int rgb, double k) {
        int r = (int) Math.min(255, ((rgb >> 16) & 255) * k);
        int g = (int) Math.min(255, ((rgb >> 8) & 255) * k);
        int b = (int) Math.min(255, (rgb & 255) * k);
        return rgb(r, g, b);
    }

    private static double lerp(double t, double a, double b) {
        return a + (b - a) * t;
    }

    private static int rgb(double r, double g, double b) {
        return ((int) r << 16) | ((int) g << 8) | (int) b;
    }
}
