package WayFarMap.client;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;

import WayFarMap.share.BlockTestMode;

/** The disposable test world. A folder name alone never authorizes removal of a save. */
final class AllBlocksSave {

    static final String NAME = BlockTestMode.WORLD;

    private AllBlocksSave() {}

    /** The integrated server may have resolved a relative game directory or stripped a trailing dot. */
    static boolean sameSave(File expected, File actual) {
        return actual != null && (expected.equals(actual) || expected.toPath()
            .toAbsolutePath()
            .normalize()
            .equals(
                actual.toPath()
                    .toAbsolutePath()
                    .normalize()));
    }

    static boolean canVisit(File game) {
        Path world = game.toPath()
            .resolve("saves")
            .resolve(NAME);
        return Files.isDirectory(world.getParent(), LinkOption.NOFOLLOW_LINKS) && BlockTestMode.owns(world.toFile())
            && Files.isRegularFile(world.resolve("level.dat"), LinkOption.NOFOLLOW_LINKS);
    }

    /** Reserve a fresh directory or clean up a previous run. Do not follow links inside a save. */
    static void prepare(File game) throws IOException {
        Path world = game.toPath()
            .resolve("saves")
            .resolve(NAME);
        Path maps = game.toPath()
            .resolve("wayfarmap/singleplayer")
            .resolve(NAME);
        Path journey = game.toPath()
            .resolve("journeymap/data/sp")
            .resolve(NAME);
        // Check every parent before removing anything, including the two map trees outside saves.
        for (Path path : new Path[] { world, maps, journey }) {
            for (Path parent = path.getParent(); parent != null
                && !parent.equals(game.toPath()); parent = parent.getParent()) {
                if (Files.isSymbolicLink(parent)) throw new IOException("Linked test path: " + parent);
            }
        }
        if (BlockTestMode.owns(world.toFile())) {
            remove(maps);
            remove(journey);
            remove(world);
        } else {
            for (Path path : new Path[] { world, maps, journey }) {
                if (!Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Reserved test path already in use: " + path);
                }
            }
        }
        Files.createDirectories(world.getParent());
        Files.createDirectory(world);
        Files.createFile(world.resolve(BlockTestMode.MARKER));
    }

    private static void remove(Path root) throws IOException {
        if (Files.notExists(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        if (!NAME.equals(
            root.getFileName()
                .toString())
            || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Refusing to remove " + root);
        }
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, IOException failure) throws IOException {
                if (failure != null) {
                    throw failure;
                }
                Files.delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
