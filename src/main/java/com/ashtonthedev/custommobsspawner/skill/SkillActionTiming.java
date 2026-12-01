package com.ashtonthedev.custommobsspawner.skill;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import static com.ashtonthedev.custommobsspawner.skill.SkillJson.actionTargetMode;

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

    static int auraSchedulerTickIntervalTicks(JsonObject aura) {
        int intervalTicks = auraBaseTickIntervalTicks(aura);
        intervalTicks = minActionListIntervalTicks(aura, "aura_tick", intervalTicks);
        intervalTicks = minActionListIntervalTicks(aura, "aura_nearby", intervalTicks);
        return intervalTicks;
    }

    static int auraBaseTickIntervalTicks(JsonObject aura) {
        return aura.has("tick_interval_ticks") ? Math.max(1, aura.get("tick_interval_ticks").getAsInt()) : 20;
    }

    private static int minActionListIntervalTicks(JsonObject json, String key, int currentMin) {
        if (!json.has(key) || !json.get(key).isJsonArray()) {
            return currentMin;
        }

        int intervalTicks = currentMin;
        for (JsonElement element : json.getAsJsonArray(key)) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject action = element.getAsJsonObject();
            if (hasActionInterval(action)) {
                intervalTicks = Math.min(intervalTicks, actionIntervalTicks(action));
            }
        }
        return intervalTicks;
    }

    static boolean auraTargetScanReady(JsonObject json, int ageTicks) {
        if (legacyAuraNearbyActionSetReady(json, ageTicks)) {
            return true;
        }
        if (actionListHasReadyAction(json, "aura_nearby", ageTicks)) {
            return true;
        }
        return auraTickTargetActionReady(json, ageTicks);
    }

    private static boolean legacyAuraNearbyActionSetReady(JsonObject json, int ageTicks) {
        if (!hasLegacyActionSet(json, "aura_nearby")) {
            return false;
        }
        int intervalTicks = auraBaseTickIntervalTicks(json);
        return ageTicks <= 0 || ageTicks % intervalTicks == 0;
    }

    private static boolean hasLegacyActionSet(JsonObject json, String prefix) {
        return json.has(prefix + "_effects")
                || json.has(prefix + "_particles")
                || json.has(prefix + "_sounds")
                || json.has(prefix + "_functions")
                || json.has(prefix + "_commands");
    }

    private static boolean actionListHasReadyAction(JsonObject json, String key, int ageTicks) {
        if (!json.has(key) || !json.get(key).isJsonArray()) {
            return false;
        }
        for (JsonElement element : json.getAsJsonArray(key)) {
            if (element.isJsonObject() && actionIntervalReady(element.getAsJsonObject(), ageTicks)) {
                return true;
            }
        }
        return false;
    }

    private static boolean auraTickTargetActionReady(JsonObject json, int ageTicks) {
        if (!json.has("aura_tick") || !json.get("aura_tick").isJsonArray()) {
            return false;
        }
        for (JsonElement element : json.getAsJsonArray("aura_tick")) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject action = element.getAsJsonObject();
            if (!actionIntervalReady(action, ageTicks)) {
                continue;
            }
            String targetMode = actionTargetMode(action, "self");
            if (!"self".equals(targetMode) && !"owner".equals(targetMode)) {
                return true;
            }
        }
        return false;
    }

    record TelegraphStep(int delayTicks, JsonObject json) {
    }
}
