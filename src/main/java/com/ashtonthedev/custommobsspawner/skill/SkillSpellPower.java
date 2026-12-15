package com.ashtonthedev.custommobsspawner.skill;

import com.google.gson.JsonObject;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.attribute.EntityAttributes;
import net.spell_engine.api.spell.Spell;
import net.spell_power.api.SpellPower;

/** Spell Engine impact copies and power calculations, without mutating registry spell definitions. */
final class SkillSpellPower {
    private SkillSpellPower() {
    }

    static Spell adjustedSpell(Spell spell, JsonObject action) {
        boolean hasImpactAdjustment = action.has("damage_override")
                || action.has("impact_damage_multiplier")
                || action.has("impact_min_power");
        if (!hasImpactAdjustment || spell.impact == null || spell.impact.length == 0) {
            return spell;
        }

        Spell adjusted = new Spell();
        adjusted.school = spell.school;
        adjusted.range = spell.range;
        adjusted.group = spell.group;
        adjusted.learn = spell.learn;
        adjusted.mode = spell.mode;
        adjusted.cast = spell.cast;
        adjusted.item_use = spell.item_use;
        adjusted.arrow_perks = spell.arrow_perks;
        adjusted.release = spell.release;
        adjusted.area_impact = spell.area_impact;
        adjusted.cost = spell.cost;
        adjusted.impact = new Spell.Impact[spell.impact.length];

        for (int index = 0; index < spell.impact.length; index++) {
            adjusted.impact[index] = adjustedImpact(spell.impact[index], action);
        }
        return adjusted;
    }

    private static Spell.Impact adjustedImpact(Spell.Impact impact, JsonObject action) {
        if (impact == null) {
            return null;
        }

        Spell.Impact adjusted = new Spell.Impact();
        adjusted.school = impact.school;
        adjusted.particles = impact.particles;
        adjusted.sound = impact.sound;
        adjusted.action = adjustedImpactAction(impact.action, action);
        return adjusted;
    }

    private static Spell.Impact.Action adjustedImpactAction(Spell.Impact.Action impactAction, JsonObject action) {
        if (impactAction == null) {
            return null;
        }

        Spell.Impact.Action adjusted = new Spell.Impact.Action();
        adjusted.type = impactAction.type;
        adjusted.apply_to_caster = impactAction.apply_to_caster;
        adjusted.min_power = action.has("impact_min_power") ? action.get("impact_min_power").getAsFloat() : impactAction.min_power;
        adjusted.damage = adjustedImpactDamage(impactAction.damage, action);
        adjusted.heal = impactAction.heal;
        adjusted.status_effect = impactAction.status_effect;
        adjusted.fire = impactAction.fire;
        adjusted.spawn = impactAction.spawn;
        adjusted.spawns = impactAction.spawns;
        adjusted.teleport = impactAction.teleport;
        return adjusted;
    }

    private static Spell.Impact.Action.Damage adjustedImpactDamage(Spell.Impact.Action.Damage damage, JsonObject action) {
        if (damage == null) {
            return null;
        }

        Spell.Impact.Action.Damage adjusted = new Spell.Impact.Action.Damage();
        adjusted.bypass_iframes = damage.bypass_iframes;
        adjusted.knockback = damage.knockback;
        if (action.has("damage_override")) {
            adjusted.spell_power_coefficient = action.get("damage_override").getAsFloat();
        } else {
            float multiplier = action.has("impact_damage_multiplier") ? action.get("impact_damage_multiplier").getAsFloat() : 1.0F;
            adjusted.spell_power_coefficient = damage.spell_power_coefficient * Math.max(0.0F, multiplier);
        }
        return adjusted;
    }

    static SpellPower.Result spellPower(LivingEntity caster, Spell spell, JsonObject action) {
        SpellPower.Result power = SpellPower.getSpellPower(spell.school, caster);
        if (action.has("damage_override")) {
            double coefficient = firstDamageCoefficient(spell);
            double baseValue = coefficient <= 0.0D ? action.get("damage_override").getAsDouble() : action.get("damage_override").getAsDouble() / coefficient;
            return new SpellPower.Result(power.school(), Math.max(0.0D, baseValue), 0.0D, power.criticalDamage());
        }
        if (action.has("attack_damage_scale") || action.has("spell_power_scale") || action.has("flat_damage")) {
            double attackDamageScale = action.has("attack_damage_scale") ? Math.max(0.0D, action.get("attack_damage_scale").getAsDouble()) : 0.0D;
            double spellPowerScale = action.has("spell_power_scale") ? Math.max(0.0D, action.get("spell_power_scale").getAsDouble()) : 1.0D;
            double flatDamage = action.has("flat_damage") ? Math.max(0.0D, action.get("flat_damage").getAsDouble()) : 0.0D;
            // Passive casters need not have a generic.attack_damage instance.
            // Do not even resolve it for flat/spell-power-only skill definitions.
            var attack = attackDamageScale > 0.0D
                    ? caster.getAttributeInstance(EntityAttributes.GENERIC_ATTACK_DAMAGE) : null;
            double attackContribution = attack == null ? 0.0D : attack.getValue() * attackDamageScale;
            double damage = flatDamage + attackContribution + power.baseValue() * spellPowerScale;
            double coefficient = firstDamageCoefficient(spell);
            double baseValue = coefficient <= 0.0D ? damage : damage / coefficient;
            return new SpellPower.Result(power.school(), Math.max(0.0D, baseValue), power.criticalChance(), power.criticalDamage());
        }
        double multiplier = action.has("power_multiplier")
                ? Math.max(0.0D, action.get("power_multiplier").getAsDouble())
                : action.has("damage_multiplier") ? Math.max(0.0D, action.get("damage_multiplier").getAsDouble()) : 1.0D;
        if (multiplier == 1.0D) {
            return power;
        }
        return new SpellPower.Result(
                power.school(),
                power.baseValue() * multiplier,
                power.criticalChance(),
                power.criticalDamage()
        );
    }

    private static double firstDamageCoefficient(Spell spell) {
        if (spell.impact == null) {
            return 0.0D;
        }
        for (Spell.Impact impact : spell.impact) {
            if (impact == null || impact.action == null || impact.action.damage == null) {
                continue;
            }
            if (impact.action.damage.spell_power_coefficient > 0.0F) {
                return impact.action.damage.spell_power_coefficient;
            }
        }
        return 0.0D;
    }

}
