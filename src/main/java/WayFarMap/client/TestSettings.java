package WayFarMap.client;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * What the 3D map test is to do, as its settings screen ({@link GuiTestSettings}) sets it, kept in
 * {@value #FILE} in the test's folder: the blocks to test (whole mods, whole blocks with all their kinds, single
 * kinds; none for no grid of blocks), whether to build the lighting scene and the natural patch, the time of day
 * of the shots, and whether to close the game at the end.
 */
final class TestSettings {

    static final String FILE = "TestSettings.properties";

    /** The mods ({@code minecraft}, {@link #FLUIDS} for every fluid) whose every block is tested. */
    static final Set<String> mods = new TreeSet<>();
    /** The blocks ({@code mod:name}, {@code fluid:name}) tested with every kind. */
    static final Set<String> blocks = new TreeSet<>();
    /** Single kinds ({@code mod:name@meta}). */
    static final Set<String> kinds = new TreeSet<>();
    /** A regular expression over the block's id with its kind or its shown name, for what the lists can't say. */
    static String only = "";
    /** Whether the lighting scene and the natural patch are built and photographed; off as they start. */
    static boolean scene, nature;
    static boolean quit;

    /** The time of day of the shots: by day, by night, or by day with a few by night as well. */
    enum Time {

        DAY,
        NIGHT,
        BOTH;

        Time next() {
            return values()[(ordinal() + 1) % values().length];
        }
    }

    static Time time = Time.BOTH;

    /** The group fluids are shown in, as if a mod. */
    static final String FLUIDS = "~fluids";

    private static Pattern onlyPattern;

    private TestSettings() {}

    /** Whether only some blocks are tested (else every block of every mod). */
    static boolean partial() {
        return !mods.isEmpty() || !blocks.isEmpty() || !kinds.isEmpty() || onlyPattern != null;
    }

    static boolean sceneOn() {
        return scene;
    }

    static boolean natureOn() {
        return nature;
    }

    /** Whether a run would test nothing: no block chosen, no scene, no natural patch. */
    static boolean nothing() {
        return !partial() && !scene && !nature;
    }

    /** A block's id without its kind: {@code mod:name} for {@code mod:name@meta}, a fluid's label as it is. */
    static String block(String label) {
        int at = label.lastIndexOf('@');
        return at < 0 ? label : label.substring(0, at);
    }

    /** Whether the kind is tested: its mod, its block or itself chosen, or the expression finds it. */
    static boolean selected(String group, String label, String shown) {
        if (!partial()) {
            return false;
        }
        if (mods.contains(group) || blocks.contains(block(label)) || kinds.contains(label)) {
            return true;
        }
        return onlyPattern != null && (onlyPattern.matcher(label)
            .find()
            || onlyPattern.matcher(shown)
                .find());
    }

    /** What was chosen, for the log. */
    static String describe() {
        if (!partial()) {
            return "no blocks";
        }
        return mods.size() + " mods, "
            + blocks.size()
            + " blocks, "
            + kinds.size()
            + " kinds"
            + (onlyPattern != null ? ", matching " + onlyPattern.pattern() : "");
    }

    /** Sets {@link #only}; false (and nothing changed) if it isn't a regular expression. */
    static boolean setOnly(String text) {
        String t = text == null ? "" : text.trim();
        Pattern p;
        try {
            p = t.isEmpty() ? null : Pattern.compile(t, Pattern.CASE_INSENSITIVE);
        } catch (RuntimeException e) {
            return false;
        }
        only = t;
        onlyPattern = p;
        return true;
    }

    static void load(File dir) {
        Properties p = new Properties();
        File f = new File(dir, FILE);
        if (f.isFile()) {
            try (Reader r = new InputStreamReader(new FileInputStream(f), "UTF-8")) {
                p.load(r);
            } catch (IOException e) {
                System.out.println("[wayfarmap allblocks] could not read " + f + ": " + e);
            }
        }
        from(p);
    }

    /** The settings from a file's lines; those not there as they start. */
    static void from(Properties p) {
        fill(mods, p.getProperty("mods", ""));
        fill(blocks, p.getProperty("blocks", ""));
        fill(kinds, p.getProperty("kinds", ""));
        if (!setOnly(p.getProperty("only", ""))) {
            System.out.println("[wayfarmap allblocks] not a regular expression, left out: " + p.getProperty("only"));
            setOnly("");
        }
        scene = on(p.getProperty("scene"));
        nature = on(p.getProperty("nature"));
        quit = Boolean.parseBoolean(
            p.getProperty("quit", "false")
                .trim());
        try {
            time = Time.valueOf(
                p.getProperty("time", "BOTH")
                    .trim()
                    .toUpperCase());
        } catch (IllegalArgumentException e) {
            time = Time.BOTH;
        }
    }

    static void save(File dir) {
        Properties p = new Properties();
        p.setProperty("mods", String.join(",", mods));
        p.setProperty("blocks", String.join(",", blocks));
        p.setProperty("kinds", String.join(",", kinds));
        p.setProperty("only", only);
        p.setProperty("scene", String.valueOf(scene));
        p.setProperty("nature", String.valueOf(nature));
        p.setProperty("quit", String.valueOf(quit));
        p.setProperty("time", time.name());
        File f = new File(dir, FILE);
        try (Writer w = new OutputStreamWriter(new FileOutputStream(f), "UTF-8")) {
            p.store(w, "Wayfarer's Map test: set on the test's screen (Test settings), no need to edit");
        } catch (IOException e) {
            System.out.println("[wayfarmap allblocks] could not write " + f + ": " + e);
        }
    }

    private static void fill(Set<String> set, String list) {
        set.clear();
        for (String s : list.split(",")) {
            if (!s.trim()
                .isEmpty()) {
                set.add(s.trim());
            }
        }
    }

    /** A part's setting: true (or ON, as earlier versions had it) is on, anything else off. */
    private static boolean on(String v) {
        if (v == null) {
            return false;
        }
        String t = v.trim();
        return t.equalsIgnoreCase("true") || t.equalsIgnoreCase("on");
    }
}
