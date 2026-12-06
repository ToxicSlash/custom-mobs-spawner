package com.ashtonthedev.custommobsspawner.skill;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.util.Identifier;

/**
 * Entity-owned cooldown deadlines in persisted world game ticks (not time-of-day).
 * Unloaded time counts while the world runs; offline time does not. No world
 * lookup, global UUID retention, or per-tick decrement is required.
 */
public final class MobSkillCooldowns {
    private long globalUntil;
    private final Map<Identifier, Long> until = new HashMap<>();

    public boolean blocked(Identifier skill, long now) {
        if (globalUntil > now) return true;
        Long deadline = until.get(skill);
        if (deadline == null) return false;
        if (deadline > now) return true;
        until.remove(skill);
        return false;
    }

    public void applyGlobal(long now, int ticks) {
        if (ticks > 0) globalUntil = Math.max(globalUntil, now + ticks);
    }

    public void apply(Identifier skill, long now, int globalTicks, int skillTicks) {
        prune(now);
        applyGlobal(now, globalTicks);
        if (skillTicks > 0) until.put(skill, now + skillTicks);
    }

    private void prune(long now) {
        if (globalUntil <= now) globalUntil = 0;
        until.values().removeIf(deadline -> deadline <= now);
    }

    public NbtCompound write(long now) {
        prune(now);
        NbtCompound result = new NbtCompound();
        if (globalUntil > now) result.putLong("GlobalUntil", globalUntil);
        if (!until.isEmpty()) {
            NbtCompound skills = new NbtCompound();
            until.forEach((skill, deadline) -> skills.putLong(skill.toString(), deadline));
            result.put("Skills", skills);
        }
        return result;
    }

    public static MobSkillCooldowns read(NbtCompound nbt) {
        MobSkillCooldowns state = new MobSkillCooldowns();
        state.globalUntil = Math.max(0, nbt.getLong("GlobalUntil"));
        NbtCompound skills = nbt.getCompound("Skills");
        for (String key : skills.getKeys()) {
            Identifier skill = Identifier.tryParse(key);
            if (skill != null && skills.contains(key, NbtElement.LONG_TYPE)) {
                long deadline = skills.getLong(key);
                if (deadline > 0) state.until.put(skill, deadline);
            }
        }
        return state;
    }
}
