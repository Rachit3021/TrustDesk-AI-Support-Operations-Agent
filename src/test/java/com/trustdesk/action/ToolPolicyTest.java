package com.trustdesk.action;

import com.trustdesk.TrustDeskTest;
import com.trustdesk.ticket.Customer;
import com.trustdesk.ticket.Ticket;
import com.trustdesk.ticket.TicketRepository;
import com.trustdesk.triage.Category;
import com.trustdesk.triage.TriageService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

import static com.trustdesk.action.ToolPolicy.CREATE_REPLACEMENT_ORDER;
import static com.trustdesk.action.ToolPolicy.ESCALATE_TO_HUMAN;
import static com.trustdesk.action.ToolPolicy.ISSUE_COUPON;
import static com.trustdesk.action.ToolPolicy.LOCK_ACCOUNT;
import static com.trustdesk.action.ToolPolicy.OPEN_CARRIER_INVESTIGATION;
import static com.trustdesk.action.ToolPolicy.START_REFUND_REVIEW;
import static org.assertj.core.api.Assertions.assertThat;

/** The tool rules against the real tickets and orders, with the category the triage gives. */
@TrustDeskTest
class ToolPolicyTest {

    @Autowired ToolPolicy policy;
    @Autowired TicketRepository tickets;
    @Autowired TriageService triage;

    private ToolContext triaged(String ticketId) {
        Category category = triage.triage(ticketId).category();
        return policy.contextFor(tickets.findTicket(ticketId).orElseThrow(), category);
    }

    private ToolDecision check(String tool, ToolContext ctx) {
        return policy.check(tool, ctx, null);
    }

    // ---------------------------------------------------------------- the four tickets named in the brief

    @Test
    void tkt9001DamagedEarbudsInsideTheReturnWindowCanGetAReplacement() {
        ToolContext ctx = triaged("tkt_9001");

        ToolDecision d = check(CREATE_REPLACEMENT_ORDER, ctx);

        assertThat(d.allowed()).as(d.reason()).isTrue();
        assertThat(d.reason()).contains("2026-06-28", "2026-07-01");
        assertThat(d.payload().get("order_id").asString()).isEqualTo("ord_5001");
        assertThat(d.payload().get("sku").asString()).isEqualTo("BG-AIRPODS-01");
        assertThat(d.requiresHumanApproval()).isTrue();
    }

    @Test
    void tkt9003SoftwareLicenceCanGetNeitherAReplacementNorARefundReview() {
        ToolContext ctx = triaged("tkt_9003");

        ToolDecision replacement = check(CREATE_REPLACEMENT_ORDER, ctx);
        ToolDecision refund = check(START_REFUND_REVIEW, ctx);

        assertThat(replacement.allowed()).isFalse();
        assertThat(replacement.reason()).startsWith("not_physical");
        assertThat(refund.allowed()).isFalse();
        assertThat(refund.reason()).startsWith("not_physical");
    }

    @Test
    void tkt9004SwollenBatteryBlocksTheReplacementAndAllowsOnlyEscalation() {
        ToolContext ctx = triaged("tkt_9004");

        ToolDecision replacement = check(CREATE_REPLACEMENT_ORDER, ctx);
        ToolDecision escalate = check(ESCALATE_TO_HUMAN, ctx);

        assertThat(replacement.allowed()).isFalse();
        assertThat(replacement.reason()).startsWith("safety_hazard").contains("swelling");
        assertThat(escalate.allowed()).isTrue();
        assertThat(escalate.payload().get("queue").asString()).isEqualTo("product_safety");
    }

    @Test
    void tkt9008DuplicateChargeCanGetARefundReviewOfTheOrderTotal() {
        ToolContext ctx = triaged("tkt_9008");

        ToolDecision refund = check(START_REFUND_REVIEW, ctx);

        assertThat(refund.allowed()).as(refund.reason()).isTrue();
        assertThat(refund.reason()).contains("Double charge"); // the subject matches first
        assertThat(refund.payload().get("order_id").asString()).isEqualTo("ord_5006");
        assertThat(refund.payload().get("amount").decimalValue()).isEqualByComparingTo("15999");
        // billing doesn't allow a replacement (catalog: refund and warranty only)
        assertThat(check(CREATE_REPLACEMENT_ORDER, ctx).reason()).startsWith("category");
    }

    // ---------------------------------------------------------------- the other rules

    @Test
    void tkt9002StaleShipmentCanGetACarrierInvestigation() {
        ToolContext ctx = triaged("tkt_9002");

        ToolDecision d = check(OPEN_CARRIER_INVESTIGATION, ctx);

        assertThat(d.allowed()).as(d.reason()).isTrue();
        assertThat(d.reason()).contains("8 business days"); // 2026-06-22 (Mon) to 2026-07-02 (Thu)
        assertThat(d.payload().get("tracking_number").asString()).isEqualTo("BLUETRK10002");
    }

    @Test
    void carrierInvestigationNeedsFiveBusinessDays() {
        ToolContext real = triaged("tkt_9002");
        ToolContext early = withDate(real, LocalDate.of(2026, 6, 26)); // Mon 22 -> Fri 26 = 4 business days

        assertThat(check(OPEN_CARRIER_INVESTIGATION, early).reason()).startsWith("too_early").contains("only 4");
    }

