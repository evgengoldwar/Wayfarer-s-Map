package WayFarMap.client.map.export;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MapPicturesTest implements TilePyramid.Source, TilePyramid.Progress {

    @TempDir
    Path folder;

    @Override
    public int tileSize() {
        return 2;
    }

    @Override
    public int threads() {
        return 1;
    }

    private Set<Long> tiles = Collections.singleton(TilePyramid.key(-1, 0));

    @Override
    public Set<Long> tiles() {
        return tiles;
    }

    @Override
    public int[] render(int x, int y) {
        return new int[] { 0xff123456, 0, 0, 0 };
    }

    private boolean cancelLastBand;
    private volatile boolean cancelled;

    @Override
    public boolean cancelled() {
        return cancelled;
    }

    @Override
    public void progress(long done, long total) {
        if (cancelLastBand && done == 2) cancelled = true;
    }

    private Path site(Path root) throws IOException {
        TilePyramid.write(this, new TilePyramid.Info(), root.toFile(), this);
        return root;
    }

    @Test
    void onlyRecognisedExportsAreRemovedInBulk() throws IOException {
        Path gallery = Files.createDirectory(folder.resolve("gallery"));
        Path png = gallery.resolve("picture.png");
        TilePyramid.writePicture(this, png.toFile(), this);
        assertEquals(
            0xff123456,
            ImageIO.read(png.toFile())
                .getRGB(0, 0));
        Path web = site(gallery.resolve("site"));
        Path legacy = gallery.resolve("World_3d_1px_2026-01-02_03.04.05.png");
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB), "png", legacy.toFile());
        Path notes = Files.createFile(gallery.resolve("notes.txt"));
        Path temp = Files.createFile(gallery.resolve(".picture.png-123.tmp"));
        Path unknown = Files.createDirectories(gallery.resolve("other/nested"));
        Path partial = Files.createDirectories(gallery.resolve(".picture.png.tiles"));
        Path nonMap = Files.createDirectory(gallery.resolve("photos"));
        Files.createFile(nonMap.resolve("preview.png"));
        Files.createFile(nonMap.resolve("index.html"));
        Files.createFile(nonMap.resolve("map.js"));
        assertEquals(2, MapPictures.deleteAll(gallery.toFile()));
        assertFalse(Files.exists(png));
        assertFalse(Files.exists(web));
        assertTrue(Files.exists(notes));
        assertTrue(Files.exists(temp));
        assertTrue(Files.exists(unknown));
        assertTrue(Files.exists(partial));
        assertTrue(Files.exists(nonMap.resolve("index.html")));
        assertTrue(Files.exists(legacy));
        assertEquals(0, MapPictures.deleteAll(gallery.toFile()));

        // Old PNGs have no attribution. Explicit selection in the gallery may still remove one.
        MapPictures.Picture picture = MapPictures.list(gallery.toFile())
            .stream()
            .filter(p -> p.root.equals(legacy.toFile()))
            .findFirst()
            .get();
        assertFalse(MapPictures.delete(folder.toFile(), picture));
        assertTrue(MapPictures.delete(gallery.toFile(), picture));
        assertFalse(Files.exists(legacy));
    }

    @Test
    void anUnrelatedFileInASiteProtectsTheEntireDirectory() throws IOException {
        Path web = site(folder.resolve("site"));
        Path keep = Files.createFile(web.resolve("tiles/0/notes.txt"));
        assertEquals(0, MapPictures.deleteAll(folder.toFile()));
        assertTrue(Files.isRegularFile(keep));
        assertTrue(Files.isRegularFile(web.resolve("index.html")));
        assertTrue(Files.isRegularFile(web.resolve("tiles/0/-1_0.png")));
    }

    @ParameterizedTest
    @ValueSource(strings = { "0/2025_11.png", "24/2025_11.png", "0/-1_1.png" })
    void unknownTileOrLevelProtectsBothExplicitAndBulkDeletion(String extra) throws IOException {
        Path web = site(folder.resolve("site"));
        Path keep = web.resolve("tiles")
            .resolve(extra);
        Files.createDirectories(keep.getParent());
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB), "png", keep.toFile());
        MapPictures.Picture picture = MapPictures.list(folder.toFile())
            .get(0);
        assertFalse(MapPictures.delete(folder.toFile(), picture));
        assertEquals(0, MapPictures.deleteAll(folder.toFile()));
        assertTrue(Files.isRegularFile(keep));
        assertTrue(Files.isRegularFile(web.resolve("tiles/0/-1_0.png")));
    }

    @Test
    void replacementWithSameFileCountAndBrokenManifestAreNotExports() throws IOException {
        Path web = site(folder.resolve("site"));
        Path keep = Files.move(web.resolve("tiles/0/-1_0.png"), web.resolve("tiles/0/2025_11.png"));
        Path other = site(folder.resolve("truncated"));
        Path script = other.resolve("map.js");
        Files.write(script, "var WFM = {\n  levels: [\n    [-1,0],\n".getBytes(StandardCharsets.UTF_8));
        assertEquals(0, MapPictures.deleteAll(folder.toFile()));
        assertTrue(Files.isRegularFile(keep));
        assertTrue(Files.isRegularFile(script));
    }

    @Test
    void ordinarySparseLevelsAndLegacySiteWithoutPreviewAreStillRemovable() throws IOException {
        tiles = new HashSet<>(Arrays.asList(TilePyramid.key(-5, 3), TilePyramid.key(0, -2)));
        Path web = site(folder.resolve("levels"));
        assertTrue(Files.isRegularFile(web.resolve("tiles/1/-3_1.png")));
        Path old = site(folder.resolve("legacy"));
        Files.delete(old.resolve("preview.png"));
        Path script = old.resolve("map.js");
        java.util.List<String> lines = Files.readAllLines(script, StandardCharsets.UTF_8);
        lines.removeIf(line -> line.startsWith("  overview: "));
        Files.write(script, lines, StandardCharsets.UTF_8);
        assertEquals(2, MapPictures.deleteAll(folder.toFile()));
        assertFalse(Files.exists(web));
        assertFalse(Files.exists(old));
    }

    @Test
    void neitherListingNorCleanupFollowsSymbolicLinks() throws IOException {
        Path gallery = Files.createDirectory(folder.resolve("gallery"));
        Path web = site(gallery.resolve("site"));
        Path external = Files.createDirectory(folder.resolve("external"));
        Path keep = external.resolve("picture.png");
        TilePyramid.writePicture(this, keep.toFile(), this);
        Path link = Files.createSymbolicLink(gallery.resolve("link.png"), keep);
        Path loop = Files.createSymbolicLink(web.resolve("tiles/0/cycle"), web);
        Path nested = Files.createSymbolicLink(web.resolve("tiles/1"), external);
        Path other = Files.createSymbolicLink(folder.resolve("redirect"), external);
        assertEquals(0, MapPictures.deleteAll(other.toFile()));
        assertEquals(0, MapPictures.deleteAll(gallery.toFile()));
        assertEquals(
            1,
            MapPictures.list(gallery.toFile())
                .size());
        assertFalse(
            MapPictures.delete(
                gallery.toFile(),
                MapPictures.list(gallery.toFile())
                    .get(0)));
        assertTrue(Files.isRegularFile(keep));
        assertTrue(Files.isSymbolicLink(link));
        assertTrue(Files.isSymbolicLink(loop));
        assertTrue(Files.isSymbolicLink(nested));
    }

    @Test
    void cancellationDuringTheLastBandPublishesNeitherPictureNorPage() {
        cancelLastBand = true;
        Path png = folder.resolve("picture.png");
        assertThrows(TilePyramid.CancelledException.class, () -> TilePyramid.writePicture(this, png.toFile(), this));
        assertFalse(Files.exists(png));
        assertEquals(
            0,
            folder.toFile()
                .list().length);
        cancelled = false;
        assertThrows(TilePyramid.CancelledException.class, () -> site(folder.resolve("cancel")));
        assertFalse(Files.exists(folder.resolve("cancel/index.html")));
    }

    @Test
    void pictureNeverBorrowsAnExistingDirectoryOrOverwritesAnotherFile() throws IOException {
        Path png = folder.resolve("picture.png");
        Path occupied = Files.createDirectories(folder.resolve(".picture.png.tiles"));
        Path keep = Files.createFile(occupied.resolve("mine.txt"));
        TilePyramid.writePicture(this, png.toFile(), this);
        assertTrue(Files.isRegularFile(keep));
        byte[] other = { 11, 22 };
        Files.write(png, other);
        assertThrows(IOException.class, () -> TilePyramid.writePicture(this, png.toFile(), this));
        assertArrayEquals(other, Files.readAllBytes(png));
        assertEquals(
            2,
            folder.toFile()
                .list().length);
    }

    @Test
    void pictureKeepsNormalPermissionsAndLeavesNoTemporaryFilesWhenTheTargetIsLinked() throws IOException {
        Path reference = Files.createFile(folder.resolve("ordinary"));
        Path picture = folder.resolve("picture.png");
        TilePyramid.writePicture(this, picture.toFile(), this);
        if (Files.getFileStore(folder)
            .supportsFileAttributeView("posix")) {
            assertEquals(Files.getPosixFilePermissions(reference), Files.getPosixFilePermissions(picture));
        }
        byte[] expected = Files.readAllBytes(picture);
        Path link = Files.createSymbolicLink(folder.resolve("linked.png"), picture);
        assertThrows(IOException.class, () -> TilePyramid.writePicture(this, link.toFile(), this));
        assertTrue(Files.isSymbolicLink(link));
        assertArrayEquals(expected, Files.readAllBytes(picture));
        assertEquals(
            3,
            folder.toFile()
                .list().length);
    }

    @Test
    void twoCompletedPicturesCannotBothClaimTheSameName() throws Exception {
        Path target = folder.resolve("same.png");
        CyclicBarrier ready = new CyclicBarrier(2);
        Callable<Boolean> export = () -> {
            TilePyramid.Progress simultaneous = new TilePyramid.Progress() {

                private boolean lastBand;

                @Override
                public void progress(long done, long total) {
                    if (done == 2 && done < total) lastBand = true;
                }

                @Override
                public boolean cancelled() {
                    if (lastBand) {
                        lastBand = false;
                        try {
                            ready.await(10, TimeUnit.SECONDS);
                        } catch (Exception failure) {
                            throw new AssertionError(failure);
                        }
                    }
                    return false;
                }
            };
            try {
                TilePyramid.writePicture(this, target.toFile(), simultaneous);
                return true;
            } catch (FileAlreadyExistsException occupied) {
                return false;
            }
        };
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> first = workers.submit(export);
            Future<Boolean> second = workers.submit(export);
            assertTrue(first.get(15, TimeUnit.SECONDS) ^ second.get(15, TimeUnit.SECONDS));
            assertEquals(
                0xff123456,
                ImageIO.read(target.toFile())
                    .getRGB(0, 0));
            assertEquals(
                1,
                folder.toFile()
                    .list().length);
        } finally {
            workers.shutdownNow();
        }
    }
}
