package dev.tellus.world;

/** Pregeneration order: chunks on a square spiral out from the centre, nearest first. */
public final class SpiralOrder {
    private SpiralOrder() {}

    /** Chunk offset of the i-th chunk on a square spiral out from the centre. */
    public static int[] at(long i) {
        if (i == 0) return new int[]{0, 0};
        long k = (long) Math.floor((Math.sqrt((double) i) + 1) / 2);
        while ((2 * k + 1) * (2 * k + 1) <= i) k++; // (guards rounding on huge i)
        while (k > 1 && (2 * k - 1) * (2 * k - 1) > i) k--;
        long m = i - (2 * k - 1) * (2 * k - 1);
        long side = m / (2 * k), off = m % (2 * k);
        return switch ((int) side) {
            case 0 -> new int[]{(int) k, (int) (-k + 1 + off)};
            case 1 -> new int[]{(int) (k - 1 - off), (int) k};
            case 2 -> new int[]{(int) -k, (int) (k - 1 - off)};
            default -> new int[]{(int) (-k + 1 + off), (int) -k};
        };
    }
}
