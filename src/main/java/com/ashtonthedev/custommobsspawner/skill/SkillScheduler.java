package com.ashtonthedev.custommobsspawner.skill;

import net.minecraft.entity.damage.DamageSource;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiPredicate;

import com.ashtonthedev.custommobsspawner.skill.SkillActionTiming.TelegraphStep;

/** Owns scheduled state and conditional transitions; execution stays in the registry. */
final class SkillScheduler {
    private final Map<PendingSkillKey, PendingSkillState> pending = new ConcurrentHashMap<>();
    private final Map<UUID, ScheduledActionState> scheduled = new ConcurrentHashMap<>();

    void clear() {
        pending.clear();
        scheduled.clear();
    }

    void cancel(UUID ownerId) {
        pending.keySet().removeIf(key -> key.entityId().equals(ownerId));
        scheduled.entrySet().removeIf(entry -> entry.getValue().entityId().equals(ownerId));
    }

    boolean hasPending(PendingSkillKey key) {
        return pending.containsKey(key);
    }

    void putPending(PendingSkillKey key, PendingSkillState state) {
        pending.put(key, state);
    }

    void putScheduled(UUID id, ScheduledActionState state) {
        scheduled.put(id, state);
    }

    boolean isCurrent(PendingSkillKey key, PendingSkillState state) {
        return pending.get(key) == state;
    }

    void advancePending(PendingSkillKey key, PendingSkillState state, int ageTicks) {
        pending.replace(key, state, state.withAgeTicks(ageTicks));
    }

    void advanceScheduled(UUID id, ScheduledActionState state, int ageTicks) {
        scheduled.replace(id, state, state.withAgeTicks(ageTicks));
    }

    void tickPending(BiPredicate<PendingSkillKey, PendingSkillState> remove) {
        pending.entrySet().removeIf(entry -> remove.test(entry.getKey(), entry.getValue()));
    }

    void tickScheduled(BiPredicate<UUID, ScheduledActionState> remove) {
        scheduled.entrySet().removeIf(entry -> remove.test(entry.getKey(), entry.getValue()));
    }

    record PendingSkillKey(UUID entityId, Identifier skillId) {
    }

    record PendingSkillState(int ageTicks, List<TelegraphStep> steps, DamageSource source, float sourceDamageAmount, Vec3d lockedDirection, UUID targetId, boolean runBodyOnComplete, float procCoefficient, int comboCount) {
        int totalDelayTicks() {
            return steps.isEmpty() ? 0 : steps.get(steps.size() - 1).delayTicks();
        }

        PendingSkillState withAgeTicks(int ageTicks) {
            return new PendingSkillState(ageTicks, steps, source, sourceDamageAmount, lockedDirection, targetId, runBodyOnComplete, procCoefficient, comboCount);
        }
    }

    record ScheduledActionState(UUID entityId, int ageTicks, List<TelegraphStep> steps, DamageSource source, float sourceDamageAmount, Vec3d lockedDirection, UUID targetId, float procCoefficient, int comboCount) {
        int totalDelayTicks() {
            return steps.isEmpty() ? 0 : steps.get(steps.size() - 1).delayTicks();
        }

        ScheduledActionState withAgeTicks(int ageTicks) {
            return new ScheduledActionState(entityId, ageTicks, steps, source, sourceDamageAmount, lockedDirection, targetId, procCoefficient, comboCount);
        }
    }

}
