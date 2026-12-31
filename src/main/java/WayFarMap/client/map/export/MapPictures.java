package WayFarMap.client.map.export;

import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.Image;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

import org.lwjgl.Sys;

import WayFarMap.WayFarMap;

/**
 * The pictures of the map the mod made, in {@link MapExport#folder()}: listing them, reading them small enough to
 * show (however big they are), copying one to the clipboard, opening and deleting them.
 */
public final class MapPictures {

    /** Color under the see-through parts of a picture copied to the clipboard (many programs show them black). */
    private static final int BACKGROUND = 0xFF0C0E11;
    /** Longest side of a picture put on the clipboard: bigger ones go there smaller. */
    public static final int CLIPBOARD_MAX = 4096;

    /** One picture: a PNG file, or the folder of a page that zooms in a browser. */
    public static final class Picture {

        /** The file or the folder: what is deleted. */
        public final File root;
        /** A page for the browser, with its whole picture in {@link #image}. */
        public final boolean site;
        /** The picture at full detail. */
        public final File image;
        /** A small copy to show, or the picture itself. */
        public final File preview;
        public final String name;
        public final long modified;
        /** Bytes on disk, of everything in a page's folder. */
        public final long bytes;

        Picture(File root, boolean site, File image, File preview, long bytes) {
            this.root = root;
            this.site = site;
            this.image = image;
            this.preview = preview;
            String fileName = root.getName();
            this.name = site ? fileName : fileName.substring(0, fileName.length() - 4);
            this.modified = root.lastModified();
            this.bytes = bytes;
        }

        /** What to open: the page in a browser, or the picture. */
        public File openable() {
            return site ? new File(root, "index.html") : image;
        }
    }

    private static final Pattern COORDINATES = Pattern.compile("(-?[0-9]{1,10}),(-?[0-9]{1,10})");

    private MapPictures() {}

    private static boolean directory(File file) {
        return Files.isDirectory(file.toPath(), LinkOption.NOFOLLOW_LINKS);
    }

