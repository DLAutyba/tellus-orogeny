package dev.tellus.engine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Debug: the same chunks generated in different orders (forward, backward, shuffled, in parallel)
 * by fresh engines must give exactly the same ground and water. Usage: OrderProbe seed x z chunks
 * (run with -Dtellus.maxTiles=2 to also force tiles out of the cache all the time).
 */
public final class OrderProbe {
    public static void main(String[] a) {
        long seed = Long.parseLong(a[0]);
        int x0 = Integer.parseInt(a[1]), z0 = Integer.parseInt(a[2]), n = Integer.parseInt(a[3]);
        List<int[]> chunks = new ArrayList<>();
        for (int j = 0; j < n; j++) for (int i = 0; i < n; i++) chunks.add(new int[]{i, j});
        double[][] ref = run(seed, x0, z0, n, chunks, false);
        List<int[]> back = new ArrayList<>(chunks);
        Collections.reverse(back);
        List<int[]> shuffled = new ArrayList<>(chunks);
        Collections.shuffle(shuffled, new Random(7));
        String[] names = {"backward", "shuffled", "parallel"};
        double[][][] other = {run(seed, x0, z0, n, back, false), run(seed, x0, z0, n, shuffled, false), run(seed, x0, z0, n, shuffled, true)};
        for (int o = 0; o < 3; o++) {
            int diff = 0;
            for (int k = 0; k < ref[0].length; k++) if (ref[0][k] != other[o][0][k] || ref[1][k] != other[o][1][k]) diff++;
            System.out.printf("%s: %d of %d columns differ%n", names[o], diff, ref[0].length);
        }
        int water = 0;
        for (double w : ref[1]) if (w != Integer.MIN_VALUE) water++;
        System.out.println("columns with water: " + water);
    }

    private static double[][] run(long seed, int x0, int z0, int n, List<int[]> order, boolean parallel) {
        TerrainEngine e = new TerrainEngine(seed, EngineSettings.defaults());
        int side = n * 16;
        double[] h = new double[side * side], w = new double[side * side];
        (parallel ? order.parallelStream() : order.stream()).forEach(ch -> {
            TerrainEngine.Column c = new TerrainEngine.Column();
            for (int dz = 0; dz < 16; dz++) {
                for (int dx = 0; dx < 16; dx++) {
                    int lx = ch[0] * 16 + dx, lz = ch[1] * 16 + dz;
                    e.sample(x0 + lx, z0 + lz, c);
                    h[lz * side + lx] = c.height;
                    w[lz * side + lx] = c.waterTop;
                }
            }
        });
        return new double[][]{h, w};
    }
}
