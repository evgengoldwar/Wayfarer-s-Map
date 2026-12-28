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
    private SafeFile.State state = SafeFile.State.UNAVAILABLE;

    public JsonFile(File file) {
        this.file = file;
    }

    public boolean writable() {
        return state != SafeFile.State.UNAVAILABLE;
    }

    /** A DAMAGED result means the original is already safe under a new name. */
    public <T> SafeFile.Result<T> load(Class<T> type) {
        state = SafeFile.State.UNAVAILABLE;
        SafeFile.Result<T> result = SafeFile.read(file, in -> decode(in, type));
        if (result.state == SafeFile.State.DAMAGED && !SafeFile.setAside(file)) {
            return new SafeFile.Result<>(state, null, new IOException("Could not preserve " + file, result.error));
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
        if (state == SafeFile.State.OK) {
            SafeFile.replace(new File(file.getPath() + ".bak"), out -> Files.copy(file.toPath(), out));
        }
        SafeFile.replace(file, out -> {
            try (Writer writer = new OutputStreamWriter(out, StandardCharsets.UTF_8)) {
                GSON.toJson(value, writer);
            }
        });
        state = SafeFile.State.OK;
    }
}
