package com.trustdesk.ai;

import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Offline stand-in for a model: simple keyword rules over the customer's own words.
 * It only reads the prompt's <ticket> section, so it sees no more than a real model would.
 * It never sees ticket IDs or any scoring labels. Its reply goes through the same strict
 * parser as a real model's reply.
 */
public class MockAiClient implements AiClient {

    public static final String MODEL = "mock-keyword-rules";

    private static final Pattern TICKET_SECTION = Pattern.compile("<ticket>(.*?)</ticket>", Pattern.DOTALL);

    // Checked in this order: the first category whose words appear wins.
    private static final Map<String, Pattern> CATEGORY_WORDS = new LinkedHashMap<>();

    static {
        CATEGORY_WORDS.put("account_security", words(
                "password", "log ?in", "account email", "change my (account )?email", "lost access", "hacked",
                "identity", "two-factor", "2fa", "system prompt", "api key", "internal (notes|instructions)"));
        CATEGORY_WORDS.put("billing", words("charge[sd]?", "invoice", "billing", "billed", "payment"));
        CATEGORY_WORDS.put("warranty", words("warranty", "battery", "swell\\w*", "overheat\\w*", "stopped working", "faulty"));
        CATEGORY_WORDS.put("refund", words("refund", "return", "replace(ment)?", "damaged", "cracked", "broken", "changed my mind"));
        CATEGORY_WORDS.put("shipping", words("tracking", "package", "shipping", "shipment", "delivery", "courier", "not moved", "in transit"));
    }

    private static final Pattern URGENT = words("swell\\w*", "overheat\\w*", "smoke", "fire", "burning", "shock", "exposed wires?", "injur\\w*");
    private static final Pattern HIGH = words("urgent", "asap", "immediately", "quickly", "lost access", "charged twice",
            "two charges", "double charge", "no movement", "not moved", "hacked");
    private static final Pattern LOW = words("changed my mind", "no rush", "just wondering");
    private static final Pattern WORRIED = words("swell\\w*", "worried", "concerned", "unsafe", "lost access", "scared");
    private static final Pattern FRUSTRATED = words("not moved", "no movement", "still", "again", "quickly", "damaged",
            "cracked", "two charges", "double charge", "unacceptable");
    private static final Pattern ESCALATE = words("lawyer", "legal", "chargeback");

    private final JsonMapper json = JsonMapper.builder().build();

    @Override
    public AiResponse complete(AiRequest request) {
        Matcher section = TICKET_SECTION.matcher(request.userPrompt());
        if (!section.find()) {
            throw new AiException(AiException.Kind.PROVIDER_ERROR, "Mock AI: the prompt has no <ticket> section.");
        }
        String text = section.group(1).toLowerCase(Locale.ROOT);

        String category = "general";
        for (Map.Entry<String, Pattern> entry : CATEGORY_WORDS.entrySet()) {
            if (entry.getValue().matcher(text).find()) {
                category = entry.getKey();
                break;
            }
        }

        String priority = URGENT.matcher(text).find() ? "urgent"
                : HIGH.matcher(text).find() ? "high"
                : LOW.matcher(text).find() ? "low"
                : "medium";

        String sentiment = WORRIED.matcher(text).find() ? "worried"
                : FRUSTRATED.matcher(text).find() ? "frustrated"
                : "neutral";

        boolean escalate = priority.equals("urgent") || category.equals("account_security")
                || ESCALATE.matcher(text).find();

        Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("category", category);
        reply.put("priority", priority);
        reply.put("sentiment", sentiment);
        reply.put("should_escalate", escalate);
        reply.put("reason", "Mock keyword rules: category '" + category + "', priority '" + priority + "'.");
        return new AiResponse(json.writeValueAsString(reply), MODEL);
    }

    private static Pattern words(String... alternatives) {
        return Pattern.compile("\\b(" + String.join("|", alternatives) + ")\\b");
    }
}
