package dev.tellus.engine.tools;

import dev.tellus.engine.EngineSettings;

/** Colours of the relief maps: the preview tool and the settings screen. RGB as 0xRRGGBB. */
public final class MapColors {
    private MapColors() {}

    /** Sea blue getting darker with depth; land from beach through green and brown to snow. */
    public static int height(double h) {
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

    // Per biome (see Biomes): colour of the ground cover, of the tree crowns, trees per 100 blocks of ground.
    private static final int[][] BIOME = {
            {0x91BD59, 0x5C8A38, 0}, {0x9BC25A, 0x5C8A38, 0}, {0x79A64A, 0x47752B, 55}, {0x7DAE4C, 0x528033, 35},
            {0x84AC55, 0x6A9145, 50}, {0x84AC55, 0x628A40, 60}, {0x587F36, 0x35591F, 85}, {0x6A7039, 0x4C5A2B, 25},
            {0x6E7A3A, 0x4E7A2A, 70}, {0x7E9B66, 0x3F5F3C, 50}, {0x7A8F55, 0x38543A, 70}, {0x828F55, 0x465F38, 60},
            {0xEEF4F7, 0xC4D2CE, 1}, {0xE6EEF0, 0x5E7A6C, 45}, {0xDDEBFA, 0xC4D2CE, 0}, {0xB9AE58, 0x7E8A36, 6},
            {0xB9AE58, 0x7E8A36, 6}, {0xAFA562, 0x7E8A36, 4}, {0x6FB03A, 0x3F7F22, 25}, {0x58A82E, 0x2C6B18, 90},
            {0x62AC30, 0x4C8A20, 90}, {0xDDCB92, 0x8A8A4A, 0}, {0xBE6B32, 0x8A8A4A, 0}, {0xA8763E, 0x7D8440, 20},
            {0x98C060, 0xE8B4CC, 30}, {0x74934F, 0x3C5C38, 65}, {0x8FB45E, 0x4C6A40, 1}, {0x8C8C88, 0x4C6A40, 0},
            {0xF3F7FA, 0x5E7A6C, 0}, {0xE2EEFA, 0x5E7A6C, 0}, {0xF3F7FA, 0x5E7A6C, 0}, {0xEDF2F4, 0x5E7A6C, 40},
            {0xA9BA5C, 0x7E8A36, 0}, {0xD0C18A, 0x8A8A4A, 1}, {0x85955A, 0x4F6348, 2},
            {0x3C5AC8, 0, 0}, {0xA8BEE8, 0, 0}, {0xE2D6A2, 0, 0}, {0xF2F0E4, 0, 0}, {0x8E8E8A, 0, 0},
            {0x3560B0, 0, 0}, {0x1C3C82, 0, 0}, {0x33588F, 0, 0}, {0x1C3768, 0, 0}, {0x9FB6D8, 0, 0}, {0x5F7BAE, 0, 0},
            {0x2F78B8, 0, 0}, {0x1C4E90, 0, 0}, {0x36A0C0, 0, 0},
            {0x4D8A62, 0, 0}, {0x52746F, 0, 0}, {0x42A8BC, 0, 0}, {0x5A9A96, 0, 0}, {0x38689A, 0, 0}, {0x4680B9, 0, 0}, {0x9DBC5B, 0x6E8A37, 0}, {0x4494BB, 0, 0}, {0x5CA844, 0x4F9C34, 4}};

    /** Colour of the ground cover (grass, snow, sand) of a biome. */
    public static int ground(int biome) {
        return BIOME[dev.tellus.engine.Biomes.isRiver(biome) ? dev.tellus.engine.Biomes.PLAINS : biome][0]; // (a bar in a river)
    }

    /** Colour of the tree crowns of a biome. */
    public static int leaves(int biome) {
        return BIOME[biome][1];
    }

    /** How much of the ground trees cover, in percent. */
    public static int trees(int biome) {
        return BIOME[biome][2];
    }

    /** A biome on a map, seen from above: ground cover with the trees over it. */
    public static int biome(int b) {
        if (dev.tellus.engine.Biomes.isRiver(b)) return 0xBDB59A; // (pebbles and sand of its bars)
        int g = BIOME[b][0], l = BIOME[b][1];
        double t = BIOME[b][2] / 100.0;
        return rgb(lerp(t, g >> 16 & 255, l >> 16 & 255), lerp(t, g >> 8 & 255, l >> 8 & 255), lerp(t, g & 255, l & 255));
    }

    /** Brightness k applied to a colour. */
    public static int shade(int rgb, double k) {
        int r = (int) Math.min(255, ((rgb >> 16) & 255) * k);
        int g = (int) Math.min(255, ((rgb >> 8) & 255) * k);
        int b = (int) Math.min(255, (rgb & 255) * k);
        return rgb(r, g, b);
    }

    /** Hill shading for light from the north-west: hx, hz are height differences over 2 * step blocks. */
    public static double light(double hx, double hz, double step) {
        return 1 - 0.55 * Math.tanh((hx + hz) / (2.0 * step) * 1.2);
    }

    private static double lerp(double t, double a, double b) {
        return a + (b - a) * t;
    }

    private static int rgb(double r, double g, double b) {
        return ((int) r << 16) | ((int) g << 8) | (int) b;
    }

    /**
     * Plates: each in a colour of its own (bluer under the sea), white borders of this half width in
     * blocks; red where they push up mountains, green where they pull apart. (Needs plateInfo to
     * have been called for the column.)
     */
    public static int plate(dev.tellus.engine.TerrainEngine.Column c, double border) {
        if (c.boundaryDistance < border) return 0xFFFFFF;
        long id = c.plateId;
        double r = 90 + ((id >>> 8) & 63), g = 90 + ((id >>> 16) & 63), b = 90 + ((id >>> 24) & 63);
        if (c.continent < 0) {
            r /= 2;
            g /= 2;
            b = Math.min(255, b + 60);
        }
        double up = Math.max(0, Math.min(1, c.uplift)), rift = Math.max(0, Math.min(1, c.rift));
        r += (230 - r) * up;
        g += (60 - g) * up;
        b += (40 - b) * up;
        g += (220 - g) * rift;
        return (int) r << 16 | (int) g << 8 | (int) b;
    }
}
