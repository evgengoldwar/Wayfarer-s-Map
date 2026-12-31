package WayFarMap.client.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ColorInputTest {

    @Test
    void acceptsEntireHexColorWithOrWithoutHash() {
        assertEquals(0xFF8800, ColorInput.parse("#FF8800", true, 0));
        assertEquals(0xaabbcc, ColorInput.parse("AabBcC", true, 0));
        for (String invalid : new String[] { "", "#", "ab", "#abcdeg", "abcdef0", "-abcde", "abc#de" }) {
            assertEquals(-1, ColorInput.parse(invalid, true, 0));
        }
    }

    @Test
    void validatesPastesBeforeApplyingClampedDecimal() {
        for (int max : new int[] { 100, 255, 360 }) {
            assertEquals(52, ColorInput.parse("052", false, max));
            assertEquals(max, ColorInput.parse("99999999999999999999", false, max));
            for (String invalid : new String[] { "", "#FF8800", "12a", "999junk", "0.5" }) {
                assertEquals(-1, ColorInput.parse(invalid, false, max));
            }
        }
    }
}
