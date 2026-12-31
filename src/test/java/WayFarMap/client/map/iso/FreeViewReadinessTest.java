package WayFarMap.client.map.iso;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FreeViewReadinessTest {

    @TempDir
    Path folder;

    private FreeView view;
    private FreeView.Frame frame;

    @Test
    void highAndUndergroundTargetsChangePriorityWithoutShiftingTheViewBounds() {
        for (int yaw = 0; yaw < 360; yaw += 45) {
            IsoProjection p = IsoProjection.free(yaw, 30);
            for (double y : new double[] { 12, 64, 130, 270 }) {
                double[] center = p.unproject(p.u(-359.5, 280.5), p.v(-359.5, y, 280.5), IsoProjection.REFERENCE_Y);
                FreeView.View view = new FreeView.View(p, center[0], center[1], 2.0, 960.0, 540.0, y);
                FreeView.View original = new FreeView.View(
                    p,
                    center[0],
                    center[1],
                    2.0,
                    960.0,
                    540.0,
                    IsoProjection.REFERENCE_Y);
                assertEquals(-23, view.middleX);
                assertEquals(17, view.middleZ);
                assertEquals(original.fromX, view.fromX);
                assertEquals(original.toX, view.toX);
                assertEquals(original.fromZ, view.fromZ);
                assertEquals(original.toZ, view.toZ);
            }
        }
    }

    @BeforeEach
    void preparePicture() throws Exception {
        Constructor<FreeView> constructor = FreeView.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        view = constructor.newInstance();
        Field offscreen = FreeView.class.getDeclaredField("offscreen");
        offscreen.setAccessible(true);
        offscreen.setBoolean(view, true);
        BlockStore store = new BlockStore(0, folder.toFile(), (s, x, z, top, box, added) -> {});
        ChunkBlocks blocks = new ChunkBlocks(0, 0, new int[256], new int[256], new int[256], new int[256]);
        assertTrue(store.put(1, 1, blocks, new long[7], null));
        store.loadHeader(-1, 0);
        store.loadHeader(0, -1);
        view.session = new FreeViewSession(0, store);
        view.session.pipeline = new FreePipeline(store, (job, worker) -> {}, 1024);
        frame = new FreeView.Frame();
        assertTrue(view.settled());
    }

    private void requestNear(FreeView.Near near) throws Exception {
        view.session.nears.put(FreeView.key(near.cx, near.cz), near);
        Method request = FreeView.class
            .getDeclaredMethod("wantNear", FreeView.Frame.class, int.class, int.class, long.class);
        request.setAccessible(true);
        request.invoke(view, frame, near.cx, near.cz, 0L);
    }

    @Test
    void oldMeshCannotBeCapturedDuringReplacementUpload() throws Exception {
        FreeView.Near near = new FreeView.Near(1, 1);
        near.ready = true;
        near.pending = new FreeView.Build();
        view.session.compiling.add(new Object[] { near, near.pending });
        requestNear(near);
        assertTrue(frame.plan.isEmpty());
        assertFalse(view.settled());
    }

    @Test
    void oldMeshIsNotReadyWhileReplacementIsStillInThePlan() throws Exception {
        FreeView.Near near = new FreeView.Near(1, 1);
        near.ready = true;
        near.time = 10;
        requestNear(near);
        assertEquals(1, frame.plan.size());
        assertFalse(view.settled());
    }

    @Test
    void ownRecordingGetsFullPriorityEvenWhenAnOlderMeshIsVisible() throws Exception {
        FreeView.Near near = new FreeView.Near(1, 1);
        near.ready = true;
        near.time = 10;
        requestNear(near);
        assertEquals(0, frame.plan.get(0)[4]);
        frame.plan.clear();
        near.time = view.session.store.timeIfKnown(1, 1);
        requestNear(near);
        assertTrue(frame.plan.get(0)[4] > 0);
    }

    @Test
    void duplicateOrOvertakenMeshCannotReplaceTheCurrentOneButNewLightingCan() throws Exception {
        FreeView.Near near = new FreeView.Near(1, 1);
        near.ready = true;
        near.time = view.session.store.timeIfKnown(1, 1);
        near.around = 123;
        view.session.nears.put(FreeView.key(1, 1), near);
        FreeMesher.Result result = new FreeMesher.Result();
        result.cx = 1;
        result.cz = 1;
        result.time = near.time - 1;
        result.around = near.around;
        result.specials = result.opaque = result.translucent = new int[0];
        Method built = FreeView.class.getDeclaredMethod("nearBuilt", FreeMesher.Result.class);
        built.setAccessible(true);
        built.invoke(view, result);
        result.time = near.time;
        built.invoke(view, result);
        assertTrue(view.session.compiling.isEmpty());
        result.around++;
        built.invoke(view, result);
        assertEquals(1, view.session.compiling.size());
        assertEquals(result.around, near.pending.around);
    }

    private void requestTile(boolean visible, boolean staleMetadata) throws Exception {
        FreeView.Tile tile = new FreeView.Tile(1, 0, 0);
        view.session.tiles[1].put(FreeView.key(0, 0), tile);
        FreeView.TileMeta meta = new FreeView.TileMeta();
        meta.checked = view.frame;
        meta.count = 1;
        meta.hash = staleMetadata ? tile.timeHash : tile.timeHash + 1;
        view.session.metas[1].put(FreeView.key(0, 0), meta);
        Method request = FreeView.class.getDeclaredMethod(
            "wantTile",
            FreeView.Frame.class,
            int.class,
            int.class,
            int.class,
            long.class,
            boolean.class);
        request.setAccessible(true);
        request.invoke(view, frame, 1, 0, 0, 0L, visible);
        assertEquals(visible ? 1 : 0, frame.plan.size());
    }

    @Test
    void visibleOldTileCannotSettleBeforeReplacement() throws Exception {
        requestTile(true, false);
        assertFalse(view.settled());
    }

    @Test
    void fallbackTileDoesNotBlockPicture() throws Exception {
        requestTile(false, false);
        assertTrue(view.settled());
    }

    @Test
    void firstPictureFrameRechecksTheScreensCachedTileMetadata() throws Exception {
        requestTile(true, true);
        assertFalse(view.settled());
    }

    @Test
    void inaccessibleReplacementFinishesWithWarning() throws Exception {
        Field retries = FreePipeline.class.getDeclaredField("retries");
        retries.setAccessible(true);
        FreeRegionRetries failures = (FreeRegionRetries) retries.get(view.session.pipeline);
        for (int attempt = 0; attempt < 3; attempt++) {
            failures.failed(FreeView.key(0, 0), System.nanoTime());
        }
        requestTile(true, false);
        assertTrue(view.settled());
        assertTrue(view.incomplete());
    }

    @Test
    void changedMeshesOutsideThisPictureDoNotBlockIt() {
        FreeView.Near elsewhere = new FreeView.Near(1000, 1000);
        elsewhere.ready = true;
        elsewhere.pending = new FreeView.Build();
        view.session.compiling.add(new Object[] { elsewhere, elsewhere.pending });
        assertTrue(view.settled());
    }

    @Test
    void resetStopsTheBenchmarkDuringWarmup() throws Exception {
        Field diagnostics = FreeView.class.getDeclaredField("diagnostics");
        diagnostics.setAccessible(true);
        FreeViewDiagnostics bench = (FreeViewDiagnostics) diagnostics.get(view);
        Thread worker = bench.startThroughput(view.session.store, 0, 0);
        try {
            view.reset();
            worker.join(5000L);
            assertFalse(worker.isAlive());
        } finally {
            worker.interrupt();
        }
    }

    @Test
    void aRebuiltMeshCanSettleAgain() throws Exception {
        FreeView.Near near = new FreeView.Near(1, 1);
        near.ready = true;
        near.time = view.session.store.timeIfKnown(1, 1);
        near.around = 17L * 31 * 31 * 31 * 31;
        requestNear(near);
        assertTrue(frame.plan.isEmpty());
        assertTrue(view.settled());
        assertFalse(view.incomplete());
    }

    @Test
    void removedChunkDoesNotKeepPicturePending() throws Exception {
        FreeView.Near near = new FreeView.Near(2, 2);
        near.ready = true;
        near.time = 10;
        requestNear(near);
        assertTrue(view.settled());
    }
}
