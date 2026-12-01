package com.ashtonthedev.custommobsspawner.skill;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public final class GemTierProgressionTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
    private static JsonObject sample(String family, String effect) {
        return JsonParser.parseString("{\"conditions\":[{\"type\":\"weapon_gem\",\"gem_type\":\""+family+"\",\"gem_tier\":1}],\"combo_increase_proc%\":0.05,\"actions\":[{\"type\":\"effect\",\"id\":\"cmobs:"+effect+"\",\"duration\":80,\"duration_increment\":40,\"max_duration\":100,\"max_amplifier\":2}]}").getAsJsonObject();
    }
    public static void main(String[] args) {
        JsonObject original = sample("ruby", "bloodlust");
        for (int tier = 1; tier <= 5; tier++) {
            JsonObject v = GemTierProgression.variant(original, "ruby", tier);
            check(v.getAsJsonArray("conditions").get(0).getAsJsonObject().get("gem_tier").getAsInt() == tier, "tier");
            check(Math.abs(v.get("combo_increase_proc%").getAsFloat() - (0.05F + (tier-1)*0.01F)) < 0.00001F, "chance");
            JsonObject a = v.getAsJsonArray("actions").get(0).getAsJsonObject();
            check(a.get("duration").getAsInt() == 80 + 8 * (tier-1), "duration");
            check(a.get("duration_increment").getAsInt() == 40 + 4 * (tier-1), "increment");
            check(a.get("max_duration").getAsInt() == 100 + 10 * (tier-1), "cap");
            check(a.get("max_amplifier").getAsInt() == (tier >= 4 ? 3 : 2), "stack cap");
            check(GemTierProgression.tierForId("smitherz:t"+tier+"_ruby", "ruby") == tier, "registered naming");
        }
        check(original.getAsJsonArray("conditions").get(0).getAsJsonObject().get("gem_tier").getAsInt() == 1, "source mutated");
        check(GemTierProgression.tierForId("other:t5_ruby","ruby") == 0, "foreign namespace");
        check(GemTierProgression.tierForId("smitherz:t6_ruby","ruby") == 0, "future tier");
        check(GemTierProgression.tierForId("smitherz:t5_jade","ruby") == 0, "wrong family");
        check(GemTierProgression.familyFor("cmobs","gem_skills/ruby/tier_1").equals("ruby"), "built-in");
        check(GemTierProgression.familyFor("other","gem_skills/ruby/tier_1") == null, "external");
        check(GemTierProgression.familyFor("cmobs","gem_skills/citrine/tier_1_discharge") == null, "discharge unchanged");
        for (String[] pair : new String[][]{{"tanzanite","soulchill"},{"amethyst","shadowflow"},{"topaz","combustion"}}) {
            JsonObject a = GemTierProgression.variant(sample(pair[0],pair[1]), pair[0], 5).getAsJsonArray("actions").get(0).getAsJsonObject();
            check(a.get("max_amplifier").getAsInt() == 2, "special cap " + pair[0]);
            if (pair[1].equals("combustion")) check(a.get("duration").getAsInt() == 80, "detonation unchanged");
        }
        System.out.println("CMOBS_GEM_TIER_PROGRESSION_OK");
    }
}
