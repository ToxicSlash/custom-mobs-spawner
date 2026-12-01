package com.ashtonthedev.custommobsspawner.skill;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;

public final class SkillActionTimingTest {
    private static JsonElement parse(String json) {
        return JsonParser.parseString(json);
    }

    private static JsonObject object(String json) {
        return parse(json).getAsJsonObject();
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void delays(List<SkillActionTiming.TelegraphStep> steps, int... expected) {
        require(steps.size() == expected.length, "wrong step count: " + steps);
        for (int i = 0; i < expected.length; i++) {
            require(steps.get(i).delayTicks() == expected[i], "wrong delay at " + i + ": " + steps);
        }
    }

    public static void main(String[] args) {
        delays(SkillActionTiming.readTelegraphSteps(parse("{}")), 10);
        delays(SkillActionTiming.readTelegraphSteps(parse("{\"delay_ticks\":-1}")), 0);
        delays(SkillActionTiming.readTelegraphSteps(parse("[{},null,{\"delay_ticks\":3},{\"delay_ticks\":-2},{\"delay_ticks\":4}]")), 0, 3, 3, 7);
        delays(SkillActionTiming.readTelegraphSteps(parse("true")));
        JsonElement actions = parse("[{\"type\":\"heal\"},{\"ticks\":4},{\"type\":\"delay\",\"delay_ticks\":3,\"ticks\":99},{\"type\":\"damage\",\"delay_ticks\":2},null,{\"type\":\"effect\",\"delay_ticks\":-1}]");
        String original = actions.toString();
        List<SkillActionTiming.TelegraphStep> steps = SkillActionTiming.readDelayedActionSteps(actions);
        delays(steps, 0, 9, 9);
        require(steps.get(1).json().getAsJsonArray("actions").get(0).getAsJsonObject().get("type").getAsString().equals("damage"), "action wrapping");
        require(actions.toString().equals(original), "input mutated");
        delays(SkillActionTiming.readDelayedActionSteps(parse("{}")));
        delays(SkillActionTiming.readDelayedActionSteps(parse("[{\"type\":\"delay\",\"ticks\":2}]")));
        require(SkillActionTiming.hasDelayedActionList(object("{\"actions\":[{\"ticks\":0}]}"), "actions"), "zero delay detection");
        require(!SkillActionTiming.hasDelayedActionList(object("{\"actions\":[null,{\"type\":\"damage\"}]}"), "actions"), "ordinary actions");
        require(!SkillActionTiming.hasDelayedActionList(object("{}"), "actions"), "missing actions");
        JsonObject interval = object("{\"aura_interval_ticks\":3,\"interval_ticks\":2}");
        require(SkillActionTiming.hasActionInterval(interval), "interval detection");
        require(SkillActionTiming.actionIntervalReady(interval, 0), "initial action");
        require(!SkillActionTiming.actionIntervalReady(interval, 2), "aura takes precedence");
        require(SkillActionTiming.actionIntervalReady(interval, 3), "interval boundary");
        require(SkillActionTiming.actionIntervalTicks(object("{\"interval_ticks\":0}")) == 1, "interval clamp");
        require(SkillActionTiming.actionIntervalTicks(object("{}")) == 1, "default interval");
        require(!SkillActionTiming.hasActionInterval(object("{}")), "absent interval");
        System.out.println("CMOBS_SKILL_ACTION_TIMING_OK");
    }
}
