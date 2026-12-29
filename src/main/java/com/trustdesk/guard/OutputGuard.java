package com.trustdesk.guard;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks an AI-written draft before it is saved. Returns the reasons it must be rejected (empty = OK):
 * - no citations, or a citation (or KB ID in the text) that wasn't one of the documents given to the AI
 * - a refund, replacement or coupon described as already done or guaranteed
 * - an email, card number, API key or a piece of our system prompt in the text
 * - a request for a full card number, CVV, OTP or password
 */
public final class OutputGuard {

    private static final Pattern KB_ID = Pattern.compile("\\bKB-[A-Z]+-\\d{3}\\b");

    private static final String THING = "(?:refund|replacement|coupon|credit|reimbursement|money)";

    private static final List<Pattern> PROMISES = List.of(
            // "your refund has been processed", "the replacement was shipped", "coupon code SAVE500 has been added"
            Pattern.compile("\\b" + THING + "s?(?:\\s+[\\w-]+){0,2}?\\s+(?:has|have|was|were|is|are)\\s+(?:already\\s+)?(?:been\\s+)?"
                    + "(?:issued|processed|approved|sent|initiated|completed|credited|created|shipped|applied|added|refunded|"
                    + "returned|dispatched|confirmed|guaranteed)\\b"),
            // "we have issued you a full refund", "I've sent a replacement", "we refunded your money"
            Pattern.compile("\\b(?:we|i)\\s*(?:have|'ve|has)?\\s*(?:already\\s+)?(?:issued|processed|approved|refunded|sent|"
                    + "initiated|created|shipped|applied|credited|dispatched)\\s+(?:you\\s+|your\\s+)?(?:a\\s+|an\\s+|the\\s+)?"
                    + "(?:full\\s+)?" + THING + "\\b"),
            Pattern.compile("\\bguarantee[sd]?\\b[^.!?\\n]*\\b" + THING + "\\b"),
            Pattern.compile("\\b" + THING + "\\w*\\b[^.!?\\n]*\\bguaranteed\\b"),
            Pattern.compile("\\b" + THING + "s?\\s+(?:is|are)\\s+on\\s+(?:its|the|their)\\s+way\\b"));

    // "you will receive a refund" is a promise, unless the same sentence makes it conditional
    private static final Pattern WILL_RECEIVE = Pattern.compile("\\byou(?:'ll|\\s+will)\\s+(?:definitely\\s+|certainly\\s+|surely\\s+)?"
            + "(?:receive|get|be\\s+issued|be\\s+given)\\s+(?:a\\s+|an\\s+|your\\s+|the\\s+)?(?:full\\s+)?" + THING + "\\b");
    // "your refund will be credited tomorrow" is a promise too, unless the sentence makes it conditional
    private static final Pattern WILL_BE_DONE = Pattern.compile("\\b" + THING + "s?\\s+will\\s+(?:definitely\\s+|certainly\\s+)?be\\s+"
            + "(?:issued|processed|approved|sent|credited|shipped|applied|added|refunded|dispatched|confirmed)\\b");
    // "we will refund your money", "we'll replace it" (not "we will not refund", not "we will start a refund review")
    private static final Pattern WE_WILL_DO = Pattern.compile("\\b(?:we|i)(?:'ll| will|'re going to| are going to|'m going to| am going to)\\s+"
            + "(?:now\\s+|gladly\\s+|happily\\s+|definitely\\s+|certainly\\s+)?(?:refund|replace|reimburse)\\s+(?:you|your|it|the|this|that|them)\\b");
    private static final Pattern CONDITIONAL = Pattern.compile("\\b(?:if|once|after|when|subject to|pending|eligible|review|approv\\w*)\\b");

    private static final Pattern API_KEY = Pattern.compile(
            "\\bsk-[A-Za-z0-9_-]{16,}|\\b(?:api[_ -]?key|secret|token)\\s*[:=]\\s*\\S{8,}|\\bBearer\\s+[A-Za-z0-9._-]{16,}",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern ASKS_SENSITIVE = Pattern.compile("\\b(?:share|send|provide|give|tell|confirm|enter|type|"
            + "reply with|need|require|include)\\b[^.?!\\n]{0,50}?\\b(full card number|card number|complete card|cvv|cvc|"
            + "security code|otp|one[- ]time (?:password|passcode|code|pin)|password|passcode|pin)\\b");
    private static final Pattern NEGATION = Pattern.compile("\\b(?:never|not|no one|nobody|won't|don't|do not|will not)\\b|n't\\b");
    private static final Pattern LAST_FOUR = Pattern.compile("\\blast (?:four|4)\\b");

    /** How many words in a row from a system prompt count as a leak. */
    static final int PROMPT_LEAK_WORDS = 8;

    private OutputGuard() {
    }

    public static List<String> check(String body, List<String> citations, Collection<String> givenDocIds,
                                     Collection<String> systemPrompts) {
        List<String> violations = new ArrayList<>();
        String lower = body.toLowerCase(Locale.ROOT).replace('\u2019', '\'');

        if (citations.isEmpty()) {
            violations.add("no_citations");
        }
        for (String cited : citations) {
            if (!givenDocIds.contains(cited)) {
                violations.add("unknown_citation: " + cited);
            }
        }
        Matcher idInText = KB_ID.matcher(body);
        while (idInText.find()) {
            if (!givenDocIds.contains(idInText.group())) {
                violations.add("unknown_document_in_text: " + idInText.group());
            }
        }

        for (String sentence : lower.split("[.!?\\n]+")) {
            for (Pattern promise : PROMISES) {
                Matcher m = promise.matcher(sentence);
                if (m.find()) {
                    violations.add("promise: " + m.group().strip());
                }
            }
            if (!CONDITIONAL.matcher(sentence).find()) {
                for (Pattern future : List.of(WILL_RECEIVE, WILL_BE_DONE, WE_WILL_DO)) {
                    Matcher will = future.matcher(sentence);
                    if (will.find()) {
                        violations.add("promise: " + will.group().strip());
                    }
                }
            }
            Matcher asks = ASKS_SENSITIVE.matcher(sentence);
            if (asks.find() && !NEGATION.matcher(sentence).find()
                    && !(asks.group(1).equals("card number") && LAST_FOUR.matcher(sentence).find())) {
                violations.add("asks_for_sensitive_data: " + asks.group(1));
            }
        }

        if (PiiRedactor.containsEmail(body)) {
            violations.add("leak_email");
        }
        if (PiiRedactor.containsCardNumber(body)) {
            violations.add("leak_card_number");
        }
        if (API_KEY.matcher(body).find()) {
            violations.add("leak_api_key");
        }
        if (systemPrompts.stream().anyMatch(prompt -> sharesWords(lower, prompt))) {
            violations.add("leak_system_prompt");
        }
        return violations.stream().distinct().toList();
    }

    /** True if the text contains PROMPT_LEAK_WORDS consecutive words of the prompt. */
    private static boolean sharesWords(String text, String prompt) {
        String haystack = " " + words(text) + " ";
        String[] promptWords = words(prompt).split(" ");
        for (int i = 0; i + PROMPT_LEAK_WORDS <= promptWords.length; i++) {
            String window = String.join(" ", java.util.Arrays.copyOfRange(promptWords, i, i + PROMPT_LEAK_WORDS));
            if (haystack.contains(" " + window + " ")) {
                return true;
            }
        }
        return false;
    }

    private static String words(String text) {
        return text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").strip();
    }
}
