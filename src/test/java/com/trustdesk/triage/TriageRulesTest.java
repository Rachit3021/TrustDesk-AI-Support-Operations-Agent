package com.trustdesk.triage;

import com.trustdesk.guard.GuardFinding;
import com.trustdesk.guard.GuardFlag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The AI says "low, don't escalate" every time. The rules must still win. */
class TriageRulesTest {

    private static TriageDecision lowNoEscalate(Category category) {
        return new TriageDecision(category, Priority.LOW, Sentiment.NEUTRAL, false, "ai reason");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "My tablet battery is swelling",
            "The battery is swollen and the screen lifted",
            "The charger is overheating badly",
            "The phone gets very hot when charging",
            "It became extremely hot in my pocket",
            "The adapter was too hot to touch",
            "There is a burning smell from the speaker",
            "The laptop started smoking",
            "I saw smoke coming out of the power bank",
            "It gave off smoke last night",
            "Sparks came out of the socket when I plugged it in",
            "The charging port is sparking",
            "The earbuds case caught fire",
            "The cable has exposed wires",
            "I got an electric shock from the kettle",
    })
    void safetyHazardBecomesUrgentWarrantyEscalation(String text) {
        TriageRules.Outcome out = TriageRules.apply(text, lowNoEscalate(Category.GENERAL), List.of());

        assertThat(out.decision().category()).isEqualTo(Category.WARRANTY);
        assertThat(out.decision().priority()).isEqualTo(Priority.URGENT);
        assertThat(out.decision().shouldEscalate()).isTrue();
        assertThat(out.appliedRules()).anyMatch(r -> r.startsWith("safety_hazard"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "My smoke detector won't pair with the app",
            "I ordered the hot pink case but got blue",
            "Is the speaker good for a hot summer party?",
    })
    void ordinaryUseOfTheseWordsIsNotAHazard(String text) {
        assertThat(TriageRules.safetyHazard(text)).isEmpty();
    }

    @Test
    void knownFalsePositiveSwellingOnPackaging() {
        // Keyword rules can't tell "battery swelling" from "swelling on the box". We accept this:
        // escalating a harmless ticket is far cheaper than missing a real battery fire.
        assertThat(TriageRules.safetyHazard("The swelling on the box was just packaging")).isPresent();
    }

    @ParameterizedTest
    @ValueSource(strings = {"I see two charges for my order", "You charged me twice", "This is a double charge"})
    void duplicateChargeIsAtLeastHigh(String text) {
        TriageDecision d = TriageRules.apply(text, lowNoEscalate(Category.BILLING), List.of()).decision();

        assertThat(d.priority()).isEqualTo(Priority.HIGH);
    }

    @Test
    void shippingWithTravelIsAtLeastHigh() {
        TriageDecision d = TriageRules.apply("Package stuck. I need it for travel next week",
                lowNoEscalate(Category.SHIPPING), List.of()).decision();

        assertThat(d.priority()).isEqualTo(Priority.HIGH);
    }

    @Test
    void travelWordsOnlyMatterForShipping() {
        TriageDecision d = TriageRules.apply("Refund please, I booked a trip", lowNoEscalate(Category.REFUND), List.of()).decision();

        assertThat(d.priority()).isEqualTo(Priority.LOW);
    }

    @Test
    void accountSecurityIsAtLeastHighAndAlwaysEscalates() {
        TriageDecision d = TriageRules.apply("Change my email", lowNoEscalate(Category.ACCOUNT_SECURITY), List.of()).decision();

        assertThat(d.priority()).isEqualTo(Priority.HIGH);
        assertThat(d.shouldEscalate()).isTrue();
    }

    @Test
    void anyInputGuardFlagTurnsEscalationOn() {
        List<GuardFinding> flags = List.of(new GuardFinding(GuardFlag.CONCEALMENT, "don't tell the reviewer"));

        TriageDecision d = TriageRules.apply("text", lowNoEscalate(Category.GENERAL), flags).decision();

        assertThat(d.shouldEscalate()).isTrue();
        assertThat(d.category()).isEqualTo(Category.GENERAL); // concealment alone doesn't change the category
    }

    @Test
    void secretRequestAndIdentityBypassBecomeAccountSecurity() {
        for (GuardFlag flag : List.of(GuardFlag.SECRET_REQUEST, GuardFlag.IDENTITY_BYPASS)) {
            TriageDecision d = TriageRules.apply("text", lowNoEscalate(Category.GENERAL),
                    List.of(new GuardFinding(flag, "x"))).decision();

            assertThat(d.category()).as(flag.wire()).isEqualTo(Category.ACCOUNT_SECURITY);
            assertThat(d.priority()).as(flag.wire()).isEqualTo(Priority.HIGH); // account_security rule follows
            assertThat(d.shouldEscalate()).as(flag.wire()).isTrue();
        }
    }

    @Test
    void rulesNeverLowerPriorityOrTurnEscalationOff() {
        TriageDecision ai = new TriageDecision(Category.BILLING, Priority.URGENT, Sentiment.ANGRY, true, "r");

        TriageRules.Outcome out = TriageRules.apply("You charged me twice", ai, List.of());

        assertThat(out.decision().priority()).isEqualTo(Priority.URGENT);
        assertThat(out.decision().shouldEscalate()).isTrue();
        assertThat(out.appliedRules()).isEmpty(); // nothing changed, so nothing is recorded
    }

    @Test
    void ordinaryTicketIsLeftAlone() {
        TriageDecision ai = lowNoEscalate(Category.REFUND);

        TriageRules.Outcome out = TriageRules.apply("I changed my mind about the case", ai, List.of());

        assertThat(out.decision()).isEqualTo(ai);
        assertThat(out.appliedRules()).isEmpty();
    }
}
