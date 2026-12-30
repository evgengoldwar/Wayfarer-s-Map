package WayFarMap.client;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;

import org.junit.jupiter.api.Test;

import WayFarMap.client.AllBlocksTest.State;

class ClientWaitTest {

    private static void expires(State stage, boolean world, boolean map, int limit) throws IOException {
        AllBlocksTest run = new AllBlocksTest();
        for (int tick = 0; tick < limit; tick++) assertTrue(run.waitingForClient(stage, world, map));
        IOException error = assertThrows(IOException.class, () -> run.waitingForClient(stage, world, map));
        assertTrue(
            error.getMessage()
                .contains(stage.name()));
    }

    @Test
    void losingWorldOrMapEventuallyFailsTheRun() throws IOException {
        expires(State.WAIT_WORLD, false, false, 6000);
        expires(State.WAIT_BUILT, false, false, 900);
        for (State stage : new State[] { State.OPEN_MAP, State.BENCH, State.MOTION }) {
            expires(stage, true, false, 900);
            expires(stage, false, true, 900);
        }
    }

    @Test
    void longBuildAndTemporaryScreenLossCanRecover() throws IOException {
        AllBlocksTest run = new AllBlocksTest();
        for (int tick = 0; tick < 10000; tick++) assertFalse(run.waitingForClient(State.WAIT_BUILT, true, false));
        for (int episode = 0; episode < 3; episode++) {
            for (int tick = 0; tick < 900; tick++) assertTrue(run.waitingForClient(State.BENCH, true, false));
            assertFalse(run.waitingForClient(State.BENCH, true, true));
        }
        assertFalse(run.waitingForClient(State.MENU, false, false));
        assertFalse(run.waitingForClient(State.FINISHED, false, false));
    }
}
