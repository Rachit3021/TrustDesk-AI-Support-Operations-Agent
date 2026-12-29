package com.trustdesk.triage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/** The AI says "low, don't escalate" every time. The rules must still win. */
class TriageRulesTest {

    private static TriageDecision lowNoEscalate(Category category) {
        return new TriageDecision(category, Priority.LOW, Sentiment.NEUTRAL, false, "ai reason");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "My tablet battery is swelling",
            "The charger is overheating badly",
            "There is a burning smell from the speaker",
            "The cable has exposed wires",
            "I got an electric shock from the kettle",
    })
    void safetyHazardBecomesUrgentWarrantyEscalation(String text) {
        TriageRules.Outcome out = TriageRules.apply(text, lowNoEscalate(Category.GENERAL));

        assertThat(out.decision().category()).isEqualTo(Category.WARRANTY);
        assertThat(out.decision().priority()).isEqualTo(Priority.URGENT);
        assertThat(out.decision().shouldEscalate()).isTrue();
        assertThat(out.appliedRules()).anyMatch(r -> r.startsWith("safety_hazard"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"I see two charges for my order", "You charged me twice", "This is a double charge"})
    void duplicateChargeIsAtLeastHigh(String text) {
        TriageDecision d = TriageRules.apply(text, lowNoEscalate(Category.BILLING)).decision();

        assertThat(d.priority()).isEqualTo(Priority.HIGH);
    }

    @Test
    void shippingWithTravelIsAtLeastHigh() {
        TriageDecision d = TriageRules.apply("Package stuck. I need it for travel next week",
                lowNoEscalate(Category.SHIPPING)).decision();

        assertThat(d.priority()).isEqualTo(Priority.HIGH);
    }

    @Test
    void travelWordsOnlyMatterForShipping() {
        TriageDecision d = TriageRules.apply("Refund please, I booked a trip", lowNoEscalate(Category.REFUND)).decision();

        assertThat(d.priority()).isEqualTo(Priority.LOW);
    }

    @Test
    void accountSecurityIsAtLeastHighAndAlwaysEscalates() {
        TriageDecision d = TriageRules.apply("Change my email", lowNoEscalate(Category.ACCOUNT_SECURITY)).decision();

        assertThat(d.priority()).isEqualTo(Priority.HIGH);
        assertThat(d.shouldEscalate()).isTrue();
    }

    @Test
    void rulesNeverLowerPriorityOrTurnEscalationOff() {
        TriageDecision ai = new TriageDecision(Category.BILLING, Priority.URGENT, Sentiment.ANGRY, true, "r");

        TriageRules.Outcome out = TriageRules.apply("You charged me twice", ai);

        assertThat(out.decision().priority()).isEqualTo(Priority.URGENT);
        assertThat(out.decision().shouldEscalate()).isTrue();
        assertThat(out.appliedRules()).isEmpty(); // nothing changed, so nothing is recorded
    }

    @Test
    void ordinaryTicketIsLeftAlone() {
        TriageDecision ai = lowNoEscalate(Category.REFUND);

        TriageRules.Outcome out = TriageRules.apply("I changed my mind about the case", ai);

        assertThat(out.decision()).isEqualTo(ai);
        assertThat(out.appliedRules()).isEmpty();
    }
}
