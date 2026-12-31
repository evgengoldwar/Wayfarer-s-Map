package WayFarMap.client;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.Properties;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

@ResourceLock("dev-report")
class ScenarioSelectionTest {

    @AfterEach
    void reset() {
        TestSettings.from(new Properties());
    }

    @Test
    void invalidFilterDoesNotSelectAllControllers() {
        Properties p = new Properties();
        p.setProperty("auto", "true");
        p.setProperty("multiblocks", "ALL");
        p.setProperty("multiRegex", "[");
        TestSettings.from(p);
        assertFalse(TestSettings.auto);
        assertFalse(TestSettings.multiOn());
        p.setProperty("multiRegex", "^machine:");
        TestSettings.from(p);
        assertTrue(TestSettings.auto);
        assertTrue(TestSettings.multiOf("machine", "machine:pump", "Pump"));
        assertFalse(TestSettings.multiOf("other", "other:pump", "Other"));
        p.setProperty("multiblocks", "CHOSEN");
        p.setProperty("regex", "[");
        TestSettings.from(p);
        assertFalse(TestSettings.auto);
        assertFalse(TestSettings.multiOn());
    }

    @Test
    void noMatchingControllersCannotProduceAnEmptyReport() throws IOException {
        boolean grid = AllBlocksTest.NO_GRID, nature = AllBlocksTest.NATURE_ON, multi = AllBlocksTest.MULTI_ON;
        try {
            AllBlocksTest.NO_GRID = true;
            AllBlocksTest.NATURE_ON = false;
            AllBlocksTest.MULTI_ON = true;
            assertThrows(IOException.class, new AllBlocksTest()::plan);
            // A second enabled scene supplies real shots even when the optional multiblocks are empty.
            AllBlocksTest.NATURE_ON = true;
            new AllBlocksTest().plan();
        } finally {
            AllBlocksTest.NO_GRID = grid;
            AllBlocksTest.NATURE_ON = nature;
            AllBlocksTest.MULTI_ON = multi;
        }
    }
}
