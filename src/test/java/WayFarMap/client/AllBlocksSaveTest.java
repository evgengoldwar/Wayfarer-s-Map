package WayFarMap.client;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AllBlocksSaveTest {

    @TempDir
    Path game;

    private Path create(String parent, String name) throws IOException {
        return Files.createFile(
            Files.createDirectories(
                game.resolve(parent)
                    .resolve(name))
                .resolve("level.dat"));
    }

    @ParameterizedTest
    @ValueSource(strings = { "saves", "wayfarmap/singleplayer", "journeymap/data/sp" })
    void refusesToTakeOverExistingData(String parent) throws IOException {
        Path unrelated = create(parent, AllBlocksSave.NAME);
        assertFalse(AllBlocksSave.canVisit(game.toFile()));
        assertThrows(IOException.class, () -> AllBlocksSave.prepare(game.toFile()));
        assertTrue(Files.exists(unrelated));
    }

    @Test
    void matchesTheIntegratedServersNormalizedTestDirectoryOnly() {
        Path expected = game.resolve("./saves")
            .resolve(AllBlocksSave.NAME);
        Path actual = game.resolve("saves")
            .resolve(AllBlocksSave.NAME);
        assertFalse(
            expected.toFile()
                .equals(actual.toFile()));
        assertTrue(AllBlocksSave.sameSave(expected.toFile(), actual.toFile()));
        assertFalse(
            AllBlocksSave.sameSave(
                expected.toFile(),
                actual.resolveSibling("ordinary")
                    .toFile()));
        assertFalse(
            AllBlocksSave.sameSave(
                expected.toFile(),
                game.resolve("other")
                    .resolve(AllBlocksSave.NAME)
                    .toFile()));
        assertFalse(AllBlocksSave.sameSave(expected.toFile(), null));
    }

    @Test
    void removesOnlyOwnedWorldAndExactMapFolders() throws IOException {
        Path old = create("saves", "wfall");
        Path sibling = create("wayfarmap/singleplayer", "wfall-home");
        Path similar = create("wayfarmap/singleplayer", AllBlocksSave.NAME + "-other");
        AllBlocksSave.prepare(game.toFile());
        Path previous = create("saves", AllBlocksSave.NAME);
        Path map = create("wayfarmap/singleplayer", AllBlocksSave.NAME);
        Path journey = create("journeymap/data/sp", AllBlocksSave.NAME);
        assertTrue(AllBlocksSave.canVisit(game.toFile()));
        AllBlocksSave.prepare(game.toFile());
        assertFalse(AllBlocksSave.canVisit(game.toFile()));
        assertFalse(Files.exists(previous));
        assertFalse(Files.exists(map));
        assertFalse(Files.exists(journey));
        assertTrue(Files.exists(old));
        assertTrue(Files.exists(sibling));
        assertTrue(Files.exists(similar));
    }

    @Test
    void refusesLinkedMapParentsBeforeRemovingAnOwnedWorld() throws IOException {
        AllBlocksSave.prepare(game.toFile());
        Path previous = create("saves", AllBlocksSave.NAME);
        Path external = Files.createDirectory(game.resolve("external"));
        Path keep = create("external", AllBlocksSave.NAME);
        Files.createSymbolicLink(
            Files.createDirectory(game.resolve("wayfarmap"))
                .resolve("singleplayer"),
            external);
        assertThrows(IOException.class, () -> AllBlocksSave.prepare(game.toFile()));
        assertTrue(Files.exists(keep));
        assertTrue(Files.exists(previous));
    }
}
