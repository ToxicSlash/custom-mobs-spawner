package com.ashtonthedev.custommobsspawner.combat;

import java.util.Map;
import java.util.UUID;

/** Cheap, deterministic boundary and lifecycle check for the transient cache. */
public final class SpellRageCooldownsTest {
    private static void require(boolean actual, String message) {
        if (!actual) throw new AssertionError(message);
    }

    public static void main(String[] args) throws ReflectiveOperationException {
        UUID a = new UUID(0, 1), b = new UUID(0, 2);
        SpellRageCooldowns.stopped();
        try {
            require(!SpellRageCooldowns.blocked(a, 10), "first proc eligible");
            SpellRageCooldowns.record(a, 10);
            require(SpellRageCooldowns.blocked(a, 19), "ten-tick interval");
            require(!SpellRageCooldowns.blocked(a, 20), "exact expiry");
            require(!SpellRageCooldowns.blocked(b, 19), "independent actor");
            for (int n = 1; n <= 10000; n++) {
                SpellRageCooldowns.record(new UUID(1, n), 20);
            }
            SpellRageCooldowns.record(b, 95);
            SpellRageCooldowns.tick(100);
            var field = SpellRageCooldowns.class.getDeclaredField("UNTIL");
            field.setAccessible(true);
            Map<?, ?> entries = (Map<?, ?>) field.get(null);
            require(entries.size() == 1 && entries.containsKey(b), "purge expired UUIDs, retain active entry");
            require(SpellRageCooldowns.blocked(b, 104), "sweep preserves cooldown");
            SpellRageCooldowns.stopped();
            require(entries.isEmpty() && !SpellRageCooldowns.blocked(b, 0), "stop clears old server clock state");
            System.out.println("CMOBS_SPELL_RAGE_COOLDOWN_REGRESSION_OK");
        } finally {
            SpellRageCooldowns.stopped();
        }
    }
}
