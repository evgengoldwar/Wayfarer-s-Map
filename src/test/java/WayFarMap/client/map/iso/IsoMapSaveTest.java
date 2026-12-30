package WayFarMap.client.map.iso;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IsoMapSaveTest {

    @TempDir
    Path folder;

    private final ThreadPoolExecutor writer = (ThreadPoolExecutor) Executors.newFixedThreadPool(1);
    private final ExecutorService saver = Executors.newSingleThreadExecutor();
    private IsoMap map;
    private IsoMap.Dimension dimension;

    private static Field field(String name) throws ReflectiveOperationException {
        Field field = IsoMap.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    /** Install real, isolated executors and a dimension without opening Minecraft or touching the global session. */
    @BeforeEach
    @SuppressWarnings("unchecked")
    void open() throws ReflectiveOperationException {
        Constructor<IsoMap> constructor = IsoMap.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        map = constructor.newInstance();
        field("writer").set(map, writer);
        field("saver").set(map, saver);
        dimension = new IsoMap.Dimension(0, folder.toFile(), map);
        ((Map<Integer, IsoMap.Dimension>) field("dimensions").get(map)).put(0, dimension);
    }

    @AfterEach
    void close() throws InterruptedException {
        writer.shutdownNow();
        saver.shutdownNow();
        assertTrue(writer.awaitTermination(10, TimeUnit.SECONDS));
        assertTrue(saver.awaitTermination(10, TimeUnit.SECONDS));
    }

    private static ChunkBlocks blocks() {
        return new ChunkBlocks(0, 0, new int[256], new int[256], new int[256], new int[256]);
    }

    private BlockStore reopen() {
        return new BlockStore(0, folder.toFile(), map);
    }

    @Test
    void saveWaitsForPreviouslyCapturedChunks() throws Exception {
        CountDownLatch gate = new CountDownLatch(1);
        CountDownLatch running = new CountDownLatch(1);
        Future<?> put = writer.submit(() -> {
            running.countDown();
            gate.await();
            dimension.store.put(0, 0, blocks(), new long[7], null);
            return null;
        });
        try {
            assertTrue(running.await(10, TimeUnit.SECONDS));
            Future<?> save = map.save();
            assertFalse(
                writer.getQueue()
                    .isEmpty(),
                "Saver needs a barrier behind the pending chunk");
            assertFalse(save.isDone());
            gate.countDown();
            put.get(10, TimeUnit.SECONDS);
            save.get(10, TimeUnit.SECONDS);
            assertNotNull(reopen().chunk(0, 0));
        } finally {
            gate.countDown();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void uncheckedWriterFailureAllowsAnUnchangedChunkToBeRecaptured() throws Exception {
        field("lastCaptureDimension").setInt(map, 0);
        Map<Long, Long> signatures = (Map<Long, Long>) field("signatures").get(map);
        signatures.put(0L, 123L);
        Method submit = IsoMap.class.getDeclaredMethod(
            "submitStore",
            IsoMap.Dimension.class,
            ChunkBlocks.class,
            int.class,
            int.class,
            long.class,
            boolean.class,
            boolean.class,
            boolean.class);
        submit.setAccessible(true);
        // An invalid colour plane injects an unchecked exception into the real encoder.
        ChunkBlocks malformed = new ChunkBlocks(0, 0, new int[256], new int[257], new int[256], new int[256]);
        submit.invoke(map, dimension, malformed, 0, 0, 0L, false, false, false);
        writer.submit(() -> {})
            .get(10, TimeUnit.SECONDS);
        map.tick(null);
        assertFalse(signatures.containsKey(0L));
        assertThrows(IllegalStateException.class, dimension::checkExport);
        submit.invoke(map, dimension, blocks(), 0, 0, 0L, false, false, false);
        map.save()
            .get(10, TimeUnit.SECONDS);
        dimension.checkExport();
        assertNotNull(reopen().chunk(0, 0));
    }

    @Test
    void failedBlockWriteIsReportedAndRetried() throws Exception {
        dimension.store.put(0, 0, blocks(), new long[7], null);
        Path blocked = Files.createFile(folder.resolve("blocks"));
        Future<?> save = map.save();
        assertThrows(ExecutionException.class, () -> save.get(10, TimeUnit.SECONDS));
        assertEquals(0, dimension.store.top(0, 0));
        Files.delete(blocked);
        map.save()
            .get(10, TimeUnit.SECONDS);
        dimension.checkExport();
        assertNotNull(reopen().chunk(0, 0));
    }
}
