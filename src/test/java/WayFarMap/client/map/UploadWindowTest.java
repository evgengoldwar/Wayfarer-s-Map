package WayFarMap.client.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UploadWindowTest {

    @Test
    void lostConfirmationRequiresARepeatBeforeProgressAdvances() {
        UploadWindow<Object> window = new UploadWindow<>();
        Object first = new Object();
        long lost = window.track(first, 0);
        long second = window.track(new Object(), 100);
        window.confirm(second);
        assertFalse(window.empty());
        assertNull(window.retry(UploadWindow.RETRY_MS - 1));
        assertSame(first, window.retry(UploadWindow.RETRY_MS));
        assertFalse(window.empty());
        window.confirm(lost);
        assertTrue(window.empty());
        assertFalse(window.takeFailure());
        long next = window.track(new Object(), 6000);
        window.confirm(lost);
        assertFalse(window.empty());
        window.confirm(next);
        assertTrue(window.empty());
    }

    @Test
    void unreachableLayerCannotBeMarkedComplete() {
        UploadWindow<Object> window = new UploadWindow<>();
        window.track(new Object(), 0);
        for (int attempt = 1; attempt <= 32; ++attempt) {
            window.retry(attempt * UploadWindow.RETRY_MS);
        }
        assertTrue(window.empty());
        assertTrue(window.takeFailure());
    }

    @Test
    void eachLocalMapKeepsItsOwnIdentity(@TempDir File root) {
        File one = new File(root, "first");
        UUID id = MapIdentity.load(one);
        assertEquals(id, MapIdentity.load(one));
        assertNotEquals(id, MapIdentity.load(new File(root, "second")));
    }

    @Test
    void onlyACompletelySilentLayerIsAbandoned() {
        UploadWindow<Object> window = new UploadWindow<>();
        long old = window.track(new Object(), 0);
        while (!window.full()) window.track(new Object(), 100);
        assertFalse(window.abandonUnanswered(UploadWindow.RETRY_MS));
        assertTrue(window.abandonUnanswered(2 * UploadWindow.RETRY_MS));
        assertTrue(window.empty());
        assertTrue(window.takeFailure());

        long next = window.track(new Object(), 100_000);
        window.confirm(old);
        assertTrue(window.abandonUnanswered(200_000));
        assertTrue(window.takeFailure());

        long current = window.track(new Object(), 200_000);
        window.track(new Object(), 200_001);
        window.confirm(next);
        window.confirm(current);
        assertFalse(window.abandonUnanswered(300_000));
        assertFalse(window.empty());
    }
}
