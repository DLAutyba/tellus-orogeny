package dev.tellus.engine.tools;

import dev.tellus.engine.EngineSettings;
import dev.tellus.engine.TerrainEngine;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.stream.IntStream;

/**
 * Renders a perspective view of a small area, with water, falls and rapids drawn as in the game
 * (one block per sample). For checking waterfalls, valleys and shores by eye.
 *
 * <pre>gradlew view --args="seed=42 x=0 z=0 size=384 from=s out=view"</pre>
 */
public final class ViewTool {
    public static void main(String[] args) throws IOException {
        long seed = 42;
        int cx = 0, cz = 0, size = 384;
        String from = "s", out = "view";
        double elevation = 0.55, backFactor = 0.62, yaw = Double.NaN;
        for (String a : args) {
            String[] kv = a.split("=", 2);
            if (kv.length != 2) continue;
            switch (kv[0]) {
                case "seed" -> seed = Long.parseLong(kv[1]);
                // The seed typed into the game: needs the Minecraft classes on the class path.
                case "world" -> seed = dev.tellus.world.EngineSeed.of(Long.parseLong(kv[1]));
                case "x" -> cx = Integer.parseInt(kv[1]);
                case "z" -> cz = Integer.parseInt(kv[1]);
                case "size" -> size = Integer.parseInt(kv[1]);
                case "from" -> from = kv[1];
                case "elev" -> elevation = Double.parseDouble(kv[1]);
                case "back" -> backFactor = Double.parseDouble(kv[1]);
                case "yaw" -> yaw = Double.parseDouble(kv[1]);
                case "out" -> out = kv[1];
                default -> System.err.println("unknown argument: " + kv[0]);
            }
        }
        TerrainEngine engine = new TerrainEngine(seed, EngineSettings.defaults());
        final int n = size, x0 = cx - n / 2, z0 = cz - n / 2;
        int[] ground = new int[n * n], water = new int[n * n];
        IntStream.range(0, n).parallel().forEach(j -> {
            TerrainEngine.Column c = new TerrainEngine.Column();
            for (int i = 0; i < n; i++) {
                engine.sample(x0 + i, z0 + j, c);
                ground[j * n + i] = (int) Math.floor(c.height);
                water[j * n + i] = c.waterTop;
            }
        });
        // Falling water, as the chunk generator places it: up to the highest wet neighbour.
        int[] fall = new int[n * n];
        int falls = 0;
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                int k = j * n + i;
                fall[k] = Integer.MIN_VALUE;
                if (water[k] <= ground[k]) continue;
                int best = water[k];
                int[][] nb = {{i + 1, j}, {i - 1, j}, {i, j + 1}, {i, j - 1}};
                for (int[] q : nb) {
                    if (q[0] < 0 || q[1] < 0 || q[0] >= n || q[1] >= n) continue;
                    int m = q[1] * n + q[0];
                    if (water[m] > ground[m] && water[m] > best) best = water[m];
                }
                if (best > water[k]) {
                    fall[k] = best;
                    if (best - water[k] >= 3) falls++;
                }
            }
        }

        // Camera outside the area, looking at its middle.
        int w = 1280, hgt = 720;
        double minG = Double.MAX_VALUE, maxG = -Double.MAX_VALUE;
        for (int k = 0; k < n * n; k++) {
            int top = Math.max(ground[k], Math.max(water[k], fall[k]));
            minG = Math.min(minG, top);
            maxG = Math.max(maxG, top);
        }
        double dirX = 0, dirZ = -1;
        switch (from) {
            case "n" -> { dirX = 0; dirZ = 1; }
            case "e" -> { dirX = -1; dirZ = 0; }
            case "w" -> { dirX = 1; dirZ = 0; }
            default -> { }
        }
        if (!Double.isNaN(yaw)) {
            dirX = Math.sin(Math.toRadians(yaw));
            dirZ = -Math.cos(Math.toRadians(yaw));
        }
        // Camera "back" blocks behind the middle, "elev" times that above it, aimed at the middle.
        double back = n * backFactor;
        double camX = n / 2.0 - dirX * back, camZ = n / 2.0 - dirZ * back;
        int mid = (n / 2) * n + n / 2;
        double targetY = Math.max(ground[mid], water[mid]);
        double camY = targetY + back * elevation;
        double focal = w * 0.6, horizon = hgt / 2.0 - (camY - targetY) / back * focal;
        BufferedImage img = new BufferedImage(w, hgt, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < hgt; y++) {
            int sky = rgb(150 + y * 60 / hgt, 190 + y * 40 / hgt, 235);
            for (int x = 0; x < w; x++) img.setRGB(x, y, sky);
        }
        double rightX = -dirZ, rightZ = dirX;
        for (int sx = 0; sx < w; sx++) {
            double off = (sx - w / 2.0) / focal;
            double rx = dirX + rightX * off, rz = dirZ + rightZ * off;
            int yBuf = hgt;
            for (double dist = 2; dist < back + n * 1.5; dist += Math.max(0.2, dist / 800)) {
                int bx = (int) Math.floor(camX + rx * dist), bz = (int) Math.floor(camZ + rz * dist);
                if (bx < 0 || bz < 0 || bx >= n || bz >= n) continue;
                int k = bz * n + bx;
                int g = ground[k], wt = water[k], f = fall[k];
                boolean wet = wt > g;
                int top = wet ? Math.max(wt, f) : g;
                int sy = (int) ((camY - top) / dist * focal + horizon);
                if (sy >= yBuf) continue;
                int color;
                if (f > wt && wet) {
                    color = rgb(235, 245, 255); // falling water and rapids
                } else if (wet) {
                    int depth = Math.min(12, wt - g);
                    color = rgb(40 - depth, 95 - depth * 2, 200 - depth * 4);
                } else {
                    int e = bx + 1 < n ? ground[k + 1] : g, s = bz + 1 < n ? ground[k + n] : g;
                    double slope = Math.max(Math.abs(e - g), Math.abs(s - g));
                    double light = MathClamp((g - e) * 0.35 + (g - s) * 0.2 + 0.85, 0.45, 1.25);
                    int base = slope >= 2 ? rgb(125, 125, 125)
                            : g <= EngineSettings.SEA_LEVEL + 1 ? rgb(214, 200, 150) : rgb(95, 150, 60);
                    color = shade(base, light);
                }
                double fog = Math.min(0.55, dist / (back + n) * 0.6);
                color = mix(color, rgb(175, 205, 235), fog);
                for (int y = Math.max(0, sy); y < yBuf; y++) img.setRGB(sx, y, color);
                yBuf = Math.max(0, sy);
                if (yBuf == 0) break;
            }
        }
        File dir = new File(out);
        dir.mkdirs();
        ImageIO.write(img, "png", new File(dir, "view.png"));
        System.out.printf("view %d x %d blocks at %d %d from %s, %d fall columns (3+), height %.0f..%.0f%n",
                n, n, cx, cz, from, falls, minG, maxG);
        System.out.println("written to " + dir.getAbsolutePath());
    }

    private static double MathClamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static int rgb(int r, int g, int b) {
        return (Math.max(0, Math.min(255, r)) << 16) | (Math.max(0, Math.min(255, g)) << 8) | Math.max(0, Math.min(255, b));
    }

    private static int shade(int c, double f) {
        return rgb((int) (((c >> 16) & 255) * f), (int) (((c >> 8) & 255) * f), (int) ((c & 255) * f));
    }

    private static int mix(int a, int b, double t) {
        return rgb((int) (((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t),
                (int) (((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t),
                (int) ((a & 255) * (1 - t) + (b & 255) * t));
    }
}
