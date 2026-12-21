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
 * Writes height.png (shaded relief) and plates.png (plates, uplift and rifts).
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
                    engine.sampleBase(x, z, col);
                    double level = engine.lakeLevel(x, z);
                    lake[i] = !Double.isNaN(level) && col.height < level;
                }
                height[i] = col.height;
                plateRgb[i] = plateColor(col);
            }
        });
        long ms = (System.nanoTime() - t0) / 1_000_000;
        java.util.List<double[]> rivers = new java.util.ArrayList<>();
        long t1 = System.nanoTime();
        if (!full) {
            engine.forEachRiver(x0, z0, x0 + n * scale, z0 + n * scale,
                    (ax, az, bx, bz, w) -> rivers.add(new double[]{ax, az, bx, bz, w}));
        }
        long riverMs = (System.nanoTime() - t1) / 1_000_000;

        File dir = new File(out);
        dir.mkdirs();
        BufferedImage relief = new BufferedImage(n, n, BufferedImage.TYPE_INT_RGB);
        BufferedImage plates = new BufferedImage(n, n, BufferedImage.TYPE_INT_RGB);
        double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
        for (int py = 0; py < n; py++) {
            for (int px = 0; px < n; px++) {
                double h = height[py * n + px];
                min = Math.min(min, h);
                max = Math.max(max, h);
                // Light from the north-west; slope measured in blocks per block.
                double hx = height[py * n + Math.min(n - 1, px + 1)] - height[py * n + Math.max(0, px - 1)];
                double hz = height[Math.min(n - 1, py + 1) * n + px] - height[Math.max(0, py - 1) * n + px];
                double shade = 1 - 0.55 * Math.tanh((hx + hz) / (2.0 * fScale) * 1.2);
                int color = lake[py * n + px] ? rgb(60, 110, 200) : heightColor(h);
                relief.setRGB(px, py, shadeRgb(color, lake[py * n + px] ? 1 : shade));
                plates.setRGB(px, py, shadeRgb(plateRgb[py * n + px], 0.75 + 0.25 * shade));
            }
        }
        java.awt.Graphics2D g = relief.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(new java.awt.Color(40, 90, 210));
        for (double[] r : rivers) {
            g.setStroke(new java.awt.BasicStroke((float) Math.max(0.8, r[4] / scale),
                    java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND));
            g.draw(new java.awt.geom.Line2D.Double((r[0] - x0) / scale, (r[1] - z0) / scale,
                    (r[2] - x0) / scale, (r[3] - z0) / scale));
        }
        g.dispose();
        ImageIO.write(relief, "png", new File(dir, "height.png"));
        ImageIO.write(plates, "png", new File(dir, "plates.png"));
        System.out.printf("seed %d: %dx%d px, %d blocks/px (%d x %d blocks), %d ms, height %.0f..%.0f%n",
                seed, n, n, scale, n * scale, n * scale, ms, min, max);
        System.out.printf("rivers: %d segments, %d ms%n", rivers.size(), riverMs);
        System.out.println("written to " + dir.getAbsolutePath());
    }

    private static int heightColor(double h) {
        int sea = EngineSettings.SEA_LEVEL;
        if (h < sea) {
            double t = Math.max(0, Math.min(1, (sea - h) / 100.0));
            return rgb(lerp(t, 70, 10), lerp(t, 130, 40), lerp(t, 190, 110));
        }
        double[][] stops = {
                {sea, 200, 190, 130}, {sea + 4, 90, 150, 70}, {100, 120, 165, 80}, {160, 150, 150, 90},
                {240, 135, 115, 90}, {340, 120, 110, 105}, {450, 175, 175, 175}, {600, 250, 250, 250}};
        for (int i = 1; i < stops.length; i++) {
            if (h <= stops[i][0]) {
                double t = (h - stops[i - 1][0]) / (stops[i][0] - stops[i - 1][0]);
                return rgb(lerp(t, stops[i - 1][1], stops[i][1]), lerp(t, stops[i - 1][2], stops[i][2]),
                        lerp(t, stops[i - 1][3], stops[i][3]));
            }
        }
        return rgb(250, 250, 250);
    }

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
