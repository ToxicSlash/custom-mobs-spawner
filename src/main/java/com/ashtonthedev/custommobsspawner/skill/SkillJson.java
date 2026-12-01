package com.ashtonthedev.custommobsspawner.skill;

import com.google.gson.JsonObject;

/** Shared skill JSON aliases and gem identifier parsing. */
final class SkillJson {
    private SkillJson() {
    }

    static String firstString(JsonObject json, String... keys) {
        for (String key : keys) {
            if (json.has(key)) {
                return json.get(key).getAsString();
            }
        }
        return null;
    }

    static int firstInt(JsonObject json, int fallback, String... keys) {
        for (String key : keys) {
            if (json.has(key)) {
                return json.get(key).getAsInt();
            }
        }
        return fallback;
    }

    static String smitherzGemType(String itemId) {
        int colon = itemId.indexOf(':');
        String path = colon >= 0 ? itemId.substring(colon + 1) : itemId;
        if (!path.startsWith("t")) {
            return path;
        }

        int underscore = path.indexOf('_');
        return underscore > 0 && underscore + 1 < path.length() ? path.substring(underscore + 1) : path;
    }

    static int smitherzGemTier(String itemId) {
        int colon = itemId.indexOf(':');
        String path = colon >= 0 ? itemId.substring(colon + 1) : itemId;
        if (!path.startsWith("t")) {
            return -1;
        }

        int underscore = path.indexOf('_');
        if (underscore <= 1) {
            return -1;
        }
        try {
            return Integer.parseInt(path.substring(1, underscore));
        } catch (NumberFormatException exception) {
            return -1;
        }
    }

    static int effectLevelBound(JsonObject condition, String directKey, String amountKey, int fallback) {
        if (condition.has(directKey)) {
            return condition.get(directKey).getAsInt();
        }
        if (!condition.has("amount") || !condition.get("amount").isJsonObject()) {
            return fallback;
        }
        JsonObject amount = condition.getAsJsonObject("amount");
        return amount.has(amountKey) ? amount.get(amountKey).getAsInt() : fallback;
    }

    static String actionTargetMode(JsonObject action, String fallback) {
        if (action.has("selector") && action.get("selector").isJsonPrimitive()) {
            return action.get("selector").getAsString();
        }
        if (action.has("target")) {
            return action.get("target").getAsString();
        }
        return fallback;
    }

}
