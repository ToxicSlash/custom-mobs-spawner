package com.ashtonthedev.custommobsspawner.combat;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Server-thread-only transient rage proc deadlines. No entity references or
 * permanent UUID retention; the server clock survives dimension changes. */
public final class SpellRageCooldowns {
    private static final int COOLDOWN_TICKS = 10;
    private static final int CLEANUP_INTERVAL_TICKS = 100;
    private static final Map<UUID, Long> UNTIL = new HashMap<>();

    private SpellRageCooldowns() {}

    public static boolean blocked(UUID id, long tick) {
        Long until = UNTIL.get(id);
        if (until == null) return false;
        if (tick < until) return true;
        UNTIL.remove(id);
        return false;
    }

    public static void record(UUID id, long tick) {
        UNTIL.put(id, tick + COOLDOWN_TICKS);
    }

    public static void tick(long tick) {
        if (!UNTIL.isEmpty() && tick % CLEANUP_INTERVAL_TICKS == 0)
            UNTIL.values().removeIf(until -> until <= tick);
    }

    public static void stopped() {
        UNTIL.clear();
    }
}
