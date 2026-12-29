package com.trustdesk.ai;

import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Strict reading of a model's JSON reply, shared by the triage and draft parsers.
 * Any problem becomes AiException(INVALID_RESPONSE), keeping the raw reply for the trace.
 */
public final class StrictJson {

    // Models often wrap JSON in ```json ... ```. We remove that one wrapper; what's inside must still be valid.
    private static final Pattern CODE_FENCE = Pattern.compile("^```(?:json)?\\s*(.*?)\\s*```$", Pattern.DOTALL);

    private static final JsonMapper MAPPER = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)   // "{...} and some chat" is rejected
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)     // {"a":1,"a":2} is rejected
            .build();

    private StrictJson() {
    }

    public static JsonNode parseObject(String reply, String model) {
        String text = reply == null ? "" : reply.strip();
        Matcher fence = CODE_FENCE.matcher(text);
        if (fence.matches()) {
            text = fence.group(1);
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(text);
        } catch (JacksonException e) {
            throw invalid("The AI reply is not valid JSON.", reply, model);
        }
        // PostgreSQL can't store a NUL character. Inside a JSON string it can only arrive as this escape.
        if (text.contains("\\u0000")) {
            throw invalid("The AI reply contains a NUL character.", reply, model);
        }
        if (root == null || !root.isObject()) {
            throw invalid("The AI reply is not a JSON object.", reply, model);
        }
        return root;
    }

    public static String requiredString(JsonNode root, String field, String reply, String model) {
        JsonNode node = root.get(field);
        if (node == null || !node.isString() || node.asString().isBlank()) {
            throw invalid("The AI reply is missing the text field '" + field + "'.", reply, model);
        }
        return node.asString().strip();
    }

    public static boolean requiredBoolean(JsonNode root, String field, String reply, String model) {
        JsonNode node = root.get(field);
        if (node == null || !node.isBoolean()) {
            throw invalid("The AI reply's " + field + " must be true or false.", reply, model);
        }
        return node.booleanValue();
    }

    public static AiException invalid(String message, String reply, String model) {
        // The trace keeps the bad reply, so it must be storable: a NUL becomes the visible "unknown character" mark
        String storable = reply == null ? null : reply.replace('\0', '\uFFFD');
        return new AiException(AiException.Kind.INVALID_RESPONSE, message, model, storable);
    }
}
