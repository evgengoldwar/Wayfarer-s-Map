package WayFarMap.client.gui;

/** Paste bypasses the key filter. Invalid or incomplete input must leave the current color unchanged. */
final class ColorInput {

    private ColorInput() {}

    static int parse(String text, boolean hex, int max) {
        int start = hex && text.startsWith("#") ? 1 : 0;
        if (text.isEmpty() || hex && text.length() - start != 6) {
            return -1;
        }
        int radix = hex ? 16 : 10;
        int value = 0;
        for (int i = start; i < text.length(); i++) {
            int digit = Character.digit(text.charAt(i), radix);
            if (digit < 0) {
                return -1;
            }
            value = value * radix + digit;
            if (!hex) {
                value = Math.min(max, value);
            }
        }
        return value;
    }
}
