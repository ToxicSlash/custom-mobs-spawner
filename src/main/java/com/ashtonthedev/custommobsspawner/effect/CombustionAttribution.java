package com.ashtonthedev.custommobsspawner.effect;

import java.util.UUID;

/** Entity-local attribution. No map of loaded entities, world or player references. */
public interface CombustionAttribution {
    record Source(UUID owner, int hops) {
        public Source {
            hops = Math.max(0, Math.min(2, hops));
        }
    }
    Source cmobs$getCombustionSource();
    void cmobs$setCombustionSource(Source source);
}
