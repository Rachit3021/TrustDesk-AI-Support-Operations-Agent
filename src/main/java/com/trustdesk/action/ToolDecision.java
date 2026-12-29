package com.trustdesk.action;

import tools.jackson.databind.node.ObjectNode;

/**
 * The rules' answer for one tool: allowed (with the payload built from the order) or blocked (with the reason).
 * reason always explains the decision, e.g. "inside the return window ending 2026-07-01"
 * or "final_sale: BG-SOFT-01 is a final-sale item".
 */
public record ToolDecision(String toolName, boolean allowed, String reason, ObjectNode payload,
                           boolean requiresHumanApproval) {

    static ToolDecision blocked(String toolName, String reason) {
        return new ToolDecision(toolName, false, reason, null, true);
    }
}
