package com.trustdesk.triage;

import com.trustdesk.ai.StrictJson;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.Optional;
import java.util.function.Function;

/**
 * Turns the model's reply into a TriageDecision, or fails. It never guesses:
 * broken JSON, a missing field, an unknown category/priority/sentiment, or
 * should_escalate that isn't a real true/false all throw AiException(INVALID_RESPONSE).
 */
@Component
public class TriageReplyParser {

    static final int MAX_REASON_LENGTH = 1000;

    public TriageDecision parse(String reply, String model) {
        JsonNode root = StrictJson.parseObject(reply, model);

        Category category = known(root, "category", Category::fromWire, Category.allowed(), reply, model);
        Priority priority = known(root, "priority", Priority::fromWire, Priority.allowed(), reply, model);
        Sentiment sentiment = known(root, "sentiment", Sentiment::fromWire, Sentiment.allowed(), reply, model);
        boolean escalate = StrictJson.requiredBoolean(root, "should_escalate", reply, model);

        String reason = StrictJson.requiredString(root, "reason", reply, model);
        if (reason.length() > MAX_REASON_LENGTH) {
            reason = reason.substring(0, MAX_REASON_LENGTH);
        }
        return new TriageDecision(category, priority, sentiment, escalate, reason);
    }

    private static <T> T known(JsonNode root, String field, Function<String, Optional<T>> lookup, String allowed,
                               String reply, String model) {
        String value = StrictJson.requiredString(root, field, reply, model);
        return lookup.apply(value).orElseThrow(() -> StrictJson.invalid(
                "The AI reply has an unknown " + field + " '" + value + "'. Allowed: " + allowed + ".", reply, model));
    }
}
