package com.trustdesk.action;

import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.UUID;

/**
 * Pretends to run an approved action. Nothing leaves this server: there is no order system or payment system
 * behind it. Each result has "simulated": true and a made-up reference.
 * A refund review is only a review: its result says money_moved = false and never claims a refund was made.
 */
@Component
public class SimulatedExecutor {

    private final JsonMapper json;

    public SimulatedExecutor(JsonMapper json) {
        this.json = json;
    }

    public ObjectNode run(ToolAction action) {
        ObjectNode result = json.createObjectNode().put("simulated", true);
        String ref = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        switch (action.toolName()) {
            case ToolPolicy.CREATE_REPLACEMENT_ORDER -> result
                    .put("replacement_order_id", "SIM-RPL-" + ref)
                    .put("sku", action.payload().path("sku").asString())
                    .put("message", "Simulated: a replacement order was created. Nothing was shipped.");
            case ToolPolicy.START_REFUND_REVIEW -> result
                    .put("refund_review_id", "SIM-RFR-" + ref)
                    .put("money_moved", false)
                    .put("message", "Simulated: a refund review was opened for payment operations. "
                            + "It is a review only; payment operations decide the outcome.");
            default -> throw new IllegalArgumentException("No simulation for " + action.toolName());
        }
        return result;
    }
}
