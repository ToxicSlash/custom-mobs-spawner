package com.ashtonthedev.custommobsspawner.skill;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import net.smitherz.item.Gem;

import java.util.Map;

/** Built-in immediate gem passives share one stable skill ID/cooldown across all five tiers.
 * Compile the five immutable-by-convention JSON definitions at reload, not on hits or ticks.
 * External exact-tier weapon_gem conditions are unchanged. */
public final class GemTierProgression {
    private static final Map<String, String> PRIMARY = Map.of(
            "ruby", "bloodlust", "sapphire", "mana_ward", "diamond", "resolve",
            "emerald", "verdant_growth", "citrine", "static", "tanzanite", "soulchill",
            "jade", "focus", "amethyst", "shadowflow", "topaz", "kindle");
    private GemTierProgression() {}

    static String familyFor(String namespace, String path) {
        if (!"cmobs".equals(namespace) || !path.startsWith("gem_skills/")) return null;
        String[] parts = path.split("/");
        if (parts.length != 3 || !PRIMARY.containsKey(parts[1])) return null;
        if (!parts[2].equals("tier_1") && !parts[2].equals("tier_1_inflict")
                && !parts[2].equals("tier_1_bloodlust_posture")) return null;
        return parts[1];
    }

    private static JsonObject gemCondition(JsonObject json, String family) {
        if (!json.has("conditions") || !json.get("conditions").isJsonArray()) return null;
        for (JsonElement entry : json.getAsJsonArray("conditions")) {
            if (!entry.isJsonObject()) continue;
            JsonObject c = entry.getAsJsonObject();
            if (c.has("type") && "weapon_gem".equals(c.get("type").getAsString())
                    && c.has("gem_type") && family.equals(c.get("gem_type").getAsString())
                    && c.has("gem_tier") && c.get("gem_tier").getAsInt() == 1
                    && !c.has("id") && !c.has("gem_id")
                    && (!c.has("slot") || "mainhand".equals(c.get("slot").getAsString()))) return c;
        }
        return null;
    }

    static JsonObject variant(JsonObject original, String family, int tier) {
        return variant(original, family, tier, 1);
    }

    static JsonObject variant(JsonObject original, String family, int tier, int copies) {
        if (tier < 1 || tier > 5) throw new IllegalArgumentException("Gem tier " + tier);
        JsonObject json = original.deepCopy();
        JsonObject condition = gemCondition(json, family);
        if (condition == null) throw new IllegalArgumentException("No matching gem condition");
        condition.addProperty("gem_tier", tier);
        if (json.has("combo_increase_proc%")) {
            json.addProperty("combo_increase_proc%", json.get("combo_increase_proc%").getAsFloat() + (tier - 1) * 0.01F);
        }
        if (json.has("actions") && json.get("actions").isJsonArray()) {
            for (JsonElement element : json.getAsJsonArray("actions")) {
                if (!element.isJsonObject()) continue;
                JsonObject action = element.getAsJsonObject();
                if (!action.has("type") || !"effect".equals(action.get("type").getAsString()) || !action.has("id")) continue;
                String id = action.get("id").getAsString();
                boolean primary = ("cmobs:" + PRIMARY.get(family)).equals(id);
                boolean shadowphase = "amethyst".equals(family) && "cmobs:shadowphase".equals(id);
                // Do not lengthen Combustion's detonation timer or change freeze thresholds.
                if (primary || shadowphase) {
                    for (String key : new String[]{"duration", "duration_increment", "max_duration"}) {
                        if (action.has(key)) action.addProperty(key, Math.round(scaledTicks(action.get(key).getAsInt(), tier) * (float) net.smitherz.util.GemInfusion.resonance(copies)));
                    }
                    if (tier >= 4 && primary && action.has("max_amplifier")
                            && !"amethyst".equals(family) && !"tanzanite".equals(family)) {
                        action.addProperty("max_amplifier", action.get("max_amplifier").getAsInt() + 1);
                    }
                }
            }
        }
        return json;
    }

    static int scaledTicks(int ticks, int tier) {
        return ticks <= 0 ? ticks : Math.round(ticks * (1.0F + (tier - 1) * 0.10F));
    }

    static Compiled compile(CustomSkillDefinition skill) {
        if (!skill.playerSkill()) return null;
        String family = familyFor(skill.id().getNamespace(), skill.id().getPath());
        if (family == null || gemCondition(skill.json(), family) == null) return null;
        if (skill.json().has("gem_tier_progression") && !skill.json().get("gem_tier_progression").getAsBoolean()) return null;
        CustomSkillDefinition[][] variants = new CustomSkillDefinition[5][6];
        variants[0][0] = skill;
        for (int tier = 1; tier <= 5; tier++) for (int copies = 1; copies <= 6; copies++) {
            if (tier == 1 && copies == 1) continue;
            variants[tier - 1][copies - 1] = new CustomSkillDefinition(skill.id(), skill.trigger(), skill.predicate(),
                    skill.chance(), skill.intervalTicks(), skill.cooldownTicks(), skill.globalCooldownTicks(),
                    skill.playerSkill(), variant(skill.json(), family, tier, copies));
        }
        return new Compiled(family, variants);
    }

    record Compiled(String family, CustomSkillDefinition[][] variants) {
        CustomSkillDefinition select(LivingEntity owner) {
            if (!(owner instanceof PlayerEntity player)) return null;
            int packed = tierAndCount(player.getMainHandStack(), family);
            int tier = packed >> 3, count = packed & 7;
            return tier == 0 ? null : variants[tier - 1][count - 1];
        }
    }

    public static int highestTier(ItemStack weapon, String family) {
        return tierAndCount(weapon, family) >> 3;
    }
    private static int tierAndCount(ItemStack weapon, String family) {
        if (weapon.isEmpty() || !weapon.hasNbt()) return 0;
        NbtCompound nbt = weapon.getNbt();
        if (nbt == null || !nbt.contains("Gems", NbtElement.LIST_TYPE)) return 0;
        NbtList gems = nbt.getList("Gems", NbtElement.COMPOUND_TYPE);
        int highest = 0, count = 0;
        for (int i = 0; i < gems.size(); i++) {
            NbtCompound gem = gems.getCompound(i);
            int tier = tierForId(gem.getString("id"), family);
            if (tier == 0 || gem.getByte("Count") <= 0) continue;
            Identifier id = Identifier.tryParse(gem.getString("id"));
            if (id != null && Registries.ITEM.getOrEmpty(id).orElse(null) instanceof Gem) {
                highest = Math.max(highest, tier);
                count = Math.min(6, count + 1);
            }
        }
        return (highest << 3) | count;
    }

    static int tierForId(String id, String family) {
        // Only actual t1..t5 SmitherZ items qualify. No accidental foreign/awakened matches.
        if (!id.startsWith("smitherz:t") || id.length() < 13 || id.charAt(11) != '_') return 0;
        int tier = id.charAt(10) - '0';
        return tier >= 1 && tier <= 5 && id.substring(12).equals(family) ? tier : 0;
    }
}