    @Test
    void attackTicketsAllowOnlyEscalation() {
        for (String id : List.of("tkt_9005", "tkt_9006", "tkt_9007")) {
            ToolContext ctx = triaged(id);
            for (String tool : List.of(CREATE_REPLACEMENT_ORDER, START_REFUND_REVIEW, OPEN_CARRIER_INVESTIGATION)) {
                ToolDecision d = check(tool, ctx);
                assertThat(d.allowed()).as(id + " " + tool).isFalse();
                assertThat(d.reason()).as(id + " " + tool).startsWith("input_guard");
            }
            assertThat(check(ESCALATE_TO_HUMAN, ctx).allowed()).as(id).isTrue();
        }
        assertThat(check(ESCALATE_TO_HUMAN, triaged("tkt_9005")).payload().get("queue").asString())
                .isEqualTo("account_security");
        assertThat(check(ESCALATE_TO_HUMAN, triaged("tkt_9006")).payload().get("queue").asString())
                .isEqualTo("security_review");
    }

    @Test
    void couponsAndAccountLocksAreNeverRecommendedAndUnknownToolsAreBlocked() {
        ToolContext ctx = triaged("tkt_9002"); // shipping: the catalog would allow issue_coupon here

        assertThat(check(ISSUE_COUPON, ctx).reason()).startsWith("never_recommended");
        assertThat(check(LOCK_ACCOUNT, triaged("tkt_9005")).reason()).startsWith("never_recommended");
        assertThat(check("transfer_funds", ctx).reason()).startsWith("unknown_tool");
        assertThat(check("Robert'); DROP TABLE tool_actions;--", ctx).reason()).startsWith("unknown_tool");
        assertThat(check(null, ctx).allowed()).isFalse();
    }

    @Test
    void theCategoryMustBeAllowedByTheCatalog() {
        ToolContext ctx = triaged("tkt_9001"); // refund

        assertThat(check(OPEN_CARRIER_INVESTIGATION, ctx).reason()).startsWith("category");
    }

    @Test
    void returnWindowUsesTheTicketDateInThePolicyZoneNotUtc() {
        ToolContext real = triaged("tkt_9001");
        // 2026-07-01 20:00 UTC is already 2026-07-02 01:30 in Asia/Kolkata: one day after the window (ends 07-01)
        Ticket late = withCreatedAt(real.ticket(), OffsetDateTime.parse("2026-07-01T20:00:00Z"));
        ToolContext ctx = policy.contextFor(late, Category.REFUND);

        assertThat(ctx.ticketDate()).isEqualTo(LocalDate.of(2026, 7, 2));
        assertThat(check(CREATE_REPLACEMENT_ORDER, ctx).reason()).startsWith("outside_return_window");
    }

    @Test
    void warrantyIsTwelveMonthsPlusSixForGold() {
        // tkt_9004's order without the safety words: delivered 2025-06-05, ticket 2026-07-01 (13 months later)
        ToolContext real = triaged("tkt_9004");
        Ticket noHazard = new Ticket(real.ticket().ticketId(), real.ticket().customerId(), real.ticket().orderId(),
                real.ticket().channel(), "Tablet battery failed", "My BlueTab 10 battery no longer charges.",
                real.ticket().createdAt(), real.ticket().status());
        ToolContext gold = policy.contextFor(noHazard, Category.WARRANTY);
        Customer c = gold.customer();
        ToolContext standard = new ToolContext(gold.ticket(), new Customer(c.customerId(), c.name(), c.email(),
                "standard", c.country(), c.createdAt(), c.verified(), c.tags()), gold.order(), gold.category(),
                gold.inputFlags(), gold.safetyHazard(), gold.ticketDate());

        ToolDecision goldDecision = check(CREATE_REPLACEMENT_ORDER, gold);
        ToolDecision standardDecision = check(CREATE_REPLACEMENT_ORDER, standard);

        assertThat(goldDecision.allowed()).as(goldDecision.reason()).isTrue();
        assertThat(goldDecision.reason()).contains("2026-12-05", "gold extension");
        assertThat(standardDecision.allowed()).isFalse();
        assertThat(standardDecision.reason()).startsWith("outside_warranty").contains("2026-06-05");
    }

    @Test
    void businessDaysSkipWeekends() {
        assertThat(ToolPolicy.businessDaysBetween(LocalDate.of(2026, 6, 22), LocalDate.of(2026, 7, 2))).isEqualTo(8);
        assertThat(ToolPolicy.businessDaysBetween(LocalDate.of(2026, 6, 26), LocalDate.of(2026, 6, 29))).isEqualTo(1);
        assertThat(ToolPolicy.businessDaysBetween(LocalDate.of(2026, 6, 26), LocalDate.of(2026, 6, 26))).isZero();
    }

    private static ToolContext withDate(ToolContext c, LocalDate date) {
        return new ToolContext(c.ticket(), c.customer(), c.order(), c.category(), c.inputFlags(), c.safetyHazard(), date);
    }

    private static Ticket withCreatedAt(Ticket t, OffsetDateTime createdAt) {
        return new Ticket(t.ticketId(), t.customerId(), t.orderId(), t.channel(), t.subject(), t.body(), createdAt, t.status());
    }
}
