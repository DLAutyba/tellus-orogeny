package dev.tellus.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TreeShapesTest {
    /** How many logs hang together with the foot, side by side. */
    private static int joined(TreeShapes.Shape s) {
        Set<Integer> left = new HashSet<>();
        java.util.ArrayDeque<Integer> next = new java.util.ArrayDeque<>();
        for (int i = 0; i < s.logs().length; i += 4) {
            int k = (s.logs()[i] + 64) << 16 | (s.logs()[i + 1] + 64) << 8 | s.logs()[i + 2] + 64;
            if (s.logs()[i + 1] <= 0) next.add(k);
            else left.add(k);
        }
        int n = next.size();
        while (!next.isEmpty()) {
            int k = next.poll();
            for (int d : new int[] {1, -1, 1 << 8, -(1 << 8), 1 << 16, -(1 << 16)}) if (left.remove(k + d)) {
                n++;
                next.add(k + d);
            }
        }
        return n;
    }

    @Test
    void everyKindHasFourAgesOfSixteenShapesThatHoldTogether() {
        for (TreeShapes.Kind kind : TreeShapes.Kind.values()) {
            double before = 0;
            for (int age = 0; age < TreeShapes.AGES; age++) {
                Set<Integer> different = new HashSet<>();
                double high = 0;
                for (int k = 0; k < TreeShapes.SHAPES; k++) {
                    TreeShapes.Shape s = TreeShapes.get(kind, age, k);
                    String what = kind + " " + age + " " + k;
                    different.add(31 * Arrays.hashCode(s.logs()) + Arrays.hashCode(s.leaves()));
                    high += s.height();
                    boolean foot = false;
                    for (int i = 0; i < s.logs().length; i += 4) {
                        assertTrue(age > TreeShapes.HALF || kind == TreeShapes.Kind.BUSH || s.logs()[i + 3] >> 2 > TreeShapes.FULL, what + ": a whole block in a young tree");
                        foot |= s.logs()[i] == 0 && s.logs()[i + 1] == 0 && s.logs()[i + 2] == 0;
                        assertTrue(Math.max(Math.abs(s.logs()[i]), Math.abs(s.logs()[i + 2])) <= TreeShapes.WIDEST, what);
                    }
                    assertTrue(foot, what + " stands on nothing");
                    assertEquals(s.logs().length / 4, joined(s), what + ": wood that hangs in the air or by a corner");
                    for (int i = 0; i < s.leaves().length; i += 4) {
                        assertTrue(s.leaves()[i + 3] >= 1 && s.leaves()[i + 3] <= TreeShapes.LEAF_REACH, what + " has a leaf that would fall");
                        assertTrue(Math.max(Math.abs(s.leaves()[i]), Math.abs(s.leaves()[i + 2])) <= TreeShapes.WIDEST, what);
                    }
                    assertEquals(kind == TreeShapes.Kind.DEAD, s.leaves().length == 0, what);
                }
                // (Bushes and the smallest saplings have few ways to differ.)
                assertTrue(different.size() >= (kind == TreeShapes.Kind.BUSH || age == 0 ? 4 : 16), kind + " " + age + ": " + different.size() + " different shapes");
                assertTrue(high >= before, kind + " does not grow with age " + age);
                before = high;
            }
        }
    }
}
