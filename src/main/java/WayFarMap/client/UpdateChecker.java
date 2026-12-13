package WayFarMap.client;

import java.io.InputStreamReader;
import java.io.Reader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import net.minecraft.client.Minecraft;
import net.minecraft.event.ClickEvent;
import net.minecraft.event.HoverEvent;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.ChatStyle;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.util.IChatComponent;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import WayFarMap.Config;
import WayFarMap.Tags;
import WayFarMap.WayFarMap;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;

/**
 * Tells in the chat, on joining a world, whether the mod is the latest release on GitHub: the installed and the new
 * version, with buttons to download it and to read what is new. The release is asked for once per game, in the
 * background; nothing is said when GitHub can't be reached.
 */
public final class UpdateChecker {

    public static final UpdateChecker INSTANCE = new UpdateChecker();

    /** {@link Config#updateCheck}: never, only when a new version is out, or on every world joined. */
    public static final int OFF = 0, ONLY_NEW = 1, ALWAYS = 2;

    private static final String REPOSITORY = "evgengoldwar/Wayfarer-s-Map";
    private static final String LATEST_RELEASE = "https://api.github.com/repos/" + REPOSITORY + "/releases/latest";
    private static final String RELEASES_PAGE = "https://github.com/" + REPOSITORY + "/releases";
    /** The mod's own jar among a release's files (not the dev or sources jar). */
    private static final Pattern MOD_JAR = Pattern.compile("(?i)^wayfarmap-[\\d.]+\\.jar$");
    /** Ticks after joining before the message: after the server's own greetings, not lost among them. */
    private static final int DELAY_TICKS = 60;
    /** How long to wait for GitHub's answer after joining, in ticks. */
    private static final int WAIT_TICKS = 20 * 30;

    /** What GitHub said, written by the checking thread. */
    private volatile String latest, releaseUrl, downloadUrl;
    private volatile boolean done;
    private boolean started;

    private boolean wasInWorld;
    /** Ticks until the message is shown; -1 when there is none to show. */
    private int countdown = -1;
    private int waited;

