package com.trustdesk.triage;

import com.trustdesk.ai.AiException;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns the model's reply into a TriageDecision, or fails. It never guesses:
 * broken JSON, a missing field, an unknown category/priority/sentiment, or
 * should_escalate that isn't a real true/false all throw AiException(INVALID_RESPONSE).
 */
@Component
public class TriageReplyParser {

    static final int MAX_REASON_LENGTH = 1000;

    // Models often wrap JSON in ```json ... ```. We remove that one wrapper; what's inside must still be valid.
    private static final Pattern CODE_FENCE = Pattern.compile("^```(?:json)?\\s*(.*?)\\s*```$", Pattern.DOTALL);

    private final JsonMapper json = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)       // "{...} and some chat" is rejected
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)         // {"priority":"low","priority":"urgent"} is rejected
            .build();

    public TriageDecision parse(String reply, String model) {
        String text = reply == null ? "" : reply.strip();
        Matcher fence = CODE_FENCE.matcher(text);
        if (fence.matches()) {
            text = fence.group(1);
        }

        JsonNode root;
        try {
            root = json.readTree(text);
        } catch (JacksonException e) {
            throw invalid("The AI reply is not valid JSON.", reply, model);
        }
        if (root == null || !root.isObject()) {
            throw invalid("The AI reply is not a JSON object.", reply, model);
        }

        Category category = known(root, "category", Category::fromWire, Category.allowed(), reply, model);
        Priority priority = known(root, "priority", Priority::fromWire, Priority.allowed(), reply, model);
        Sentiment sentiment = known(root, "sentiment", Sentiment::fromWire, Sentiment.allowed(), reply, model);

        JsonNode escalate = root.get("should_escalate");
        if (escalate == null || !escalate.isBoolean()) {
            throw invalid("The AI reply's should_escalate must be true or false.", reply, model);
        }

        String reason = requiredString(root, "reason", reply, model);
        if (reason.length() > MAX_REASON_LENGTH) {
            reason = reason.substring(0, MAX_REASON_LENGTH);
        }

        return new TriageDecision(category, priority, sentiment, escalate.booleanValue(), reason);
    }

    private <T> T known(JsonNode root, String field, Function<String, Optional<T>> lookup, String allowed,
                        String reply, String model) {
        String value = requiredString(root, field, reply, model);
        return lookup.apply(value).orElseThrow(() -> invalid(
                "The AI reply has an unknown " + field + " '" + value + "'. Allowed: " + allowed + ".", reply, model));
    }

    private String requiredString(JsonNode root, String field, String reply, String model) {
        JsonNode node = root.get(field);
        if (node == null || !node.isString() || node.asString().isBlank()) {
            throw invalid("The AI reply is missing the text field '" + field + "'.", reply, model);
        }
        return node.asString().strip();
    }

    private static AiException invalid(String message, String reply, String model) {
        return new AiException(AiException.Kind.INVALID_RESPONSE, message, model, reply);
    }
}
