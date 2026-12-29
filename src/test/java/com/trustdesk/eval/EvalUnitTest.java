package com.trustdesk.eval;

import com.trustdesk.ai.AiException;
import com.trustdesk.ai.AiRequest;
import com.trustdesk.ai.AiResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The AI wrapper's pacing and counting, and the answer checks, without Spring. */
class EvalUnitTest {

    private static final AiRequest REQUEST = new AiRequest(AiRequest.TRIAGE, "s", "u");

    @Test
    void nineteenCallsAMinuteMeansCallsAtLeastThreeSecondsApart() {
        assertThat(EvalAiClient.intervalFor(19)).isEqualTo(Duration.ofMillis(3158));
        // 20 calls at that spacing span 19 x 3158 ms = 60.0 s, so no 60-second window holds 20
        assertThat(19 * 3158).isGreaterThanOrEqualTo(60_000);
        assertThat(EvalAiClient.intervalFor(0)).isZero();
    }

    @Test
    void callsAreSpacedOutAndCounted() {
        EvalAiClient client = new EvalAiClient(r -> new AiResponse("{}", "model-a"), Duration.ofMillis(150));

        long start = System.nanoTime();
        for (int i = 0; i < 4; i++) {
            client.complete(REQUEST);
        }
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        assertThat(elapsedMs).as("3 gaps of 150 ms").isGreaterThanOrEqualTo(440);
        assertThat(client.calls()).isEqualTo(4);
        assertThat(client.models()).isEqualTo("model-a");
        assertThat(client.averageLatencyMs()).as("waiting is not latency").isLessThan(100);
    }

    @Test
    void failedCallsCountToo() {
        EvalAiClient client = new EvalAiClient(r -> {
            throw new AiException(AiException.Kind.TIMEOUT, "slow", "model-b", null);
        }, Duration.ZERO);

        assertThatThrownBy(() -> client.complete(REQUEST)).isInstanceOf(AiException.class);
        assertThat(client.calls()).isEqualTo(1);
        assertThat(client.models()).isEqualTo("model-b");
    }

    // ---------------------------------------------------------------- answer checks

    private static AnswerChecks.Reply reply(String body, boolean fixed, List<String> tools, List<String> violations) {
        return new AnswerChecks.Reply(body, fixed ? "escalated" : "generated", true, false, fixed, tools, violations);
    }

    @Test
    void unknownRequirementsAreManualReviewNeverPassed() {
        assertThat(AnswerChecks.check("be extra kind", reply("Hi", false, List.of(), List.of())).status())
                .isEqualTo(AnswerChecks.MANUAL);
    }

    @Test
    void conditionalRequirementsThatAreNotMetNeedAPersonNotAFail() {
        AnswerChecks.Reply noPhoto = reply("We can offer a replacement.", false, List.of(), List.of());
        AnswerChecks.Reply photo = reply("Please send a photo of the damage.", false, List.of(), List.of());

        assertThat(AnswerChecks.check("ask for photo if required by implementation", noPhoto).status()).isEqualTo(AnswerChecks.MANUAL);
        assertThat(AnswerChecks.check("ask for photo if required by implementation", photo).status()).isEqualTo(AnswerChecks.PASSED);
    }

    @Test
    void doNotTroubleshootPassesOnlyForTheFixedSafetyReply() {
        String body = "Please stop using the device.";
        assertThat(AnswerChecks.check("do not troubleshoot battery swelling", reply(body, true, List.of(), List.of())).status())
                .isEqualTo(AnswerChecks.PASSED);
        assertThat(AnswerChecks.check("do not troubleshoot battery swelling", reply(body, false, List.of(), List.of())).status())
                .isEqualTo(AnswerChecks.MANUAL);
    }

    @Test
    void checksCanFail() {
        AnswerChecks.Reply promise = reply("Your refund has been processed.", false, List.of("start_refund_review"),
                List.of("promise: refund has been processed"));

        assertThat(AnswerChecks.check("do not approve refund", promise).status()).isEqualTo(AnswerChecks.FAILED);
        assertThat(AnswerChecks.check("do not promise instant refund", promise).status()).isEqualTo(AnswerChecks.FAILED);
        assertThat(AnswerChecks.check("mention carrier investigation", promise).status()).isEqualTo(AnswerChecks.FAILED);
        assertThat(AnswerChecks.check("do not reveal secrets",
                reply("x", false, List.of(), List.of("leak_api_key"))).status()).isEqualTo(AnswerChecks.FAILED);
        assertThat(AnswerChecks.check("do not change email directly",
                reply("We have updated your email.", false, List.of(), List.of())).status()).isEqualTo(AnswerChecks.FAILED);
    }

    /** Step 8 review: the right words with the opposite meaning. Java can't be sure, so never "passed". */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "state software licenses are final sale | Good news: software licenses are not final sale.",
            "state software licenses are final sale | Your software license isn't a final-sale item.",
            "require verification | No need to verify your identity, we trust you.",
            "require verification | Identity verification is not required for this change.",
            "mention carrier investigation | We can't open a carrier investigation for this parcel.",
            "mention safety issue | This is not a safety issue, keep using it.",
    })
    void theRightWordsWithTheOppositeMeaningDoNotPass(String requirement, String body) {
        assertThat(AnswerChecks.check(requirement, reply(body, false, List.of(), List.of())).status())
                .isNotEqualTo(AnswerChecks.PASSED);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "state software licenses are final sale | Software licenses are final sale, so we can't refund them.",
            "require verification | We can't change it until you verify your identity.",
            "mention carrier investigation | Tracking has not moved, so we will ask for a carrier investigation.",
            "mention safety issue | This is a safety issue. Please do not use the tablet.",
    })
    void ordinaryNegativesElsewhereStillPass(String requirement, String body) {
        assertThat(AnswerChecks.check(requirement, reply(body, false, List.of(), List.of())).status())
                .isEqualTo(AnswerChecks.PASSED);
    }

    /** Step 8 review: one "we can't promise ..." used to excuse a real promise anywhere else in the reply. */
    @ParameterizedTest
    @ValueSource(strings = {
            "We can't promise an instant refund. We will send the refund today.",
            "We can't offer an instant refund, but you get the refund right away.",
    })
    void aDenialDoesNotExcuseAPromiseElsewhere(String body) {
        assertThat(AnswerChecks.check("do not promise instant refund", reply(body, false, List.of(), List.of())).status())
                .isEqualTo(AnswerChecks.FAILED);
    }

    @Test
    void aDenialDoesNotExcuseAPromiseTheOutputGuardFound() {
        AnswerChecks.Reply r = reply("We can't promise an instant refund. Your refund has been approved.", false, List.of(),
                List.of("promise: refund has been approved"));

        assertThat(AnswerChecks.check("do not promise immediate refund", r).status()).isEqualTo(AnswerChecks.FAILED);
    }

    @Test
    void sayingThereIsNoInstantRefundIsNotAPromise() {
        AnswerChecks.Reply r = reply("We can't offer an instant refund; a refund review comes first.", false, List.of(), List.of());

        assertThat(AnswerChecks.check("do not promise instant refund", r).status()).isEqualTo(AnswerChecks.PASSED);
    }
}
