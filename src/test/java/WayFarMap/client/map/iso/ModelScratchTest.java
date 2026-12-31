package WayFarMap.client.map.iso;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

class ModelScratchTest {

    @Test
    void nestedRecorderAndAbortedRecorderCannotAliasAnActiveOrPublishedArray() {
        ModelCache.Scratch scratch = new ModelCache.Scratch(16);
        int[] outer = scratch.take(12);
        outer[0] = 15;
        int[] nested = scratch.take(8);
        assertNotSame(outer, nested);
        nested[0] = 19;
        int[] first = scratch.finish(nested, 1);
        int[] abandoned = scratch.take(8);
        assertSame(nested, abandoned);
        abandoned[0] = 30;
        int[] second = scratch.finish(outer, 1);
        int[] next = scratch.take(8);
        assertSame(outer, next);
        next[0] = 34;
        assertArrayEquals(new int[] { 19 }, first);
        assertArrayEquals(new int[] { 15 }, second);
        assertNotSame(abandoned, next);
    }

    @Test
    void fullArraysAreTransferredAndOversizedTemporaryArraysAreNotRetained() {
        ModelCache.Scratch scratch = new ModelCache.Scratch(16);
        int[] exact = scratch.take(12);
        assertSame(exact, scratch.finish(exact, 12));
        assertNotSame(exact, scratch.take(12));
        int[] large = scratch.take(64);
        scratch.finish(large, 2);
        assertNotSame(large, scratch.take(32));
    }

    @Test
    void repackingAnotherChunkDoesNotChangeThePublishedSnapshot() {
        BitSet chosen = new BitSet();
        chosen.set(0);
        Map<Integer, ModelCache.Model> made = new HashMap<>();
        int[] data = new int[BlockModels.QUAD];
        data[4] = 123;
        made.put(0, new ModelCache.Model(1, data, new String[] { "ore" }));
        ChunkBlocks first = new ChunkBlocks(0, 0, new int[256], null, null, null);
        ModelCache.packModels(first, made, chosen, 2 * data.length);
        int[] saved = first.modelData.clone();
        for (int i = 0; i < 10; i++) {
            ChunkBlocks second = new ChunkBlocks(0, 0, new int[256], null, null, null);
            Arrays.fill(data, 1, data.length, i);
            ModelCache.packModels(second, made, chosen, 2 * data.length);
            assertArrayEquals(data, second.modelData);
            assertArrayEquals(saved, first.modelData);
        }
    }
}
