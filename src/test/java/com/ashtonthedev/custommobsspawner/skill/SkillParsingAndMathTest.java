package com.ashtonthedev.custommobsspawner.skill;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public final class SkillParsingAndMathTest {
    private static JsonObject json(String value) {
        return JsonParser.parseString(value).getAsJsonObject();
    }
    private static void expect(Object actual, Object expected) {
        if (!java.util.Objects.equals(actual, expected)) throw new AssertionError(actual + " != " + expected);
    }
    private static void near(double actual, double expected) {
        if (!Double.isFinite(actual) || Math.abs(actual - expected) > 1e-9) {
            throw new AssertionError(actual + " != " + expected);
        }
    }
    public static void main(String[] args) {
        JsonObject aliases = json("{\"id\":\"first\",\"gem_id\":\"second\",\"tier\":2,\"gem_tier\":1}");
        expect(SkillJson.firstString(aliases, "id", "gem_id"), "first");
        expect(SkillJson.firstString(aliases, "missing", "gem_id"), "second");
        expect(SkillJson.firstString(aliases, "missing"), null);
        expect(SkillJson.firstInt(aliases, -1, "gem_tier", "tier"), 1);
        expect(SkillJson.firstInt(aliases, -1, "missing"), -1);
        expect(SkillJson.smitherzGemType("smitherz:t3_ruby"), "ruby");
        expect(SkillJson.smitherzGemTier("smitherz:t3_ruby"), 3);
        expect(SkillJson.smitherzGemType("ruby"), "ruby");
        expect(SkillJson.smitherzGemTier("ruby"), -1);
        expect(SkillJson.smitherzGemTier("smitherz:tbad_ruby"), -1);
        expect(SkillJson.smitherzGemType("t3_"), "t3_");
        expect(SkillJson.effectLevelBound(json("{\"min_level\":4,\"amount\":{\"min\":2}}"), "min_level", "min", -1), 4);
        expect(SkillJson.effectLevelBound(json("{\"amount\":{\"min\":2}}"), "min_level", "min", -1), 2);
        expect(SkillJson.effectLevelBound(json("{\"amount\":3}"), "min_level", "min", -1), -1);
        expect(SkillJson.actionTargetMode(json("{\"selector\":\"living\",\"target\":\"self\"}"), "owner"), "living");
        expect(SkillJson.actionTargetMode(json("{\"selector\":{},\"target\":\"self\"}"), "owner"), "self");
        expect(SkillJson.actionTargetMode(json("{}"), "owner"), "owner");

        expect(SkillActionTiming.auraSchedulerTickIntervalTicks(json("{}")), 20);
        JsonObject aura = json("{\"tick_interval_ticks\":10,\"aura_tick\":[{\"target\":\"self\",\"interval_ticks\":2},{\"target\":\"living\",\"interval_ticks\":5}],\"aura_nearby\":[{\"interval_ticks\":3}]}");
        expect(SkillActionTiming.auraSchedulerTickIntervalTicks(aura), 2);
        expect(SkillActionTiming.auraTargetScanReady(aura, 2), false);
        expect(SkillActionTiming.auraTargetScanReady(aura, 3), true);
        expect(SkillActionTiming.auraTargetScanReady(aura, 5), true);
        expect(SkillActionTiming.auraTargetScanReady(json("{\"tick_interval_ticks\":4,\"aura_nearby_effects\":[]}"), 4), true);
        expect(SkillActionTiming.auraTargetScanReady(json("{\"tick_interval_ticks\":4,\"aura_nearby_effects\":[]}"), 3), false);

        near(SkillProjectileMath.projectileFlightTicks(4, 10, 2, 0, 1, 1), 2);
        near(SkillProjectileMath.projectileFlightTicks(0, 10, 0, 0, 1, 2), 5);
        near(SkillProjectileMath.projectileFlightTicks(0, 0, 2, 1, 1, 1), 5);
        near(SkillProjectileMath.projectileFlightTicks(2.5, 0, 2, 1, 1, 1), 3.5);
        near(SkillProjectileMath.projectileHorizontalTravelFactor(3, 0.5), 1.75);
        near(SkillProjectileMath.projectileHorizontalTravelFactor(3, 1), 3);
        near(SkillProjectileMath.projectileHorizontalTravelFactor(3, -1), 1);
        near(SkillProjectileMath.projectileHorizontalTravelFactor(0, 1), 1);
        System.out.println("CMOBS_SKILL_PARSING_AND_MATH_OK");
    }
}
