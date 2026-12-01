package com.ashtonthedev.custommobsspawner.skill;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/** Stateless parsing and timing rules shared by the skill scheduler and actions. */
final class SkillActionTiming {
    private SkillActionTiming() {
    }

    static List<TelegraphStep> readTelegraphSteps(JsonElement telegraphJson) {
        List<TelegraphStep> steps = new ArrayList<>();
        if (telegraphJson.isJsonObject()) {
            JsonObject step = telegraphJson.getAsJsonObject();
            int delayTicks = step.has("delay_ticks") ? Math.max(0, step.get("delay_ticks").getAsInt()) : 10;
            steps.add(new TelegraphStep(delayTicks, step));
            return steps;
        }
        if (!telegraphJson.isJsonArray()) {
            return steps;
        }

        int cumulativeDelay = 0;
        for (JsonElement element : telegraphJson.getAsJsonArray()) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject step = element.getAsJsonObject();
            cumulativeDelay += step.has("delay_ticks") ? Math.max(0, step.get("delay_ticks").getAsInt()) : 0;
            steps.add(new TelegraphStep(cumulativeDelay, step));
        }
        return steps;
    }

    static List<TelegraphStep> readDelayedActionSteps(JsonElement actionsJson) {
        List<TelegraphStep> steps = new ArrayList<>();
        if (!actionsJson.isJsonArray()) {
            return steps;
        }

        int cumulativeDelay = 0;
        for (JsonElement element : actionsJson.getAsJsonArray()) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject action = element.getAsJsonObject();
            if (isDelayOnlyAction(action)) {
                cumulativeDelay += actionDelayTicks(action);
                continue;
            }
            if (action.has("delay_ticks")) {
                cumulativeDelay += Math.max(0, action.get("delay_ticks").getAsInt());
            }

            JsonObject step = new JsonObject();
            JsonArray actions = new JsonArray();
            actions.add(action);
            step.add("actions", actions);
            steps.add(new TelegraphStep(cumulativeDelay, step));
        }
        return steps;
    }

    static boolean hasDelayedActionList(JsonObject json, String key) {
        if (!json.has(key) || !json.get(key).isJsonArray()) {
            return false;
        }
        for (JsonElement element : json.getAsJsonArray(key)) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject action = element.getAsJsonObject();
            if (action.has("delay_ticks") || isDelayOnlyAction(action)) {
                return true;
            }
        }
        return false;
    }

    static boolean isDelayOnlyAction(JsonObject action) {
        if (!action.has("type")) {
            return action.has("delay_ticks") || action.has("ticks");
        }
        return "delay".equals(action.get("type").getAsString());
    }

    static int actionDelayTicks(JsonObject action) {
        if (action.has("delay_ticks")) {
            return Math.max(0, action.get("delay_ticks").getAsInt());
        }
        if (action.has("ticks")) {
            return Math.max(0, action.get("ticks").getAsInt());
        }
        return 0;
    }

    static boolean actionIntervalReady(JsonObject action, int ageTicks) {
        int intervalTicks = actionIntervalTicks(action);
        return ageTicks <= 0 || ageTicks % intervalTicks == 0;
    }

    static int actionIntervalTicks(JsonObject action) {
        if (action.has("aura_interval_ticks")) {
            return Math.max(1, action.get("aura_interval_ticks").getAsInt());
        }
        if (action.has("interval_ticks")) {
            return Math.max(1, action.get("interval_ticks").getAsInt());
        }
        return 1;
    }

    static boolean hasActionInterval(JsonObject action) {
        return action.has("aura_interval_ticks") || action.has("interval_ticks");
    }

    record TelegraphStep(int delayTicks, JsonObject json) {
    }
}
