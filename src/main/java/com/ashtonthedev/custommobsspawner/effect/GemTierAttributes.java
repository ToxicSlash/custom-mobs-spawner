package com.ashtonthedev.custommobsspawner.effect;

import com.ashtonthedev.custommobsspawner.data.CustomMobsSpawnerLog;
import com.ashtonthedev.custommobsspawner.skill.GemTierProgression;
import net.minecraft.entity.attribute.EntityAttribute;
import net.minecraft.entity.attribute.EntityAttributeInstance;
import net.minecraft.entity.attribute.EntityAttributeModifier;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.effect.StatusEffect;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtList;
import net.minecraft.registry.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Identifier;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Tier II bonuses are flat per active gem family, not per passive stack.
 * Reuse the existing player tick, compare only socket NBT, and modify attributes
 * only when eligibility changes. No world/entity scan or persistent modifiers. */
public final class GemTierAttributes {
    private static final Map<UUID, State> STATES = new HashMap<>();
    private static List<Rule> rules;
    private record Rule(String family, StatusEffect passive, EntityAttribute attribute,
                        EntityAttributeModifier modifier) {}
    private static final class State {
        final ServerPlayerEntity player;
        NbtList sockets;
        int eligible;
        int active;
        State(ServerPlayerEntity player) { this.player = player; }
    }
    private GemTierAttributes() {}

    private static EntityAttribute attribute(String id) {
        return Registries.ATTRIBUTE.getOrEmpty(new Identifier(id)).orElse(null);
    }

    private static EntityAttribute maximumMana() {
        // Resolve once, tolerate missing RPGMana in a reduced runtime.
        try {
            Class<?> owner = Class.forName("com.cleannrooster.rpgmana.Rpgmana");
            for (String field : new String[]{"MAXMANA", "MANAMAX", "MAX_MANA"}) {
                try {
                    Object value = owner.getField(field).get(null);
                    if (value instanceof EntityAttribute attribute) return attribute;
                } catch (NoSuchFieldException ignored) {}
            }
        } catch (ReflectiveOperationException | LinkageError ignored) {}
        for (String id : new String[]{"rpgmana:max_mana", "rpgmana:maxmana", "rpgmana:mana_max"}) {
            EntityAttribute attribute = attribute(id);
            if (attribute != null) return attribute;
        }
        return null;
    }

    private static void add(List<Rule> list, String family, StatusEffect passive, EntityAttribute attribute,
                            String key, double amount, EntityAttributeModifier.Operation operation) {
        if (attribute == null) {
            CustomMobsSpawnerLog.warn("Tier II gem attribute unavailable: " + family + "/" + key);
            return;
        }
        UUID id = UUID.nameUUIDFromBytes(("cmobs:gem_tier_2/" + family + "/" + key).getBytes(StandardCharsets.UTF_8));
        list.add(new Rule(family, passive, attribute, new EntityAttributeModifier(id, "CMobs tier II " + family, amount, operation)));
    }

    private static List<Rule> rules() {
        if (rules != null) return rules;
        List<Rule> result = new ArrayList<>();
        var multiply = EntityAttributeModifier.Operation.MULTIPLY_BASE;
        var addition = EntityAttributeModifier.Operation.ADDITION;
        add(result, "ruby", ModStatusEffects.BLOODLUST, EntityAttributes.GENERIC_ATTACK_DAMAGE, "attack", .06, multiply);
        add(result, "sapphire", null, maximumMana(), "max_mana", .10, multiply);
        add(result, "diamond", ModStatusEffects.RESOLVE, EntityAttributes.GENERIC_ARMOR_TOUGHNESS, "toughness", 4, addition);
        add(result, "emerald", ModStatusEffects.VERDANT_GROWTH, attribute("zenith_attributes:healing_received"), "healing_received", .10, addition);
        add(result, "citrine", ModStatusEffects.STATIC, attribute("zenith_attributes:crit_damage"), "critical_damage", .20, addition);
        add(result, "citrine", ModStatusEffects.STATIC, attribute("spell_power:critical_damage"), "spell_critical_damage", .20, addition);
        add(result, "tanzanite", null, attribute("spell_power:frost"), "frost", .10, multiply);
        add(result, "jade", ModStatusEffects.FOCUS, attribute("ranged_weapon:damage"), "projectile", .10, multiply);
        add(result, "amethyst", ModStatusEffects.SHADOWFLOW, EntityAttributes.GENERIC_MOVEMENT_SPEED, "movement", .06, multiply);
        add(result, "topaz", null, attribute("spell_power:fire"), "fire", .10, multiply);
        add(result, "topaz", null, attribute("spell_power:arcane"), "arcane", .10, multiply);
        rules = List.copyOf(result);
        return rules;
    }

    public static void prune(MinecraftServer server) {
        STATES.entrySet().removeIf(entry -> server.getPlayerManager().getPlayer(entry.getKey()) != entry.getValue().player);
    }

    public static void update(ServerPlayerEntity player) {
        List<Rule> rules = rules();
        State state = STATES.get(player.getUuid());
        if (state == null || state.player != player) {
            state = new State(player);
            STATES.put(player.getUuid(), state);
            // Defensive cleanup for respawn/reload/copy; stable IDs never accumulate.
            for (Rule rule : rules) {
                EntityAttributeInstance attribute = player.getAttributeInstance(rule.attribute());
                if (attribute != null) attribute.removeModifier(rule.modifier().getId());
            }
        }
        ItemStack weapon = player.getMainHandStack();
        NbtList sockets = !weapon.isEmpty() && weapon.getNbt() != null
                && weapon.getNbt().get("Gems") instanceof NbtList list ? list : null;
        if (!Objects.equals(state.sockets, sockets)) {
            state.sockets = sockets == null ? null : sockets.copy();
            state.eligible = 0;
            if (sockets != null) {
                // Cache just the distinct family tiers for this socket revision.
                Map<String, Integer> tiers = new HashMap<>();
                for (int index = 0; index < rules.size(); index++) {
                    Rule rule = rules.get(index);
                    int tier = tiers.computeIfAbsent(rule.family(), family -> GemTierProgression.highestTier(weapon, family));
                    if (tier >= 2) state.eligible |= 1 << index;
                }
            }
        }
        int wanted = 0;
        if (player.isAlive()) {
            for (int remaining = state.eligible; remaining != 0; remaining &= remaining - 1) {
                int index = Integer.numberOfTrailingZeros(remaining);
                Rule rule = rules.get(index);
                if (rule.passive() == null || player.hasStatusEffect(rule.passive())) wanted |= 1 << index;
            }
        }
        for (int changed = state.active ^ wanted; changed != 0; changed &= changed - 1) {
            int index = Integer.numberOfTrailingZeros(changed);
            Rule rule = rules.get(index);
            EntityAttributeInstance attribute = player.getAttributeInstance(rule.attribute());
            if (attribute == null) continue;
            attribute.removeModifier(rule.modifier().getId());
            if ((wanted & (1 << index)) != 0) attribute.addTemporaryModifier(rule.modifier());
        }
        state.active = wanted;
    }
}
