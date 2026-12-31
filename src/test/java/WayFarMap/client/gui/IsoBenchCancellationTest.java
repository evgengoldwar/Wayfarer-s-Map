package WayFarMap.client.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.PrintWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IsoBenchCancellationTest {

    @TempDir
    Path folder;

    private static IsoBench.Camera camera(boolean broken) {
        Class<IsoBench.Camera> type = IsoBench.Camera.class;
        return (IsoBench.Camera) Proxy
            .newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, (c, m, args) -> {
                if (broken) throw new IllegalStateException("camera unavailable");
                if (m.getReturnType() == double.class) return 1d;
                throw new AssertionError("Unexpected camera motion: " + m.getName());
            });
    }

    @Test
    void cancellationStopsCameraAndClosesLogOnlyOnce() throws Exception {
        IsoBench run = new IsoBench(camera(false), folder.toFile());
        Field field = IsoBench.class.getDeclaredField("log");
        field.setAccessible(true);
        PrintWriter writer = (PrintWriter) field.get(run);
        assertFalse(run.done());
        run.close();
        run.close();
        assertTrue(run.done());
        run.beforeFrame();
        run.afterMap();
        writer.println("late write");
        assertTrue(writer.checkError());
        assertEquals(
            Collections.singletonList("CANCELLED"),
            Files.readAllLines(folder.resolve("wayfarmap-bench/bench.log")));
    }

    @Test
    void unavailableCameraDoesNotTouchThePreviousLog() throws Exception {
        Path log = Files.createDirectories(folder.resolve("wayfarmap-bench"))
            .resolve("bench.log");
        Files.write(log, Collections.singletonList("previous"));
        assertThrows(IllegalStateException.class, () -> new IsoBench(camera(true), folder.toFile()));
        assertEquals(Collections.singletonList("previous"), Files.readAllLines(log));
    }
}
