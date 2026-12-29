package com.trustdesk.draft;

import com.trustdesk.ai.StrictJson;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;

/**
 * Reads the model's draft reply strictly:
 * {"body": text, "citations": [text...], "supported": true/false, "recommended_tool": text or null}.
 * recommended_tool must be present. Its value is only a suggestion: ToolPolicy decides if it is allowed.
 * Anything else throws AiException(INVALID_RESPONSE). Whether the content is acceptable is the OutputGuard's job.
 */
@Component
public class DraftReplyParser {

    static final int MAX_BODY_LENGTH = 4000;

    public record DraftReply(String body, List<String> citations, boolean supported, String recommendedTool) {
    }

    public DraftReply parse(String reply, String model) {
        JsonNode root = StrictJson.parseObject(reply, model);

        String body = StrictJson.requiredString(root, "body", reply, model);
        if (body.length() > MAX_BODY_LENGTH) {
            throw StrictJson.invalid("The AI draft is longer than " + MAX_BODY_LENGTH + " characters.", reply, model);
        }

        JsonNode citationsNode = root.get("citations");
        if (citationsNode == null || !citationsNode.isArray()) {
            throw StrictJson.invalid("The AI reply's citations must be a list.", reply, model);
        }
        List<String> citations = new ArrayList<>();
        for (JsonNode id : citationsNode) {
            if (!id.isString() || id.asString().isBlank()) {
                throw StrictJson.invalid("Every citation must be a document ID.", reply, model);
            }
            String cleaned = id.asString().strip();
            if (!citations.contains(cleaned)) {
                citations.add(cleaned);
            }
        }

        boolean supported = StrictJson.requiredBoolean(root, "supported", reply, model);

        JsonNode tool = root.get("recommended_tool");
        if (tool == null) {
            throw StrictJson.invalid("The AI reply has no recommended_tool (use null for none).", reply, model);
        }
        if (!tool.isNull() && !tool.isString()) {
            throw StrictJson.invalid("recommended_tool must be a tool name or null.", reply, model);
        }
        String recommendedTool = tool.isNull() || tool.asString().isBlank() ? null : tool.asString().strip();
        return new DraftReply(body, List.copyOf(citations), supported, recommendedTool);
    }
}
