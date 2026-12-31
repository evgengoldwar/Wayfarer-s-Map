package WayFarMap.client;

import java.io.File;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import WayFarMap.io.SafeFile;

/**
 * What the 3D map test is to do, as its settings screen ({@link GuiTestSettings}) sets it, kept in
 * {@value #FILE} in the test's folder: the blocks to test (whole mods, whole blocks with all their kinds, single
 * kinds; none for no grid of blocks), whether to build the natural patch, which multiblocks to build (of the blocks
 * chosen, of every mod, of some mods), whether to run
 * the camera bench, whether to
 * start by itself and close the game
 * at the end, and the time of day of the shots.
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
    static String regex = "";
    /** Whether the natural patch is built and photographed; off as it starts. */
    static boolean nature;

    /** Which multiblocks are built whole and photographed, each on its own. */
    enum Multi {

        /** None. */
        OFF,
        /** Those whose controller is among the blocks chosen; every one of the game if none is chosen. */
        CHOSEN,
        /** Every one of every mod, whatever blocks are chosen. */
        ALL,
        /** Every one of the mods in {@link #multiMods}, whatever blocks are chosen. */
        MODS;

        Multi next() {
            return values()[(ordinal() + 1) % values().length];
        }
    }

    /** Which multiblocks are built; none as it starts. */
    static Multi multiblocks = Multi.OFF;
    /** The mods whose every multiblock is built, for {@link Multi#MODS}. */
    static final Set<String> multiMods = new TreeSet<>();
    /**
     * Whether the game itself is photographed from the map's every close view, to compare with the map's; on as it
     * starts.
     */
    static boolean game = true;
    /** Whether the camera bench and the camera moves run after the grid's shots; off as it starts. */
    static boolean bench;
    /** Optional HUD and 2D map exercise after a normal scenario. Set only in the file. */
    static boolean sweep;
    /** Whether a run starts by itself once the game is up, without pressing Start, and closes the game at the end. */
    static boolean auto;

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

    private static Pattern regexPattern;
    /**
     * A regular expression over a multiblock's controller (its id with its kind, or its shown name): only those it
     * finds are built, whatever else chooses them. Empty for all; set in the file only.
     */
    static String multiRegex = "";

    private static Pattern multiPattern;

    private TestSettings() {}

    /** Whether only some blocks are tested (else every block of every mod). */
    static boolean partial() {
        return !mods.isEmpty() || !blocks.isEmpty() || !kinds.isEmpty() || regexPattern != null;
    }

    static boolean natureOn() {
        return nature;
    }

    /** Whether any multiblock is to be built: on, and for {@link Multi#MODS} some mod ticked. */
    static boolean multiOn() {
        return multiblocks != Multi.OFF && (multiblocks != Multi.MODS || !multiMods.isEmpty());
    }

    /** Whether the multiblock a block of this mod controls is built (its controller already among the candidates). */
    static boolean multiOf(String group, String label, String shown) {
        if (multiPattern != null && !multiPattern.matcher(label)
            .find()
            && !multiPattern.matcher(shown)
                .find()) {
            return false;
        }
        switch (multiblocks) {
            case CHOSEN:
                return !partial() || selected(group, label, shown);
            case ALL:
                return true;
            case MODS:
                return multiMods.contains(group);
            default:
                return false;
        }
    }

    /** Whether a run would test nothing: no block chosen, no natural patch, no multiblocks. */
    static boolean nothing() {
        return !partial() && !nature && !multiOn();
    }

    /** An explicit but unmatched grid selector must not produce a successful empty run. */
    static void checkSelection(int entries) throws IOException {
        if (partial() && entries == 0) {
            throw new IOException("No blocks matched the selected grid. Check the comma-separated lists in " + FILE);
        }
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
        return regexPattern != null && (regexPattern.matcher(label)
            .find()
            || regexPattern.matcher(shown)
                .find());
    }

    /** What was chosen, for the log. */
    static String describe() {
        String multi = !multiOn() ? ""
            : multiblocks == Multi.MODS ? ", the multiblocks of " + String.join(" ", multiMods)
                : multiblocks == Multi.ALL || !partial() ? ", every multiblock" : ", their multiblocks";
        if (multiPattern != null && multiOn()) {
            multi += " matching " + multiPattern.pattern();
        }
        if (!partial()) {
            return "no blocks" + multi;
        }
        return mods.size() + " mods, "
            + blocks.size()
            + " blocks, "
            + kinds.size()
            + " kinds"
            + (regexPattern != null ? ", matching " + regexPattern.pattern() : "")
            + multi;
    }

    /** Sets {@link #regex}; false (and nothing changed) if it isn't a regular expression. */
    static boolean setRegex(String text) {
        String t = text == null ? "" : text.trim();
        Pattern p;
        try {
            p = t.isEmpty() ? null : Pattern.compile(t, Pattern.CASE_INSENSITIVE);
        } catch (RuntimeException e) {
            return false;
        }
        regex = t;
        regexPattern = p;
        return true;
    }

    static void load(File dir) {
        Properties p = new Properties();
        File f = new File(dir, FILE);
        if (f.isFile()) {
            try (Reader r = Files.newBufferedReader(f.toPath(), StandardCharsets.UTF_8)) {
                p.load(r);
            } catch (IOException | IllegalArgumentException e) {
                p.clear(); // A partial profile must not start a run automatically.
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
        // "only" is what it was called before.
        String re = p.getProperty("regex", p.getProperty("only", ""));
        boolean validGrid = setRegex(re);
        if (!validGrid) {
            System.out.println("[wayfarmap allblocks] not a regular expression, left out: " + re);
            setRegex("");
        }
        bench = on(p.getProperty("bench"));
        sweep = on(p.getProperty("sweep"));
        auto = validGrid && on(p.getProperty("auto", p.getProperty("quit"))); // "quit" was its half for the end
        nature = on(p.getProperty("nature"));
        game = !"false".equalsIgnoreCase(
            p.getProperty("game", "true")
                .trim());
        multiblocks = multi(p.getProperty("multiblocks"));
        // A missing CHOSEN filter means all controllers. Invalid input must not broaden a run.
        if (!validGrid && multiblocks == Multi.CHOSEN) multiblocks = Multi.OFF;
        String mre = p.getProperty("multiRegex", "")
            .trim();
        try {
            multiPattern = mre.isEmpty() ? null : Pattern.compile(mre, Pattern.CASE_INSENSITIVE);
            multiRegex = mre;
        } catch (RuntimeException e) {
            System.out.println("[wayfarmap allblocks] not a regular expression, left out: " + mre);
            auto = false;
            multiblocks = Multi.OFF;
            multiPattern = null;
            multiRegex = "";
        }
        fill(multiMods, p.getProperty("multiMods", ""));
        try {
            time = Time.valueOf(
                p.getProperty("time", "BOTH")
                    .trim()
                    .toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            time = Time.BOTH;
        }
    }

    static Properties settings() {
        Properties p = new Properties();
        p.setProperty("mods", String.join(",", mods));
        p.setProperty("blocks", String.join(",", blocks));
        p.setProperty("kinds", String.join(",", kinds));
        p.setProperty("regex", regex);
        p.setProperty("bench", String.valueOf(bench));
        p.setProperty("sweep", String.valueOf(sweep));
        p.setProperty("auto", String.valueOf(auto));
        p.setProperty("nature", String.valueOf(nature));
        p.setProperty("game", String.valueOf(game));
        p.setProperty("multiblocks", multiblocks.name());
        p.setProperty("multiMods", String.join(",", multiMods));
        p.setProperty("multiRegex", multiRegex);
        p.setProperty("time", time.name());
        return p;
    }

    static void save(File dir) {
        Properties p = settings();
        File f = new File(dir, FILE);
        try {
            SafeFile.replace(f, output -> {
                try (Writer w = new OutputStreamWriter(output, StandardCharsets.UTF_8)) {
                    p.store(w, "Wayfarer's Map test: set on the test's screen (Test settings), no need to edit");
                }
            });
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

    /** The multiblocks setting: OFF, CHOSEN, ALL or MODS; true (as it was before) is CHOSEN. */
    private static Multi multi(String v) {
        if (on(v)) {
            return Multi.CHOSEN;
        }
        try {
            return v == null ? Multi.OFF
                : Multi.valueOf(
                    v.trim()
                        .toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return Multi.OFF;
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
