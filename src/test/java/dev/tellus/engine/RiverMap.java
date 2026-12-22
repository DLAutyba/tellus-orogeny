package dev.tellus.engine;

import dev.tellus.engine.tools.MapColors;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.stream.IntStream;

/**
 * Debug: a top-down map of the ground and water, one pixel per block, hill-shaded.
 * Usage: RiverMap seed x z size out.png [scale]
 */
public final class RiverMap {
    public static void main(String[] a) throws Exception {
        long seed = Long.parseLong(a[0]);
        int cx = Integer.parseInt(a[1]), cz = Integer.parseInt(a[2]), n = Integer.parseInt(a[3]);
        int scale = a.length > 5 ? Integer.parseInt(a[5]) : 1;
        TerrainEngine e = new TerrainEngine(seed, EngineSettings.defaults());
        int m = n / scale + 2;
        double[] g = new double[m * m];
        int[] w = new int[m * m];
        boolean[] river = new boolean[m * m];
        int x0 = cx - n / 2 - scale, z0 = cz - n / 2 - scale;
        IntStream.range(0, m).parallel().forEach(j -> {
            TerrainEngine.Column c = new TerrainEngine.Column();
            for (int i = 0; i < m; i++) {
                e.sample(x0 + i * scale, z0 + j * scale, c);
                g[j * m + i] = c.height;
                w[j * m + i] = c.waterTop;
                river[j * m + i] = c.riverWidth > 0 || c.lake;
            }
        });
        BufferedImage img = new BufferedImage(m - 2, m - 2, BufferedImage.TYPE_INT_RGB);
        for (int j = 1; j < m - 1; j++) {
            for (int i = 1; i < m - 1; i++) {
                int k = j * m + i;
                double hx = g[k + 1] - g[k - 1], hz = g[k + m] - g[k - m];
                int top = (int) Math.floor(g[k]);
                int rgb;
                if (w[k] != Integer.MIN_VALUE && w[k] > top) {
                    double depth = w[k] - g[k];
                    double t = Math.min(1, depth / 8);
                    int r = (int) (70 - 40 * t), gg = (int) (140 - 60 * t), b = (int) (190 - 30 * t);
                    if (!river[k]) {
                        r -= 15;
                        gg -= 25;
                    }
                    rgb = (r << 16) | (gg << 8) | b;
                    rgb = MapColors.shade(rgb, 0.85 + 0.15 * MapColors.light(hx, hz, 2.0 * scale));
                } else {
                    rgb = MapColors.shade(MapColors.height(g[k]), MapColors.light(hx, hz, 2.0 * scale));
                }
                img.setRGB(i - 1, j - 1, rgb);
            }
        }
        ImageIO.write(img, "png", new File(a[4]));
    }
}
