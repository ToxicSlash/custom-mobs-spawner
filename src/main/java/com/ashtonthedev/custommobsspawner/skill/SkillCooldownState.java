package com.ashtonthedev.custommobsspawner.skill;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Per-entity global/individual cooldowns and spell-proc interval bookkeeping.
 * Pending actions are deliberately owned by the scheduler, not this state.
 */
final class SkillCooldownState<K> {
    private final Map<UUID, Integer> global = new ConcurrentHashMap<>();
    private final Map<UUID, Map<K, Integer>> skills = new ConcurrentHashMap<>();
    private final Map<RollKey<K>, Long> spellRolls = new ConcurrentHashMap<>();

    void clear() {
        global.clear();
        skills.clear();
        spellRolls.clear();
    }

    boolean isOnCooldown(UUID entityId, K skillId) {
        return global.getOrDefault(entityId, 0) > 0
                || skills.getOrDefault(entityId, Map.of()).getOrDefault(skillId, 0) > 0;
    }

    void applyGlobal(UUID entityId, int ticks) {
        if (ticks > 0) global.merge(entityId, ticks, Math::max);
    }

    void apply(UUID entityId, K skillId, int globalTicks, int skillTicks) {
        applyGlobal(entityId, globalTicks);
        if (skillTicks > 0) {
            skills.computeIfAbsent(entityId, ignored -> new ConcurrentHashMap<>()).put(skillId, skillTicks);
        }
    }

    boolean trySpellRoll(UUID entityId, K skillId, long tick, int intervalTicks) {
        if (intervalTicks <= 0) return true;
        RollKey<K> key = new RollKey<>(entityId, skillId);
        long previous = spellRolls.getOrDefault(key, Long.MIN_VALUE);
        if (previous != Long.MIN_VALUE && tick - previous < intervalTicks) return false;
        spellRolls.put(key, tick);
        return true;
    }

    void clearSpellRolls(UUID entityId) {
        spellRolls.keySet().removeIf(key -> key.entityId().equals(entityId));
    }

    void tick(Predicate<UUID> exists, Consumer<UUID> onMissingCooldownOwner) {
        global.entrySet().removeIf(entry -> {
            UUID entityId = entry.getKey();
            int remaining = entry.getValue() - 1;
            if (!exists.test(entityId)) {
                onMissingCooldownOwner.accept(entityId);
                return true;
            }
            if (remaining <= 0) return true;
            global.put(entityId, remaining);
            return false;
        });

        skills.entrySet().removeIf(entry -> {
            UUID entityId = entry.getKey();
            Map<K, Integer> cooldowns = entry.getValue();
            if (!exists.test(entityId)) {
                onMissingCooldownOwner.accept(entityId);
                return true;
            }
            cooldowns.entrySet().removeIf(skillEntry -> {
                int remaining = skillEntry.getValue() - 1;
                if (remaining <= 0) return true;
                cooldowns.put(skillEntry.getKey(), remaining);
                return false;
            });
            return cooldowns.isEmpty();
        });
        spellRolls.keySet().removeIf(key -> !exists.test(key.entityId()));
    }

    private record RollKey<K>(UUID entityId, K skillId) {}
}
