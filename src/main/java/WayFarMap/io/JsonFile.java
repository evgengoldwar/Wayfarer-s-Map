package WayFarMap.io;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.MalformedJsonException;

/** A JSON save. A failed read locks out writes until the file can be read or safely moved aside. */
public final class JsonFile {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting()
        .create();

    public final File file;
    private final File backup;
    private SafeFile.State state = SafeFile.State.UNAVAILABLE;

    public JsonFile(File file) {
        this.file = file;
        this.backup = new File(file.getPath() + ".bak");
    }

    public boolean writable() {
        return state != SafeFile.State.UNAVAILABLE;
    }

    /** A DAMAGED result preserves the original and carries the restored backup, if one was available. */
    public <T> SafeFile.Result<T> load(Class<T> type) {
        state = SafeFile.State.UNAVAILABLE;
        SafeFile.Result<T> result = SafeFile.read(file, in -> decode(in, type));
        if (result.state == SafeFile.State.DAMAGED) {
            SafeFile.Result<T> previous = SafeFile.read(backup, in -> decode(in, type));
            if (previous.state == SafeFile.State.UNAVAILABLE) {
                // A locked backup may be our only good copy. Retry later without rotating either file.
                return previous;
            }
            if (previous.state == SafeFile.State.OK) {
                if (!SafeFile.copyAside(file)) {
                    return new SafeFile.Result<>(
                        state,
                        null,
                        new IOException("Could not preserve " + file, result.error));
                }
                try {
                    // Restore now, even when the player leaves without editing a waypoint.
                    SafeFile.replace(file, out -> Files.copy(backup.toPath(), out));
                } catch (IOException e) {
                    return new SafeFile.Result<>(state, null, new IOException("Could not restore " + file, e));
                }
                result = new SafeFile.Result<>(SafeFile.State.DAMAGED, previous.value, result.error);
            } else {
                if (previous.state == SafeFile.State.DAMAGED) {
                    result.error.addSuppressed(previous.error);
                    if (!SafeFile.setAside(backup)) {
                        return new SafeFile.Result<>(
                            state,
                            null,
                            new IOException("Could not preserve " + backup, result.error));
                    }
                }
                if (!SafeFile.setAside(file)) {
                    return new SafeFile.Result<>(
                        state,
                        null,
                        new IOException("Could not preserve " + file, result.error));
                }
            }
        }
        state = result.state;
        return result;
    }

    static <T> T decode(InputStream in, Class<T> type) throws IOException {
        // Use the adapter directly: Gson.fromJson wraps disk I/O failures as syntax errors in Gson 2.2.4.
        JsonReader reader = new JsonReader(new InputStreamReader(in, StandardCharsets.UTF_8.newDecoder()));
        try {
            T value = GSON.getAdapter(type)
                .read(reader);
            if (value == null || reader.peek() != JsonToken.END_DOCUMENT) {
                throw new SafeFile.Damaged("Expected one non-null JSON document");
            }
            return value;
        } catch (MalformedJsonException | CharacterCodingException | JsonParseException | IllegalStateException
            | NumberFormatException bad) {
            throw new SafeFile.Damaged("Invalid JSON", bad);
        }
    }

    /** Only rotate a successfully read or written file. Do not lose a good backup after recovering from damage. */
    public void saveWithBackup(Object value) throws IOException {
        if (!writable()) {
            throw new IOException("Not overwriting unreadable " + file);
        }
        if (state == SafeFile.State.OK && !Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            SafeFile.replace(backup, out -> Files.copy(file.toPath(), out));
        }
        SafeFile.replace(file, out -> {
            try (Writer writer = new OutputStreamWriter(out, StandardCharsets.UTF_8)) {
                GSON.toJson(value, writer);
            }
        });
        state = SafeFile.State.OK;
    }
}