    private UpdateChecker() {}

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        boolean inWorld = mc.theWorld != null && mc.thePlayer != null;
        if (inWorld && !wasInWorld && Config.updateCheck != OFF) {
            // A world joined (a change of dimension keeps a world all along).
            start();
            countdown = DELAY_TICKS;
            waited = 0;
        }
        wasInWorld = inWorld;
        if (!inWorld || countdown < 0) {
            return;
        }
        if (countdown > 0) {
            countdown--;
            return;
        }
        if (!done) {
            if (++waited > WAIT_TICKS) {
                countdown = -1;
            }
            return;
        }
        countdown = -1;
        if (latest != null && Config.updateCheck != OFF) {
            tell(mc);
        }
    }

    /** Asks GitHub for the latest release, once per game, on its own thread. */
    private synchronized void start() {
        if (started) {
            return;
        }
        started = true;
        Thread thread = new Thread(this::fetch, "WayFarMap update check");
        thread.setDaemon(true);
        thread.start();
    }

    private void fetch() {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(LATEST_RELEASE).openConnection();
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(10000);
            connection.setRequestProperty("Accept", "application/vnd.github+json");
            connection.setRequestProperty("User-Agent", "WayFarMap/" + Tags.VERSION);
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                WayFarMap.LOG.info("Update check: GitHub answered {}", connection.getResponseCode());
                return;
            }
            JsonObject release;
            try (Reader reader = new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8)) {
                release = new JsonParser().parse(reader)
                    .getAsJsonObject();
            }
            String tag = text(release, "tag_name");
            if (tag == null || tag.isEmpty()) {
                return;
            }
            String page = text(release, "html_url");
            String jar = null;
            JsonElement assets = release.get("assets");
            if (assets != null && assets.isJsonArray()) {
                for (JsonElement asset : (JsonArray) assets) {
                    if (asset.isJsonObject() && MOD_JAR.matcher(String.valueOf(text(asset.getAsJsonObject(), "name")))
                        .matches()) {
                        jar = text(asset.getAsJsonObject(), "browser_download_url");
                        break;
                    }
                }
            }
            releaseUrl = page != null ? page : RELEASES_PAGE;
            downloadUrl = jar != null ? jar : releaseUrl;
            latest = tag;
        } catch (Exception e) {
            WayFarMap.LOG.info("Update check: GitHub could not be reached ({})", e.toString());
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
            done = true;
        }
    }

    private static String text(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value == null || value.isJsonNull() ? null : value.getAsString();
    }

    /**
     * The message, short: one line when this is the latest version or a test build, two when a new one is out (the
     * versions and the buttons). Versions are shown by their numbers; the whole build name is in the tooltip.
     */
    private void tell(Minecraft mc) {
        String installed = Tags.VERSION;
        String base = numbersOf(installed), newest = numbersOf(latest);
        String suffix = buildOf(installed);
        int compared = compare(base, newest);
        if (compared < 0) {
            say(
                mc,
                prefix().appendSibling(colored("\u2191 ", EnumChatFormatting.GOLD))
                    .appendSibling(colored(Lang.format("wayfarmap.update.available") + " ", EnumChatFormatting.GOLD))
                    .appendSibling(bold(newest, EnumChatFormatting.GREEN)));
            IChatComponent line = new ChatComponentText("   ")
                .appendSibling(
                    withHover(
                        colored(base, EnumChatFormatting.RED),
                        Lang.format("wayfarmap.update.installed") + " " + installed))
                .appendSibling(colored(" \u2192 ", EnumChatFormatting.DARK_GRAY))
                .appendSibling(
                    withHover(
                        colored(newest, EnumChatFormatting.GREEN),
                        Lang.format("wayfarmap.update.new") + " " + latest))
                .appendSibling(new ChatComponentText("   "))
                .appendSibling(
                    button(
                        Lang.format("wayfarmap.update.download"),
                        EnumChatFormatting.GREEN,
                        downloadUrl,
                        Lang.format("wayfarmap.update.download.hover", newest)))
                .appendSibling(new ChatComponentText(" "))
                .appendSibling(
                    button(
                        Lang.format("wayfarmap.update.notes"),
                        EnumChatFormatting.AQUA,
                        releaseUrl,
                        Lang.format("wayfarmap.update.notes.hover")));
            say(mc, line);
            return;
        }
        if (Config.updateCheck != ALWAYS) {
            return;
        }
        String details = Lang.format("wayfarmap.update.full", installed) + "\n"
            + Lang.format("wayfarmap.update.release", latest);
        if (!suffix.isEmpty() || compared > 0) {
            // Built from the sources: a branch or commits after the release.
            IChatComponent message = prefix().appendSibling(colored("\u2699 ", EnumChatFormatting.YELLOW))
                .appendSibling(colored(Lang.format("wayfarmap.update.dev") + " ", EnumChatFormatting.YELLOW))
                .appendSibling(withHover(colored(base, EnumChatFormatting.WHITE), details));
            if (!suffix.isEmpty()) {
                message.appendSibling(withHover(colored(" (" + suffix + ")", EnumChatFormatting.DARK_GRAY), details));
            }
            say(mc, message);
            return;
        }
        say(
            mc,
            prefix().appendSibling(colored("\u2714 ", EnumChatFormatting.GREEN))
                .appendSibling(colored(Lang.format("wayfarmap.update.version") + " ", EnumChatFormatting.GRAY))
                .appendSibling(withHover(colored(base, EnumChatFormatting.WHITE), details))
                .appendSibling(colored(" \u2014 " + Lang.format("wayfarmap.update.latest"), EnumChatFormatting.GREEN)));
    }

    /** "[Wayfarer's Map] " in front of the message. */
    private static IChatComponent prefix() {
        return colored("[", EnumChatFormatting.DARK_GRAY)
            .appendSibling(colored("Wayfarer's Map", EnumChatFormatting.AQUA))
            .appendSibling(colored("] ", EnumChatFormatting.DARK_GRAY));
    }

    private static IChatComponent bold(String text, EnumChatFormatting color) {
        return new ChatComponentText(text).setChatStyle(
            new ChatStyle().setColor(color)
                .setBold(true));
    }

    /** The text with a tooltip. */
    private static IChatComponent withHover(IChatComponent text, String hover) {
        text.getChatStyle()
            .setChatHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, colored(hover, EnumChatFormatting.GRAY)));
        return text;
    }

    /** The numbers of a version: "0.0.27" of "0.0.27-setup.6+b88efcf4ef". */
    static String numbersOf(String version) {
        Matcher matcher = NUMBERS.matcher(version == null ? "" : version);
        return matcher.find() ? matcher.group(1) : String.valueOf(version);
    }

    /**
     * What a build adds to its version, short: "setup +6" of "0.0.27-setup.6+b88efcf4ef" (the branch and the commits
     * after the release); empty for a release.
     */
    static String buildOf(String version) {
        if (version == null) {
            return "";
        }
        Matcher matcher = NUMBERS.matcher(version);
        if (!matcher.find()) {
            return "";
        }
        String rest = version.substring(matcher.end());
        int plus = rest.indexOf('+');
        String pre = (plus >= 0 ? rest.substring(0, plus) : rest).replaceAll("^[-.]+", "");
        if (pre.isEmpty()) {
            return plus >= 0 ? rest.substring(plus + 1) : "";
        }
        Matcher commits = BRANCH_COMMITS.matcher(pre);
        return commits.matches() ? commits.group(1) + " +" + commits.group(2) : pre;
    }

    private static final Pattern BRANCH_COMMITS = Pattern.compile("(.+)\\.(\\d+)");

    /** "[text]" that opens {@code url} when clicked, with a tooltip. */
    private static IChatComponent button(String text, EnumChatFormatting color, String url, String hover) {
        ChatStyle style = new ChatStyle().setColor(color)
            .setChatClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, url))
            .setChatHoverEvent(
                new HoverEvent(
                    HoverEvent.Action.SHOW_TEXT,
                    colored(hover, EnumChatFormatting.GRAY).appendSibling(
                        new ChatComponentText("\n" + url)
                            .setChatStyle(new ChatStyle().setColor(EnumChatFormatting.DARK_GRAY)))));
        return new ChatComponentText("[" + text + "]").setChatStyle(style);
    }

    private static IChatComponent colored(String text, EnumChatFormatting color) {
        return new ChatComponentText(text).setChatStyle(new ChatStyle().setColor(color));
    }

    private static void say(Minecraft mc, IChatComponent message) {
        if (mc.ingameGUI != null) {
            mc.ingameGUI.getChatGUI()
                .printChatMessage(message);
        }
    }

    private static final Pattern NUMBERS = Pattern.compile("(\\d+(?:\\.\\d+)*)");

    /** Compares two versions by their numbers (0.0.27 &lt; 0.0.28 &lt; 0.1.0), ignoring a "v" or suffix. */
    static int compare(String a, String b) {
        int[] x = numbers(a), y = numbers(b);
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? x[i] : 0, q = i < y.length ? y[i] : 0;
            if (p != q) {
                return Integer.compare(p, q);
            }
        }
        return 0;
    }

    private static int[] numbers(String version) {
        Matcher matcher = NUMBERS.matcher(version == null ? "" : version);
        if (!matcher.find()) {
            return new int[0];
        }
        String[] parts = matcher.group(1)
            .split("\\.");
        int[] numbers = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try {
                numbers[i] = Integer.parseInt(parts[i]);
            } catch (NumberFormatException e) {
                numbers[i] = Integer.MAX_VALUE;
            }
        }
        return numbers;
    }
}
