package dev.tellus.engine;

public final class MathUtil {
    private MathUtil() {}

    static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    static double sq(double v) {
        return v * v;
    }

    public static double lerp(double t, double a, double b) {
        return a + (b - a) * t;
    }

    public static double smoothstep(double edge0, double edge1, double v) {
        double t = clamp((v - edge0) / (edge1 - edge0), 0, 1);
        return t * t * (3 - 2 * t);
    }

    /** Smooth bump: 1 at x = 0, 0 for |x| >= 1, zero slope at both ends. */
    static double bump(double x) {
        double a = 1 - x * x;
        return a <= 0 ? 0 : a * a;
    }

    /** Values above {@code knee} approach {@code cap} smoothly and never pass it. */
    /** Minimum with a rounded corner of size k where the two values meet. */
    static double smoothMin(double a, double b, double k) {
        double h = clamp(0.5 + 0.5 * (b - a) / k, 0, 1);
        return b + (a - b) * h - k * h * (1 - h);
    }

    static double softCap(double v, double knee, double cap) {
        if (v <= knee) return v;
        double room = cap - knee;
        return knee + room * (1 - StrictMath.exp(-(v - knee) / room));
    }

    /** Piecewise-linear curve through (xs[i], ys[i]); xs ascending. */
    static double curve(double v, double[] xs, double[] ys) {
        if (v <= xs[0]) return ys[0];
        for (int i = 1; i < xs.length; i++) {
            if (v <= xs[i]) {
                double t = (v - xs[i - 1]) / (xs[i] - xs[i - 1]);
                t = t * t * (3 - 2 * t); // ease between points, no kinks
                return lerp(t, ys[i - 1], ys[i]);
            }
        }
        return ys[ys.length - 1];
    }
}
