package dev.tellus.engine;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataInputStream;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Java leaves methods over 8000 bytes of bytecode uncompiled for good (HugeMethodLimit). One line
 * too many in a method that runs for every column makes the whole world many times slower.
 */
class MethodSizeTest {
    private static final int LIMIT = 7900;

    @Test
    void noMethodOfTheEngineIsTooLongToBeCompiled() throws IOException {
        for (Class<?> c : List.of(Hydrology.class, TerrainEngine.class, Surface.class, Climate.class, Biomes.class, Plates.class)) {
            int longest = 0;
            try (DataInputStream in = new DataInputStream(c.getResourceAsStream(c.getSimpleName() + ".class"))) {
                in.readInt(); // magic
                in.readInt(); // version
                int n = in.readUnsignedShort();
                String[] text = new String[n];
                for (int i = 1; i < n; i++) {
                    int tag = in.readUnsignedByte();
                    switch (tag) {
                        case 1 -> text[i] = in.readUTF();
                        case 7, 8, 16, 19, 20 -> in.readUnsignedShort();
                        case 15 -> in.skipNBytes(3);
                        case 5, 6 -> {
                            in.readLong();
                            i++; // takes two places
                        }
                        default -> in.readInt();
                    }
                }
                in.skipNBytes(6); // access, this, super
                in.skipNBytes(2L * in.readUnsignedShort()); // interfaces
                for (int part = 0; part < 2; part++) { // fields, then methods
                    for (int k = in.readUnsignedShort(); k > 0; k--) {
                        in.readUnsignedShort();
                        String name = text[in.readUnsignedShort()];
                        in.readUnsignedShort();
                        for (int a = in.readUnsignedShort(); a > 0; a--) {
                            boolean code = "Code".equals(text[in.readUnsignedShort()]);
                            int length = in.readInt();
                            if (code) {
                                in.readInt(); // stack, locals
                                int size = in.readInt();
                                length -= 8;
                                longest = Math.max(longest, size);
                                assertTrue(size < LIMIT, c.getSimpleName() + "." + name + " has " + size + " bytes of bytecode");
                            }
                            in.skipNBytes(length);
                        }
                    }
                }
            }
            assertTrue(longest > 100, "read nothing of " + c);
            System.out.println(c.getSimpleName() + ": longest method " + longest + " bytes");
        }
    }
}
