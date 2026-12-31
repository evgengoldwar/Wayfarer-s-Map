package WayFarMap.client.map;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import net.minecraft.world.biome.BiomeGenBase;

import WayFarMap.WayFarMap;
import WayFarMap.io.SafeFile;

/**
 * Which biome each value of a biome map's extra byte stands for. The byte holds 1-255 (0 = unknown), so a biome with
 * an id up to 254 is stored as its id + 1, as always; a biome with a higher id (mods extending biome ids, like
 * EndlessIDs) gets a free value of its own, written to {@code biome-palette.txt} in the map's folder. Maps from before
 * read the same, and a world rarely sees more than a few hundred biomes.
 * <p>
 * A free value is one no biome of the game has as id + 1. A biome registered there later (a pack update) gets a free
 * value of its own the same way, since the palette keeps the value taken.
 */
public final class BiomePalette {

    private static final String FILE = "biome-palette.txt";
    /** One per folder: the map and the team map's upload use the same. */
    private static final Map<String, BiomePalette> PALETTES = new HashMap<>();

    private final File file;
    /** The biome of each value the palette took, null for one whose biome is gone from the game. */
    private final BiomeGenBase[] byValue = new BiomeGenBase[256];
    private final boolean[] taken = new boolean[256];
    private final Map<BiomeGenBase, Integer> values = new IdentityHashMap<>();
    private boolean loaded;
    private byte[] original;
    private boolean warned;
    private long failedAt;

    private BiomePalette(File directory) {
        this.file = new File(directory, FILE);
    }

    /** The next map can reuse the same folder after its files were deleted or moved. */
    static void clear() {
        synchronized (PALETTES) {
            PALETTES.clear();
        }
    }

    /** The palette of the biome map in the folder. */
    public static BiomePalette of(File directory) {
        String key = directory.getAbsolutePath();
        synchronized (PALETTES) {
            return PALETTES.computeIfAbsent(key, k -> new BiomePalette(directory));
        }
    }

    /** Values 1-255 identify biomes. Zero denotes an unknown biome or an unavailable mapping. */
    public int valueOf(BiomeGenBase biome) {
        return Math.max(0, valueForScan(biome));
    }

    /** A storage failure (-1) must leave existing pixels intact. A full palette still draws the colour with id 0. */
    synchronized int valueForScan(BiomeGenBase biome) {
        if (biome == null) {
            return 0;
        }
        if (!load()) return -1;
        Integer value = values.get(biome);
        if (value != null) {
            return value;
        }
        int id = biome.biomeID;
        if (id >= 0 && id < 255 && !taken[id + 1]) {
            return id + 1;
        }
        BiomeGenBase[] biomes = BiomeGenBase.getBiomeGenArray();
        for (int v = 255; v >= 1; v--) {
            if (!taken[v] && (v - 1 >= biomes.length || biomes[v - 1] == null)) {
                if (!append(v, biome)) return -1;
                take(v, biome);
                return v;
            }
        }
        return 0;
    }

    /** The biome a stored value stands for, null for unknown. */
    public synchronized BiomeGenBase biome(int value) {
        if (value <= 0 || value > 255) {
            return null;
        }
        // Upload and rendering can ask for every pixel of a region. Limit read retries during disk failures.
        if (!loaded && warned && System.nanoTime() - failedAt < TimeUnit.SECONDS.toNanos(1)) return null;
        if (!load()) return null;
        if (taken[value]) {
            return byValue[value];
        }
        BiomeGenBase[] biomes = BiomeGenBase.getBiomeGenArray();
        return value - 1 < biomes.length ? biomes[value - 1] : null;
    }

    /** The id a stored value's biome has in the game, for teammates (who have palettes of their own); -1 if none. */
    public int biomeId(int value) {
        BiomeGenBase biome = biome(value);
        return biome == null ? -1 : biome.biomeID;
    }

    private void take(int value, BiomeGenBase biome) {
        taken[value] = true;
        byValue[value] = biome;
        if (biome != null) {
            values.put(biome, value);
        }
    }

    /** Reads the file: lines "value id name". A biome found by its id, or by its name when the ids moved. */
    private boolean load() {
        if (loaded) return true;
        try {
            original = readPalette();
            if (original == null) {
                loaded = true;
                warned = false;
                return true;
            }
            String[] lines = StandardCharsets.UTF_8.newDecoder()
                .decode(ByteBuffer.wrap(original))
                .toString()
                .split("\r\n|\r|\n");
            BiomeGenBase[] biomes = BiomeGenBase.getBiomeGenArray();
            for (String line : lines) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                String[] parts = line.split(" ", 3);
                if (parts.length < 3) {
                    continue;
                }
                int value, id;
                try {
                    value = Integer.parseInt(parts[0]);
                    id = Integer.parseInt(parts[1]);
                } catch (NumberFormatException e) {
                    continue;
                }
                if (value < 1 || value > 255) {
                    continue;
                }
                String name = parts[2];
                BiomeGenBase biome = id >= 0 && id < biomes.length ? biomes[id] : null;
                if (biome == null || !name.equals(biome.biomeName)) {
                    biome = null;
                    for (BiomeGenBase b : biomes) {
                        if (b != null && name.equals(b.biomeName)) {
                            biome = b;
                            break;
                        }
                    }
                }
                take(value, biome);
            }
            loaded = true;
            warned = false;
            return true;
        } catch (IOException | SecurityException e) {
            warn(e);
            return false;
        }
    }

    private byte[] readPalette() throws IOException {
        if (!SafeFile.unlinked(file)) throw new IOException("Linked biome palette " + file);
        if (Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return null;
        if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Unavailable biome palette " + file);
        }
        return Files.readAllBytes(file.toPath());
    }

    /** Preserve comments and unknown entries byte for byte. Publish the new mapping before any pixel can use it. */
    private boolean append(int value, BiomeGenBase biome) {
        try {
            if (!Arrays.equals(original, readPalette())) {
                // A previously missing file may have just been restored. Reload it before allocating anything.
                if (original == null) loaded = false;
                throw new IOException("Biome palette changed on disk " + file);
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            if (original == null) {
                bytes.write(
                    "# Biomes with ids above 254 and the value the biome map stores for them: value id name\n"
                        .getBytes(StandardCharsets.UTF_8));
            } else {
                bytes.write(original);
                if (original.length > 0 && original[original.length - 1] != '\n') bytes.write('\n');
            }
            String line = value + " " + biome.biomeID + " " + biome.biomeName + "\n";
            bytes.write(line.getBytes(StandardCharsets.UTF_8));
            byte[] updated = bytes.toByteArray();
            SafeFile.replace(file, out -> out.write(updated));
            original = updated;
            warned = false;
            return true;
        } catch (IOException | SecurityException e) {
            warn(e);
            return false;
        }
    }

    private void warn(Exception e) {
        if (!warned) WayFarMap.LOG.warn("Could not access the biome palette {}: {}", file, e.toString());
        warned = true;
        failedAt = System.nanoTime();
    }
}
