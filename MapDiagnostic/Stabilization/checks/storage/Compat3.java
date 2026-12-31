package WayFarMap.client.map.iso;

import java.io.File;
import java.util.Arrays;

public final class Compat3 {
    public static void main(String[] args) {
        BlockStore store = new BlockStore(0, new File(args[0]), (s, x, z, top, box, added) -> {});
        int n = Integer.parseInt(args[1]);
        if (n > 0) {
            ChunkBlocks chunk = store.chunk(-33, 32);
            if (chunk == null || chunk.yMin != 2 || chunk.yMax != 4) throw new AssertionError("bounds");
            for (int i = 0; i < 768; i++) {
                if (chunk.cells[i] != (ChunkBlocks.OPEN_SKY | i << 12 | n)) throw new AssertionError("cell " + i);
            }
            if (chunk.grass[123] != n || chunk.foliage[22] != n || chunk.water[128] != n) {
                throw new AssertionError("biome colors");
            }
            System.out.println("OK gen " + n);
        }
        if (args.length > 2) {
            int value = Integer.parseInt(args[2]);
            int[] colors = new int[256], cells = new int[768];
            Arrays.fill(colors, value);
            for (int i = 0; i < cells.length; i++) cells[i] = ChunkBlocks.OPEN_SKY | i << 12 | value;
            store.put(-33, 32, new ChunkBlocks(2, 4, cells, colors, colors, colors), new long[7], null);
            store.save();
        }
    }
}
