package com.trustdesk.action;

import tools.jackson.databind.JsonNode;

/**
 * An action the rules allowed, shown to a human with the draft. Nothing has been created:
 * a person must ask for it through POST /api/tool-actions, and a manager must approve it.
 * source is "ai" (the model suggested the tool) or "rules" (Java added it, e.g. escalate_to_human).
 */
public record RecommendedAction(String toolName, String reason, JsonNode payload, boolean requiresHumanApproval,
                                String source) {

    public static final String FROM_AI = "ai";
    public static final String FROM_RULES = "rules";
}
