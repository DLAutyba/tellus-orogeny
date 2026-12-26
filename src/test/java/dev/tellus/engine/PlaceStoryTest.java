package dev.tellus.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PlaceStoryTest {
    @Test
    void everyPlaceHasANameAndAStoryWithTextsInBothLanguages() throws Exception {
        TerrainEngine e = new TerrainEngine(12345, EngineSettings.defaults());
        Path lang = Path.of("src/main/resources/assets/tellus_orogeny/lang");
        String ru = Files.readString(lang.resolve("ru_ru.json"), StandardCharsets.UTF_8), en = Files.readString(lang.resolve("en_us.json"), StandardCharsets.UTF_8);
        Map<PlaceStory.Kind, Integer> seen = new HashMap<>();
        for (int i = 0; i < 160; i++) {
            int x = (int) (Hash.unit(Hash.cell(1, i, 0)) * 40000 - 20000), z = (int) (Hash.unit(Hash.cell(1, i, 1)) * 40000 - 20000);
            PlaceStory.Story s = PlaceStory.tell(e, 99, x, z);
            seen.merge(s.kind(), 1, Integer::sum);
            assertEquals(s.name(), PlaceStory.place(e, 99, x, z).name());
            assertTrue(s.lines().size() >= 4);
            assertEquals(PlaceStory.CUT, s.ground().length);
            for (String text : new String[] {ru, en}) {
                assertTrue(text.contains("\"tellus_orogeny.page.kind." + s.kind().name().toLowerCase(java.util.Locale.ROOT) + "\""), s.kind().name());
                for (PlaceStory.Line l : s.lines()) assertTrue(text.contains("\"tellus_orogeny.page." + l.key() + "\""), l.key());
                assertTrue(text.contains("\"tellus_orogeny.name.a" + s.name().first() + "\"") && text.contains("\"tellus_orogeny.name.b" + s.name().middle() + "\"")
                        && text.contains("\"tellus_orogeny.name.c" + s.name().last() + "\""));
            }
        }
        System.out.println(seen);
        assertTrue(seen.size() >= 8, "kinds of places: " + seen);
    }

    @Test
    void aRangeKeepsItsNameFromOneStepToTheNext() {
        TerrainEngine e = new TerrainEngine(12345, EngineSettings.defaults());
        int changes = 0, steps = 0;
        for (int row = 0; row < 6; row++) {
            PlaceStory.Story last = null;
            for (int x = -4000; x < 4000; x += 40) {
                PlaceStory.Story s = PlaceStory.place(e, 99, x, row * 3000 - 9000);
                if (last != null && last.kind() == s.kind()) {
                    steps++;
                    if (!last.name().equals(s.name())) changes++;
                }
                last = s;
            }
        }
        System.out.println(changes + " new names on " + steps + " steps");
        assertTrue(changes < 0.05 * steps, changes + " new names on " + steps + " steps");
    }
}
