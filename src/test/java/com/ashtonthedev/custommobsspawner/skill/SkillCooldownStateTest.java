package com.ashtonthedev.custommobsspawner.skill;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

public final class SkillCooldownStateTest {
    private static void require(boolean actual, String message) {
        if (!actual) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        SkillCooldownState<String> state = new SkillCooldownState<>();
        UUID a = new UUID(0, 1), b = new UUID(0, 2);
        Set<UUID> loaded = new HashSet<>(Set.of(a, b));
        Set<UUID> missing = new HashSet<>();
        state.apply(a, "first", 3, 5);
        state.applyGlobal(a, 1);
        require(state.isOnCooldown(a, "other"), "global cooldown applies across skills");
        require(!state.isOnCooldown(b, "first"), "separate entity");
        for (int i = 0; i < 2; i++) state.tick(loaded::contains, missing::add);
        require(state.isOnCooldown(a, "other"), "shorter global application cannot shorten cooldown");
        state.tick(loaded::contains, missing::add);
        require(!state.isOnCooldown(a, "other"), "global expiry at exact tick");
        require(state.isOnCooldown(a, "first"), "individual cooldown survives global expiry");
        state.tick(loaded::contains, missing::add);
        state.tick(loaded::contains, missing::add);
        require(!state.isOnCooldown(a, "first"), "individual expiry");
        state.apply(a, "first", 0, 5);
        state.apply(a, "first", 0, 1);
        state.tick(loaded::contains, missing::add);
        require(!state.isOnCooldown(a, "first"), "individual overwrite semantics preserved");
        require(state.trySpellRoll(a, "first", 10, 3), "first spell roll");
        require(!state.trySpellRoll(a, "first", 10, 3), "same tick blocked");
        require(!state.trySpellRoll(a, "first", 12, 3), "interval not elapsed");
        require(state.trySpellRoll(a, "first", 13, 3), "exact interval allowed");
        require(state.trySpellRoll(a, "other", 13, 3), "separate spell");
        require(state.trySpellRoll(b, "first", 13, 3), "separate owner");
        require(state.trySpellRoll(a, "first", 13, 0), "disabled interval");
        require(!state.trySpellRoll(a, "first", 13, 3), "disabled interval does not update roll");
        state.clearSpellRolls(a);
        require(state.trySpellRoll(a, "first", 13, 3), "owner cancel resets spell rolls");
        require(!state.trySpellRoll(b, "first", 13, 3), "cancel does not affect peer");
        state.apply(b, "first", 10, 10);
        loaded.remove(b);
        state.tick(loaded::contains, missing::add);
        require(missing.equals(Set.of(b)), "unloaded owner notified");
        require(!state.isOnCooldown(b, "first"), "unloaded cooldown removed");
        require(state.trySpellRoll(b, "first", 14, 3), "unloaded spell roll removed");
        state.apply(a, "first", 10, 10);
        state.clear();
        require(!state.isOnCooldown(a, "first"), "reload clears cooldown");
        require(state.trySpellRoll(a, "first", 14, 3), "reload clears spell roll");
        // Mob deadlines are independent of transient player/roll state. Save
        // before expiry, restore at a later world tick, and keep exact boundary.
        var first = new net.minecraft.util.Identifier("cmobs", "first");
        var other = new net.minecraft.util.Identifier("cmobs", "other");
        MobSkillCooldowns mob = new MobSkillCooldowns();
        mob.apply(first, 100, 30, 100);
        mob.applyGlobal(105, 1);
        var saved = mob.write(110);
        var restored = MobSkillCooldowns.read(saved);
        require(restored.blocked(other, 129), "global deadline survived serialization");
        require(!restored.blocked(other, 130), "global deadline expires exactly");
        require(restored.blocked(first, 199), "skill deadline survived unload/restart");
        require(!restored.blocked(first, 200), "skill deadline expires exactly");
        require(restored.write(200).isEmpty(), "expired deadlines not retained on disk");
        require(!MobSkillCooldowns.read(new net.minecraft.nbt.NbtCompound()).blocked(first, 100), "old save no cooldown");
        mob.apply(first, 201, 0, 10);
        mob.apply(first, 202, 0, 1);
        require(!mob.blocked(first, 203), "individual overwrite semantics");
        require(mob.write(300).isEmpty(), "expired owners need no global storage");
        System.out.println("CMOBS_SKILL_COOLDOWN_STATE_OK");
    }
}