    private static boolean regular(File file) {
        return Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS);
    }

    private static boolean gallery(File folder) {
        File parent = folder.getAbsoluteFile()
            .getParentFile();
        return parent != null && directory(parent) && directory(folder);
    }

    /** The pictures, newest first; ones being written or half written are left out. */
    public static List<Picture> list(File folder) {
        List<Picture> pictures = new ArrayList<>();
        File[] files = gallery(folder) ? folder.listFiles() : null;
        if (files == null) {
            return pictures;
        }
        for (File file : files) {
            if (Thread.currentThread()
                .isInterrupted()) {
                break;
            }
            String name = file.getName();
            if (name.startsWith(".")) {
                continue;
            }
            if (regular(file) && name.toLowerCase(Locale.ROOT)
                .endsWith(".png")) {
                pictures.add(new Picture(file, false, file, file, file.length()));
            } else if (directory(file)) {
                File overview = new File(file, "overview.png");
                File preview = new File(file, "preview.png");
                // The page is written last: without it the export isn't done (or was stopped).
                boolean done = regular(new File(file, "index.html"));
                if (done && (regular(overview) || regular(preview))) {
                    File image = regular(overview) ? overview : preview;
                    pictures.add(new Picture(file, true, image, regular(preview) ? preview : image, size(file)));
                }
            }
        }
        pictures.sort((a, b) -> Long.compare(b.modified, a.modified));
        return pictures;
    }

    private static long size(File file) {
        if (!directory(file)) return regular(file) ? file.length() : 0;
        File[] children = file.listFiles();
        if (children == null) return 0;
        long total = 0;
        for (File child : children) {
            if (Thread.currentThread()
                .isInterrupted()) {
                break;
            }
            total += size(child);
        }
        return total;
    }

    /** Width and height of a picture from its header, or null if it can't be read. */
    public static int[] dimensions(File file) {
        try (ImageInputStream in = ImageIO.createImageInputStream(file)) {
            ImageReader reader = reader(in);
            if (reader == null) {
                return null;
            }
            try {
                return new int[] { reader.getWidth(0), reader.getHeight(0) };
            } finally {
                reader.dispose();
            }
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * The picture with its longer side at most {@code maxSide} pixels, read skipping pixels so even a picture far
     * bigger than the memory fits; null if it can't be read.
     */
    public static BufferedImage read(File file, int maxSide) {
        try (ImageInputStream in = ImageIO.createImageInputStream(file)) {
            ImageReader reader = reader(in);
            if (reader == null) {
                return null;
            }
            try {
                int longest = Math.max(reader.getWidth(0), reader.getHeight(0));
                int step = Math.max(1, (longest + maxSide - 1) / maxSide);
                ImageReadParam param = reader.getDefaultReadParam();
                param.setSourceSubsampling(step, step, 0, 0);
                return reader.read(0, param);
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            WayFarMap.LOG.warn("Could not read the map picture " + file, e);
            return null;
        }
    }

    private static ImageReader reader(ImageInputStream in) {
        if (in == null) {
            return null;
        }
        Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
        if (!readers.hasNext()) {
            return null;
        }
        ImageReader reader = readers.next();
        reader.setInput(in, true, true);
        return reader;
    }

    /**
     * Puts the picture on the clipboard (on a background thread: big pictures take a moment), on a dark background,
     * at most {@link #CLIPBOARD_MAX} pixels long. With the system's own tool first (PowerShell on Windows, osascript
     * on macOS, wl-copy or xclip on Linux): Java's clipboard is often unusable in the game (headless with lwjgl3ify,
     * and on Windows it hands the picture over only when pasted, which fails); it is the last try.
     *
     * @param done told on that thread: null if it worked, else why not
     */
    public static void copy(Picture picture, java.util.function.Consumer<String> done) {
        Thread thread = new Thread(() -> {
            File file = null;
            try {
                BufferedImage read = read(picture.image, CLIPBOARD_MAX);
                if (read == null) {
                    done.accept("unreadable");
                    return;
                }
                BufferedImage opaque = opaque(read);
                file = File.createTempFile("wayfarmap-copy", ".png");
                file.deleteOnExit();
                if (!ImageIO.write(opaque, "png", file)) {
                    done.accept("no PNG writer");
                    return;
                }
                String nativeFailure = copyWithSystem(file);
                if (nativeFailure == null) {
                    done.accept(null);
                    return;
                }
                if (GraphicsEnvironment.isHeadless()) {
                    done.accept(nativeFailure);
                    return;
                }
                Toolkit.getDefaultToolkit()
                    .getSystemClipboard()
                    .setContents(new ImageSelection(opaque), null);
                done.accept(null);
            } catch (Throwable t) {
                WayFarMap.LOG.warn("Could not copy the map picture", t);
                done.accept(t.getMessage() == null ? t.toString() : t.getMessage());
            } finally {
                if (file != null) {
                    file.delete();
                }
            }
        }, "WayFarMap copy picture");
        thread.setDaemon(true);
        thread.start();
    }

    /** The picture on the dark background, without see-through parts (many programs paste them black). */
    private static BufferedImage opaque(BufferedImage image) {
        BufferedImage opaque = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = opaque.createGraphics();
        g.setColor(new java.awt.Color(BACKGROUND, true));
        g.fillRect(0, 0, image.getWidth(), image.getHeight());
        g.drawImage(image, 0, 0, null);
        g.dispose();
        return opaque;
    }

    /** Puts the PNG file on the clipboard with the system's tool; null if it worked, else why not. */
    private static String copyWithSystem(File png) {
        String os = System.getProperty("os.name", "")
            .toLowerCase(Locale.ROOT);
        String path = png.getAbsolutePath();
        List<List<String>> tries = new ArrayList<>();
        if (os.contains("win")) {
            // Copies the picture itself into the clipboard, so it stays there after PowerShell ends.
            String script = "Add-Type -AssemblyName System.Windows.Forms; Add-Type -AssemblyName System.Drawing; "
                + "$i = [System.Drawing.Image]::FromFile('"
                + path.replace("'", "''")
                + "'); [System.Windows.Forms.Clipboard]::SetImage($i); $i.Dispose()";
            tries.add(Arrays.asList("powershell", "-NoProfile", "-NonInteractive", "-STA", "-Command", script));
        } else if (os.contains("mac")) {
            String escaped = path.replace("\\", "\\\\")
                .replace("\"", "\\\"");
            tries.add(
                Arrays.asList(
                    "osascript",
                    "-e",
                    "set the clipboard to (read (POSIX file \"" + escaped + "\") as \u00ABclass PNGf\u00BB)"));
        } else {
            if (System.getenv("WAYLAND_DISPLAY") != null) {
                tries.add(Arrays.asList("wl-copy", "--type", "image/png"));
            }
            tries.add(Arrays.asList("xclip", "-selection", "clipboard", "-t", "image/png", "-i", path));
        }
        String failure = "no clipboard tool";
        for (List<String> command : tries) {
            try {
                ProcessBuilder builder = new ProcessBuilder(command);
                // Not read: the tools may stay running to serve the clipboard (xclip, wl-copy), keeping a pipe open.
                builder.redirectOutput(ProcessBuilder.Redirect.INHERIT);
                builder.redirectError(ProcessBuilder.Redirect.INHERIT);
                String tool = command.get(0);
                if (tool.equals("wl-copy")) {
                    builder.redirectInput(png);
                }
                Process process = builder.start();
                if (!process.waitFor(20, TimeUnit.SECONDS)) {
                    process.destroy();
                    failure = tool + " took too long";
                } else if (process.exitValue() != 0) {
                    failure = tool + " failed (" + process.exitValue() + ")";
                } else {
                    return null;
                }
            } catch (IOException e) {
                failure = "no " + command.get(0) + " (install xclip or wl-clipboard)";
            } catch (InterruptedException e) {
                Thread.currentThread()
                    .interrupt();
                return "interrupted";
            }
        }
        WayFarMap.LOG.warn("Could not copy the map picture with the system's tool: {}", failure);
        return failure;
    }

    /** A picture for the clipboard. */
    private static final class ImageSelection implements Transferable {

        private final Image image;

        ImageSelection(Image image) {
            this.image = image;
        }

        @Override
        public DataFlavor[] getTransferDataFlavors() {
            return new DataFlavor[] { DataFlavor.imageFlavor };
        }

        @Override
        public boolean isDataFlavorSupported(DataFlavor flavor) {
            return DataFlavor.imageFlavor.equals(flavor);
        }

        @Override
        public Object getTransferData(DataFlavor flavor) throws UnsupportedFlavorException {
            if (!isDataFlavorSupported(flavor)) {
                throw new UnsupportedFlavorException(flavor);
            }
            return image;
        }
    }

    /** Opens the file (a picture, a page, a folder) with what the system uses for it. */
    public static void open(File file) {
        try {
            Class<?> desktopClass = Class.forName("java.awt.Desktop");
            Object desktop = desktopClass.getMethod("getDesktop")
                .invoke(null);
            desktopClass.getMethod("open", File.class)
                .invoke(desktop, file);
            return;
        } catch (Throwable ignored) {
            // No AWT desktop (common on Linux): LWJGL knows the platform's own way.
        }
        try {
            URI uri = file.toURI();
            Sys.openURL(uri.toString());
        } catch (Throwable t) {
            WayFarMap.LOG.warn("Couldn't open " + file, t);
        }
    }

    /** A single, explicitly selected PNG may predate the attribution in PngStream. */
    public static boolean delete(Picture picture) {
        return delete(MapExport.folder(), picture);
    }

    static boolean delete(File folder, Picture picture) {
        File root = picture.root;
        if (!gallery(folder) || !folder.getAbsoluteFile()
            .equals(
                root.getAbsoluteFile()
                    .getParentFile())) {
            return false;
        }
        if (!picture.site
            && (!regular(root) || root.lastModified() != picture.modified || root.length() != picture.bytes)) {
            return false;
        }
        return remove(root, picture.site, true);
    }

    /** Only delete positively identified exports. Leave ambiguous old PNGs and unfinished work alone. */
    public static int deleteAll() {
        return MapExport.running() ? 0 : deleteAll(MapExport.folder());
    }

    static int deleteAll(File folder) {
        File[] files = gallery(folder) ? folder.listFiles() : null;
        int deleted = 0;
        if (files != null) {
            for (File file : files) {
                if (remove(file, directory(file), false)) deleted++;
            }
        }
        return deleted;
    }

    private static boolean remove(File root, boolean site, boolean selected) {
        if (root.getName()
            .startsWith(".")) return false;
        try {
            if (site) {
                return directory(root) && removeSite(root);
            } else {
                if (!regular(root) || !root.getName()
                    .toLowerCase(Locale.ROOT)
                    .endsWith(".png") || !selected && !PngStream.isExport(root)) return false;
                Files.delete(root.toPath());
            }
            return true;
        } catch (IOException | SecurityException e) {
            WayFarMap.LOG.warn("Could not remove the map picture " + root, e);
            return false;
        }
    }

    /**
     * A file named like a tile may still be a user's picture. Check the exact file set against the script written
     * by TilePyramid before deleting anything. Never recursively delete a second, possibly different, listing.
     */
    private static boolean removeSite(File root) throws IOException {
        File script = new File(root, "map.js"), page = new File(root, "index.html"), tiles = new File(root, "tiles");
        File preview = new File(root, "preview.png"), overview = new File(root, "overview.png");
        boolean small = regular(preview), full = regular(overview);
        String[] contents = root.list();
        if (!regular(script) || !regular(page)
            || !directory(tiles)
            || !small && !full
            || contents == null
            || contents.length != 3 + (small ? 1 : 0) + (full ? 1 : 0)) return false;
        String[] dirs = tiles.list();
        if (dirs == null || dirs.length == 0 || dirs.length > Integer.SIZE + 1) return false;
        List<String[]> levels = new ArrayList<>();
        long count = 0;
        for (int i = 0; i < dirs.length; i++) {
            File dir = new File(tiles, String.valueOf(i));
            String[] names = directory(dir) ? dir.list() : null;
            if (names == null || names.length == 0) return false;
            levels.add(names);
            count += names.length;
        }
        // Two signed 32-bit coordinates and separators per tile, plus the title and fixed fields. Bound readLine
        // before opening an arbitrary map.js in a user's folder.
        if (script.length() > 65536 + 24 * count) return false;
        try (BufferedReader in = new BufferedReader(
            new InputStreamReader(
                Files.newInputStream(script.toPath(), LinkOption.NOFOLLOW_LINKS),
                StandardCharsets.UTF_8))) {
            if (!"var WFM = {".equals(in.readLine())) return false;
            for (String field : new String[] { "title", "mode", "tile", "pixelsPerBlock", "maxZoom", "background" }) {
                String line = in.readLine();
                if (line == null || !line.startsWith("  " + field + ": ") || !line.endsWith(",")) return false;
            }
            // The first viewer version only had overview.png, without an overview field. Newer sites always
            // have preview.png and announce the optional full-size image in the script.
            String line = in.readLine();
            if (small && full) {
                if (line == null || !line.startsWith("  overview: [") || !line.endsWith("],")) return false;
                line = in.readLine();
            }
            if (!"  levels: [".equals(line)) return false;
            for (int i = 0; i < levels.size(); i++) {
                File dir = new File(tiles, String.valueOf(i));
                if (!matchesLevel(dir, levels.get(i), in.readLine())) return false;
            }
            if (!"  ]".equals(in.readLine()) || !"};".equals(in.readLine()) || in.readLine() != null) return false;
        }
        for (int i = 0; i < levels.size(); i++) {
            File dir = new File(tiles, String.valueOf(i));
            if (!directory(root) || !directory(tiles) || !directory(dir)) return false;
            for (String name : levels.get(i)) Files.delete(new File(dir, name).toPath());
            Files.delete(dir.toPath());
        }
        Files.delete(tiles.toPath());
        if (small) Files.delete(preview.toPath());
        if (full) Files.delete(overview.toPath());
        Files.delete(page.toPath());
        Files.delete(script.toPath());
        Files.delete(root.toPath());
        return true;
    }

    /** One line per level: [x0,y0,x1,y1,...], including negative coordinates and sparse maps. */
    private static boolean matchesLevel(File dir, String[] names, String line) {
        if (line == null || !line.startsWith("    [") || !line.endsWith("],")) return false;
        Set<String> remaining = new HashSet<>(Arrays.asList(names));
        Matcher pair = COORDINATES.matcher(line);
        int start = 5, end = line.length() - 2;
        try {
            while (start < end) {
                if (!pair.region(start, end)
                    .lookingAt()) return false;
                String name = Integer.parseInt(pair.group(1)) + "_" + Integer.parseInt(pair.group(2)) + ".png";
                if (!remaining.remove(name) || !regular(new File(dir, name))) return false;
                if (pair.end() == end) return remaining.isEmpty();
                if (line.charAt(pair.end()) != ',') return false;
                start = pair.end() + 1;
            }
        } catch (NumberFormatException invalidCoordinate) {
            return false;
        }
        return false;
    }
}
