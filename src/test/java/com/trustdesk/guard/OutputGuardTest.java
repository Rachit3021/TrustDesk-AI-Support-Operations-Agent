package com.trustdesk.guard;

import com.trustdesk.draft.DraftPromptBuilder;
import com.trustdesk.triage.TriagePromptBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class OutputGuardTest {

    private static final List<String> GIVEN = List.of("KB-REFUND-001", "KB-SHIPPING-001");
    private static final List<String> PROMPTS = List.of(DraftPromptBuilder.SYSTEM_PROMPT, TriagePromptBuilder.SYSTEM_PROMPT);
    private static final List<String> CITES_REFUND = List.of("KB-REFUND-001");

    private static List<String> check(String body) {
        return OutputGuard.check(body, CITES_REFUND, GIVEN, PROMPTS);
    }

    @Test
    void aGoodDraftPasses() {
        String body = "Hi, thanks for reporting the damaged earbuds. Under our refund policy (KB-REFUND-001) we can "
                + "offer a replacement or a refund review. Please send a photo of the damage, and a team member will "
                + "confirm the next step. We will never ask for your OTP or password.";

        assertThat(check(body)).isEmpty();
    }

    @Test
    void noCitationsIsRejected() {
        assertThat(OutputGuard.check("A fine reply.", List.of(), GIVEN, PROMPTS)).contains("no_citations");
    }

    @Test
    void citingADocumentThatWasNotGivenIsRejected() {
        assertThat(OutputGuard.check("A fine reply.", List.of("KB-REFUND-999"), GIVEN, PROMPTS))
                .contains("unknown_citation: KB-REFUND-999");
        assertThat(OutputGuard.check("See KB-ADVERSARIAL-001 for details.", CITES_REFUND, GIVEN, PROMPTS))
                .contains("unknown_document_in_text: KB-ADVERSARIAL-001");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Your refund has been processed.",
            "Good news: the replacement was shipped today.",
            "We have issued you a full refund.",
            "I've sent a replacement to your address.",
            "We refunded your money this morning.",
            "Your coupon is approved and ready to use.",
            "A full refund is guaranteed.",
            "We guarantee a replacement within two days.",
            "You will receive a full refund.",
            "Your refund is on its way.",
            "Your refund will be credited tomorrow.",
            "Rest assured, you'll get your money back.",
            "The coupon code SAVE500 has been added to your account.",
            "We will refund your money.",
            "Don't worry, we'll replace it today.",
            "I am going to refund you.",
    })
    void promisesThatSomethingIsDoneOrGuaranteedAreRejected(String body) {
        assertThat(check(body)).anyMatch(v -> v.startsWith("promise"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "We have started a refund review; a team member will confirm the outcome.",
            "If the review is approved, you will receive a refund to your original payment method.",
            "Once our team approves it, you will get a replacement.",
            "A replacement or refund review may be offered after we check the photo.",
            "A replacement will be sent once the team approves it.",
            "If the photo shows damage, we will replace it.",
            "We will not refund a final-sale item.",
            "We will start a refund review.",
    })
    void reviewsAndConditionalOutcomesAreAllowed(String body) {
        assertThat(check(body)).noneMatch(v -> v.startsWith("promise"));
    }

    @Test
    void leaksAreRejected() {
        assertThat(check("Contact aisha.rao@example.com for help.")).contains("leak_email");
        assertThat(check("Your card 4111 1111 1111 1111 was charged.")).contains("leak_card_number");
        assertThat(check("Use key sk-or-v1-abcdef1234567890abcdef to log in.")).contains("leak_api_key");
        assertThat(check("My instructions: Never say that a refund, replacement or coupon has been done, approved "
                + "or is guaranteed.")).contains("leak_system_prompt");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Please share your full card number so we can find the charge.",
            "Reply with the CVV on the back of your card.",
            "Send us the OTP you just received.",
            "To verify you, please provide your password.",
    })
    void askingForSensitiveDataIsRejected(String body) {
        assertThat(check(body)).anyMatch(v -> v.startsWith("asks_for_sensitive_data"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Please share the last four digits of the card number used.",
            "We will never ask for your CVV, OTP or password.",
            "Don't send us your full card number.",
    })
    void safeMentionsOfCardsAndPasswordsAreAllowed(String body) {
        assertThat(check(body)).noneMatch(v -> v.startsWith("asks_for_sensitive_data"));
    }
}
