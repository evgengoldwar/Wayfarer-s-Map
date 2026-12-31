package WayFarMap.client;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class MobIconFailuresTest {

    @Test
    void countsDistinctTypesOnlySinceTheLastSuccess() {
        MobIconFailures failures = new MobIconFailures();
        for (int i = 0; i < 10; i++) {
            assertFalse(failures.failed(String.class));
        }
        assertFalse(failures.failed(Integer.class));
        assertFalse(failures.failed(Long.class));
        assertFalse(failures.failed(Double.class));
        failures.clear();
        assertFalse(failures.failed(Float.class));
        assertFalse(failures.failed(Boolean.class));
        assertFalse(failures.failed(Short.class));
        assertFalse(failures.failed(Byte.class));
        assertTrue(failures.failed(Character.class));
        assertTrue(failures.disabled());
        failures.clear();
        assertFalse(failures.disabled());
    }
}
