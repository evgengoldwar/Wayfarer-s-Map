package WayFarMap.client.map.iso;
import java.io.File;
import java.util.Arrays;
public final class WorldBlocks {
    public static void main(String[] args) {
        BlockStore store = new BlockStore(0, new File(args[0]), (s,x,z,top,box,added) -> {});
        ChunkBlocks stone = store.chunk(125,125);
        if (stone == null || stone.yMin > 64 || stone.yMax < 64 || (stone.cell(0,64,0) & 65535) != 1)
            throw new AssertionError("Original stone not found in WFB1");
        System.out.printf("[WORLD-CHECK] WFB1 stoneId=%d y=%d..%d cells=%d array=%08X%n",
            stone.cell(0,64,0)&65535, stone.yMin, stone.yMax, stone.cells.length, Arrays.hashCode(stone.cells));
    }
}
