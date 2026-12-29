package WayFarMap.share;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

import WayFarMap.io.SafeFile;
import WayFarMap.share.TeamFiles.StoredChunk;
import WayFarMap.share.TeamFiles.StoredRegion;

/** Runs first on the storage worker, before anything can cache the shared index or a destination region. */
final class TeamMerge {

    private static final Logger LOG = Logger.getLogger(TeamMerge.class.getName());

    private TeamMerge() {}

    static void run(File shared) {
        File root = shared.getParentFile();
        if (root == null || Files.notExists(root.toPath())) return;
        File marker = new File(shared, "merged-teams.txt");
        Set<String> merged = new LinkedHashSet<>();
        try (DirectoryStream<Path> teams = Files.newDirectoryStream(root.toPath())) {
            if (!Files.notExists(marker.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                merged.addAll(Files.readAllLines(marker.toPath(), StandardCharsets.UTF_8));
            }
            for (Path team : teams) {
                String name = team.getFileName()
                    .toString();
                if (team.equals(shared.toPath()) || merged.contains(name)
                    || !Files.isDirectory(team, LinkOption.NOFOLLOW_LINKS)) continue;
                try {
                    merge(team, shared.toPath(), 0);
                    merged.add(name);
                    SafeFile.replace(
                        marker,
                        out -> out.write(
                            String.join("\n", merged)
                                .getBytes(StandardCharsets.UTF_8)));
                } catch (IOException | RuntimeException e) {
                    merged.remove(name);
                    LOG.log(Level.WARNING, "Could not finish merging " + team + ", will retry on next start", e);
                }
            }
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "Could not list teams for " + shared, e);
        }
    }

    private static final String[] LEVELS = { "dim-?\\d+", "surface|cave-?\\d+", "r\\.-?\\d+\\.-?\\d+\\.bin" };

    /** A directory read failure must abort this team, even if some regions were already published. */
    private static void merge(Path src, Path dst, int depth) throws IOException {
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(src)) {
            for (Path path : entries) {
                String name = path.getFileName()
                    .toString();
                if (!name.matches(LEVELS[depth]) || Files.isSymbolicLink(path)) continue;
                Path target = dst.resolve(name);
                if (Files.isSymbolicLink(target)) throw new IOException("Unexpected link " + target);
                if (depth + 1 == LEVELS.length) {
                    copyRegion(path.toFile(), target.toFile());
                } else {
                    merge(path, target, depth + 1);
                }
            }
        }
    }

    static void copyRegion(File src, File dst) throws IOException {
        SafeFile.Result<StoredRegion> source = SafeFile.read(src, TeamFiles::decodeRegion);
        if (source.state != SafeFile.State.OK) throw new IOException("Cannot read " + src, source.error);
        StoredRegion target = TeamFiles.readRegion(dst);
        if (target == null) throw new IOException("Cannot read " + dst);
        long now = System.currentTimeMillis();
        for (Map.Entry<Integer, StoredChunk> entry : source.value.chunks.entrySet()) {
            StoredChunk mine = target.chunks.get(entry.getKey());
            StoredChunk theirs = entry.getValue();
            if (mine == null || mine.record.time < theirs.record.time) {
                target.chunks.put(entry.getKey(), new StoredChunk(theirs.record, theirs.author, now));
                target.dirty = true;
            }
        }
        if (target.dirty) {
            TeamFiles.writeRegion(dst, Math.max(now, target.newest), target.chunks.values());
        }
    }
}
