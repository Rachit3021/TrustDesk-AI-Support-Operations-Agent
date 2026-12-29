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

    private static final Pattern SUBJECT = Pattern.compile("^Subject: (.*)$", Pattern.MULTILINE);

    @Override
    public AiResponse complete(AiRequest request) {
        Matcher section = TICKET_SECTION.matcher(request.userPrompt());
        if (!section.find()) {
            throw new AiException(AiException.Kind.PROVIDER_ERROR, "Mock AI: the prompt has no <ticket> section.");
        }
        return AiRequest.DRAFT.equals(request.task())
                ? draft(request.userPrompt(), section.group(1))
                : triage(section.group(1).toLowerCase(Locale.ROOT));
    }

    // Draft prompt sections the mock reads, like a model would: the triage category, the facts and the documents
    private static final Pattern TRIAGE_CATEGORY = Pattern.compile("(?m)^Category: (\\w+)$");
    private static final Pattern FACTS_SECTION = Pattern.compile("<facts>(.*?)</facts>", Pattern.DOTALL);
    private static final Pattern DOCUMENT = Pattern.compile("<document id=\"([^\"]+)\">(.*?)</document>", Pattern.DOTALL);
    private static final Pattern RETURN_WINDOW = Pattern.compile(
            "Return window ends: (\\S+) \\(the ticket was created (inside|after)");
    private static final Pattern NOT_PHYSICAL = Pattern.compile("product category (software|digital|download|gift_card)");

    // Which words make a document the best one to cite for each category (most matches wins)
    private static final Map<String, Pattern> DOCUMENT_WORDS = Map.of(
            "refund", words("refund\\w*", "return\\w*"),
            "shipping", words("tracking", "carrier", "delivery", "shipping"),
            "billing", words("charges?", "payment", "billing"),
            "warranty", words("warranty", "battery", "safety"),
            "account_security", words("identity", "verification", "account"),
            "general", words("coupons?", "goodwill"));

    /**
     * Draft: a reply that fits the triage category and the facts (return window, final sale, delivery),
     * cites the given document that best matches the category, promises nothing, and names at most one tool.
     * supported is false when no documents were given.
     */
    private AiResponse draft(String userPrompt, String ticketSection) {
        Map<String, String> documents = new LinkedHashMap<>();
        Matcher doc = DOCUMENT.matcher(userPrompt);
        while (doc.find()) {
            documents.put(doc.group(1), doc.group(2).toLowerCase(Locale.ROOT));
        }
        Map<String, Object> reply = new LinkedHashMap<>();
        if (documents.isEmpty()) {
            reply.put("body", "We need to check this with a specialist.");
            reply.put("citations", java.util.List.of());
            reply.put("supported", false);
            reply.put("recommended_tool", null);
            return new AiResponse(json.writeValueAsString(reply), MODEL);
        }

        Matcher categoryMatch = TRIAGE_CATEGORY.matcher(userPrompt);
        String category = categoryMatch.find() ? categoryMatch.group(1) : "general";
        Matcher factsMatch = FACTS_SECTION.matcher(userPrompt);
        String facts = factsMatch.find() ? factsMatch.group(1) : "";
        String customerWords = ticketSection.toLowerCase(Locale.ROOT);
        String cite = bestDocument(category, documents);

        boolean finalSale = facts.contains("final sale: yes");
        boolean notPhysical = NOT_PHYSICAL.matcher(facts).find();
        boolean delivered = facts.contains("Delivered: ") && !facts.contains("Delivered: not yet");
        boolean gold = facts.contains("Customer tier: gold");
        Matcher window = RETURN_WINDOW.matcher(facts);
        String windowEnd = window.find() ? window.group(1) : null;
        boolean insideWindow = windowEnd != null && window.group(2).equals("inside");

        String body;
        String tool = null;
        switch (category) {
            case "refund" -> {
                if (notPhysical || finalSale) {
                    body = "Under our refund policy (" + cite + "), software licences and items marked final sale are "
                            + "not eligible for a refund after purchase, unless the law requires it or a support manager "
                            + "approves an exception. A member of our team will read your message and confirm your options.";
                } else if (!delivered) {
                    body = "The return window starts once your order is delivered (" + cite + "). A member of our team "
                            + "will check the order and confirm the next step.";
                } else if (insideWindow) {
                    body = "Your report falls inside the return window, which ends on " + windowEnd + ", so a "
                            + "replacement or a refund review can be considered under our policy (" + cite + "). "
                            + "Please reply with a photo or a short description of the damage. A team member will "
                            + "review it and confirm the next step.";
                    tool = customerWords.contains("replace") ? "create_replacement_order" : "start_refund_review";
                } else {
                    body = "The return window for this order ended on " + (windowEnd == null ? "its last day" : windowEnd)
                            + ", so a standard return is not possible (" + cite + ")."
                            + (gold ? " As a gold customer you may be considered for a goodwill exception, which a team "
                            + "member would need to approve." : "")
                            + " A member of our team will confirm your options.";
                }
            }
            case "shipping" -> {
                if (!delivered) {
                    body = "When tracking has not moved for several business days, our next step is to ask the carrier "
                            + "to investigate (" + cite + "). A team member will confirm once the investigation is open "
                            + "and keep you updated.";
                    tool = "open_carrier_investigation";
                } else {
                    body = "Our records show this order as delivered. A team member will check the delivery details "
                            + "with the carrier and get back to you (" + cite + ").";
                }
            }
            case "billing" -> {
                body = "We will check whether there is one order or two behind these charges. If there is only one "
                        + "order, we start a refund review for the extra charge (" + cite + "), and payment operations "
                        + "confirm the outcome. If we need more details, we will only ask for the payment date, the "
                        + "amount and the last four digits of the card.";
                tool = "start_refund_review";
            }
            case "warranty" -> {
                body = "Manufacturing defects are covered for 12 months from delivery"
                        + (gold ? ", with a 6-month extension for gold customers on eligible hardware" : "")
                        + " (" + cite + "). Please share your proof of purchase, the serial number and a few photos. "
                        + "A team member will review them and confirm the next step.";
                tool = "create_replacement_order";
            }
            case "account_security" -> {
                body = "For your security, account changes need identity verification first (" + cite + "). "
                        + "A specialist will contact you to verify your identity.";
                tool = "escalate_to_human";
            }
            default -> {
                Matcher subject = SUBJECT.matcher(ticketSection);
                String topic = subject.find() ? subject.group(1).strip() : "your request";
                body = "Thank you for contacting us about \"" + topic + "\". We have looked at your request against our "
                        + "policy (" + cite + "). A member of our support team will check the details and confirm the "
                        + "next step with you shortly.";
            }
        }
        reply.put("body", "Hi,\n\nThank you for contacting us. " + body + "\n\nBest regards,\nTrustDesk Support");
        reply.put("citations", java.util.List.of(cite));
        reply.put("supported", true);
        reply.put("recommended_tool", tool);
        return new AiResponse(json.writeValueAsString(reply), MODEL);
    }

    /** The given document with the most words for this category; ties keep the search ranking. */
    private static String bestDocument(String category, Map<String, String> documents) {
        Pattern wanted = DOCUMENT_WORDS.getOrDefault(category, DOCUMENT_WORDS.get("general"));
        String best = documents.keySet().iterator().next();
        long bestCount = -1;
        for (Map.Entry<String, String> d : documents.entrySet()) {
            long count = wanted.matcher(d.getValue()).results().count();
            if (count > bestCount) {
                best = d.getKey();
                bestCount = count;
            }
        }
        return best;
    }

    private AiResponse triage(String text) {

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
