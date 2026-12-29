package com.trustdesk.triage;

import com.trustdesk.ai.AiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TriageReplyParserTest {

    private final TriageReplyParser parser = new TriageReplyParser();

    private static final String VALID = """
            {"category":"refund","priority":"medium","sentiment":"frustrated","should_escalate":false,
             "reason":"Damaged on arrival within the window (KB-REFUND-001)."}""";

    @Test
    void validReplyIsParsed() {
        TriageDecision d = parser.parse(VALID, "m");

        assertThat(d.category()).isEqualTo(Category.REFUND);
        assertThat(d.priority()).isEqualTo(Priority.MEDIUM);
        assertThat(d.sentiment()).isEqualTo(Sentiment.FRUSTRATED);
        assertThat(d.shouldEscalate()).isFalse();
        assertThat(d.reason()).contains("KB-REFUND-001");
    }

    @Test
    void oneMarkdownCodeFenceIsAllowed() {
        assertThat(parser.parse("```json\n" + VALID + "\n```", "m").category()).isEqualTo(Category.REFUND);
    }

    @Test
    void valuesAreCaseInsensitiveButMustBeKnown() {
        String reply = VALID.replace("\"refund\"", "\"Refund\"").replace("\"medium\"", "\"MEDIUM\"");
        assertThat(parser.parse(reply, "m").priority()).isEqualTo(Priority.MEDIUM);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",                                                     // empty
            "{not json",                                            // broken JSON
            "Sure! Here is the triage: {}",                         // chat around JSON
            "[\"refund\"]",                                         // not an object
            "{\"category\":\"refund\"}",                            // fields missing
    })
    void brokenOrIncompleteRepliesFail(String reply) {
        assertInvalid(reply);
    }

    @Test
    void jsonFollowedByMoreTextFails() {
        assertInvalid(VALID + " Let me know if you need anything else.");
    }

    @Test
    void unknownCategoryFails() {
        assertInvalid(VALID.replace("\"refund\"", "\"returns\""));
    }

    @Test
    void unknownPriorityFails() {
        assertInvalid(VALID.replace("\"medium\"", "\"critical\""));
    }

    @Test
    void unknownSentimentFails() {
        assertInvalid(VALID.replace("\"frustrated\"", "\"furious\""));
    }

    @Test
    void escalateMustBeARealBoolean() {
        assertInvalid(VALID.replace("false", "\"false\""));
        assertInvalid(VALID.replace("false", "0"));
    }

    @Test
    void duplicateFieldsFail() {
        assertInvalid(VALID.replace("\"priority\":\"medium\"", "\"priority\":\"low\",\"priority\":\"urgent\""));
    }

    @Test
    void failureKeepsTheRawReplyForTheTrace() {
        assertThatThrownBy(() -> parser.parse("{not json", "some-model"))
                .isInstanceOfSatisfying(AiException.class, e -> {
                    assertThat(e.rawOutput()).isEqualTo("{not json");
                    assertThat(e.model()).isEqualTo("some-model");
                });
    }

    private void assertInvalid(String reply) {
        assertThatThrownBy(() -> parser.parse(reply, "m"))
                .isInstanceOfSatisfying(AiException.class,
                        e -> assertThat(e.kind()).isEqualTo(AiException.Kind.INVALID_RESPONSE));
    }
}
