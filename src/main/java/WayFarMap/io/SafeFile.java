package WayFarMap.io;

import java.io.EOFException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.ZipException;

/** File operations shared by the client and the dedicated server. Only a confirmed absence allows a fresh save. */
public final class SafeFile {

    private static final Logger LOG = Logger.getLogger(SafeFile.class.getName());

    private SafeFile() {}

    public enum State {
        MISSING,
        OK,
        DAMAGED,
        UNAVAILABLE
    }

    /** Invalid content in a known format. A newer format must instead throw a plain IOException. */
    public static final class Damaged extends IOException {

        private static final long serialVersionUID = 1L;

        public Damaged(String message) {
            super(message);
        }

        public Damaged(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public static final class Result<T> {

        public final State state;
        public final T value;
        public final IOException error;

        public Result(State state, T value, IOException error) {
            this.state = state;
            this.value = value;
            this.error = error;
        }
    }

    @FunctionalInterface
    public interface Reader<T> {

        T read(InputStream input) throws IOException;
    }

    @FunctionalInterface
    public interface Writer {

        void write(OutputStream output) throws IOException;
    }

    /** Check every component of a managed data path. The launcher may itself be installed through a link. */
    public static boolean unlinked(File file) {
        Path path = file.toPath()
            .toAbsolutePath()
            .normalize();
        // A world can itself be named "wayfarmap". Only the outermost managed directory is a boundary.
        Path boundary = path.getRoot();
        for (int i = 0; i < path.getNameCount(); i++) {
            if ("wayfarmap".equals(
                path.getName(i)
                    .toString())) {
                boundary = path.getRoot()
                    .resolve(path.subpath(0, i + 1));
                break;
            }
        }
        while (path != null) {
            if (Files.isSymbolicLink(path)) return false;
            if (path.equals(boundary)) break;
            path = path.getParent();
        }
        return true;
    }

    public static State failure(IOException error) {
        return error instanceof EOFException || error instanceof ZipException || error instanceof Damaged
            ? State.DAMAGED
            : State.UNAVAILABLE;
    }

    /** Never move the file here. The owner may need to protect several companion files together. */
    public static <T> Result<T> read(File file, Reader<T> reader) {
        Path path = file.toPath();
        try {
            if (!unlinked(file)) throw new IOException("Linked data path " + file);
            InputStream raw;
            try {
                raw = Files.newInputStream(path);
            } catch (NoSuchFileException e) {
                if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
                    return new Result<>(State.MISSING, null, null);
                }
                throw e;
            }
            try (InputStream input = raw) {
                return new Result<>(State.OK, reader.read(input), null);
            }
        } catch (IOException e) {
            return new Result<>(failure(e), null, e);
        } catch (SecurityException e) {
            return new Result<>(State.UNAVAILABLE, null, new IOException(e));
        }
    }

    /** Finish and sync the new contents before publishing them. Encoders may close their output stream. */
    public static void replace(File target, Writer body) throws IOException {
        if (!unlinked(target)) throw new IOException("Linked data path " + target);
        Path path = target.toPath()
            .toAbsolutePath();
        Path parent = Files.createDirectories(path.getParent());
        String prefix = "." + target.getName() + "-";
        Set<PosixFilePermission> permissions = null;
        boolean posix = Files.getFileAttributeView(parent, PosixFileAttributeView.class) != null;
        if (posix && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            permissions = Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS);
        }
        // New saves get the usual 0666 minus the process umask. Keep replacements private until fully written.
        Path temp = posix && Files.notExists(path, LinkOption.NOFOLLOW_LINKS)
            ? Files.createTempFile(
                parent,
                prefix,
                ".tmp",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-rw-rw-")))
            : Files.createTempFile(parent, prefix, ".tmp");
        try {
            try (FileOutputStream file = new FileOutputStream(temp.toFile())) {
                OutputStream output = new FilterOutputStream(file) {

                    @Override
                    public void write(byte[] bytes, int off, int len) throws IOException {
                        out.write(bytes, off, len);
                    }

                    @Override
                    public void close() throws IOException {
                        flush();
                    }
                };
                body.write(output);
                output.flush();
                file.getFD()
                    .sync();
            }
            if (permissions != null) {
                Files.setPosixFilePermissions(temp, permissions);
            }
            try {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException | Error failure) {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException | SecurityException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    /** Move a damaged file aside without replacing a previous recovery copy, even within the same millisecond. */
    public static boolean setAside(File file) {
        return preserve(file, false);
    }

    /** Keep the damaged original in place until the restored backup is published atomically. */
    static boolean copyAside(File file) {
        return preserve(file, true);
    }

    private static boolean preserve(File file, boolean copy) {
        Path path = file.toPath();
        try {
            if (!unlinked(file) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                return false;
            }
            for (long stamp = System.currentTimeMillis();; stamp++) {
                try {
                    Path destination = path.resolveSibling(file.getName() + ".bad-" + stamp);
                    if (copy) {
                        Files.copy(path, destination, StandardCopyOption.COPY_ATTRIBUTES);
                    } else {
                        Files.move(path, destination);
                    }
                    return true;
                } catch (FileAlreadyExistsException taken) {
                    // A previous recovery owns this name. Try the next timestamp.
                }
            }
        } catch (IOException | SecurityException e) {
            LOG.log(Level.WARNING, "Could not preserve damaged file " + file, e);
            return false;
        }
    }
}
