package com.ashtonthedev.custommobsspawner.combat;

/** Transient outcome of a loaded projectile. No UUID map or tick work. */
public interface ProjectileOutcome {
    void cmobs$acceptedHit();
    boolean cmobs$tryRecordMiss();
}
