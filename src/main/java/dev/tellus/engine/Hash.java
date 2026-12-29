package dev.tellus.engine;

/** Deterministic integer hashing. No state, safe from any thread. */
public final class Hash {
    private Hash() {}

    /** SplitMix64 finalizer. */
    public static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    /** Hash of a seed and an integer grid cell. */
    public static long cell(long seed, int x, int z) {
        return mix(seed ^ mix(x * 0x9E3779B97F4A7C15L + z * 0xC2B2AE3D27D4EB4FL));
    }

    /** A key for the square i, j in a map, another one for each. (Not mixed, the keys of neighbours fell together in the maps: slow, and much rubbish in memory.) */
    public static long key(int i, int j) {
        return mix((long) i << 32 | j & 0xffffffffL);
    }

    /** Uniform double in [0, 1) from a hash. */
    public static double unit(long h) {
        return (h >>> 11) * 0x1.0p-53;
    }

    /** A new seed for an independent stream, derived from a seed and a salt. */
    public static long derive(long seed, long salt) {
        return mix(seed + 0x9E3779B97F4A7C15L * (salt + 1));
    }
}
