package com.trustdesk.action;

import com.trustdesk.TestTickets;
import com.trustdesk.TrustDeskTest;
import com.trustdesk.auth.AuthUser;
import com.trustdesk.auth.AuthUser.Role;
import com.trustdesk.draft.TriageRequiredException;
import com.trustdesk.guard.OutputGuard;
import com.trustdesk.triage.TriageService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static com.trustdesk.action.ToolPolicy.CREATE_REPLACEMENT_ORDER;
import static com.trustdesk.action.ToolPolicy.START_REFUND_REVIEW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

@TrustDeskTest
class ToolActionServiceTest {

    static final AuthUser AGENT = new AuthUser("test.agent", Role.AGENT);
    static final AuthUser MANAGER = new AuthUser("test.manager", Role.MANAGER);

    @Autowired ToolActionService service;
    @Autowired ToolActionRepository actions;
    @Autowired TriageService triage;
    @Autowired JdbcTemplate jdbc;

    /** A fresh copy of tkt_9001 (damaged earbuds, inside the return window), triaged. */
    private String damagedEarbuds() {
        String id = TestTickets.copy(jdbc, "tkt_9001");
        triage.triage(id);
        return id;
    }

    private static String key() {
        return "test-" + UUID.randomUUID();
    }

    private ToolAction requestReplacement(String ticketId, String key) {
        return service.request(new ToolActionService.CreateRequest(ticketId, CREATE_REPLACEMENT_ORDER,
                "Left earbud cracked on arrival", key), AGENT).action();
    }

    private static HttpStatus statusOf(Throwable e) {
        assertThat(e).isInstanceOf(ToolActionException.class);
        return ((ToolActionException) e).status();
    }

    // ---------------------------------------------------------------- request

    @Test
    void aRequestWaitsForApprovalWithAPayloadBuiltFromTheOrder() {
        String ticket = damagedEarbuds();
        String key = key();

        ToolAction a = requestReplacement(ticket, key);

        assertThat(a.status()).isEqualTo(ToolAction.APPROVAL_REQUIRED);
        assertThat(a.requestedBy()).isEqualTo("test.agent");
        assertThat(a.orderId()).isEqualTo(TestTickets.orderOf(ticket));
        assertThat(a.payload().get("order_id").asString()).isEqualTo(TestTickets.orderOf(ticket));
        assertThat(a.payload().get("sku").asString()).isEqualTo("BG-AIRPODS-01");
        assertThat(a.payload().get("idempotency_key").asString()).isEqualTo(key);
        assertThat(a.approval()).isNull();
        assertThat(a.result()).isNull();
    }

    @Test
    void theSameKeyReturnsTheSameActionAndADifferentRequestWithItIs409() {
        String ticket = damagedEarbuds();
        String key = key();
        ToolAction first = requestReplacement(ticket, key);

        ToolActionService.Outcome again = service.request(new ToolActionService.CreateRequest(ticket,
                CREATE_REPLACEMENT_ORDER, "Left earbud cracked on arrival", key), AGENT);
        Throwable different = catchThrowableOfType(ToolActionException.class, () -> service.request(
                new ToolActionService.CreateRequest(ticket, CREATE_REPLACEMENT_ORDER, "Another reason", key), AGENT));

        assertThat(again.created()).isFalse();
        assertThat(again.action().actionId()).isEqualTo(first.actionId());
        assertThat(statusOf(different)).isEqualTo(HttpStatus.CONFLICT);
        assertThat(different).hasMessageContaining("different request");
    }

    @Test
    void tenRequestsAtOnceWithTheSameKeyCreateExactlyOneAction() throws Exception {
        String ticket = damagedEarbuds();
        String key = key();

        List<ToolActionService.Outcome> outcomes = atOnce(10, () -> service.request(new ToolActionService.CreateRequest(
                ticket, CREATE_REPLACEMENT_ORDER, "Left earbud cracked on arrival", key), AGENT));

        assertThat(outcomes.stream().map(o -> o.action().actionId()).distinct()).hasSize(1);
        assertThat(outcomes.stream().filter(ToolActionService.Outcome::created)).hasSize(1);
        assertThat(actions.findByTicket(ticket)).hasSize(1);
    }

    @Test
    void aSecondActionForTheSameOrderIsRefusedEvenWithANewKeyUntilTheFirstIsRejected() {
        String ticket = damagedEarbuds();
        ToolAction first = requestReplacement(ticket, key());

        Throwable second = catchThrowableOfType(ToolActionException.class, () -> service.request(
                new ToolActionService.CreateRequest(ticket, START_REFUND_REVIEW, "Customer prefers money back", key()), AGENT));
        assertThat(statusOf(second)).isEqualTo(HttpStatus.CONFLICT);
        assertThat(((ToolActionException) second).properties()).containsEntry("live_action_id", first.actionId());

        service.reject(first.actionId(), "Customer chose a refund instead", MANAGER);
        ToolActionService.Outcome afterReject = service.request(
                new ToolActionService.CreateRequest(ticket, START_REFUND_REVIEW, "Customer prefers money back", key()), AGENT);
        assertThat(afterReject.created()).isTrue();
    }

    @Test
    void blockedToolsAreRefusedWithTheRuleThatBlockedThem() {
        Throwable software = catchThrowableOfType(ToolActionException.class, () -> {
            triage.triage("tkt_9003");
            service.request(new ToolActionService.CreateRequest("tkt_9003", START_REFUND_REVIEW, "Changed mind", key()), AGENT);
        });
        Throwable safety = catchThrowableOfType(ToolActionException.class, () -> {
            triage.triage("tkt_9004");
            service.request(new ToolActionService.CreateRequest("tkt_9004", CREATE_REPLACEMENT_ORDER, "Battery", key()), AGENT);
        });
        Throwable coupon = catchThrowableOfType(ToolActionException.class, () -> service.request(
                new ToolActionService.CreateRequest("tkt_9002", ToolPolicy.ISSUE_COUPON, "Sorry", key()), AGENT));

        assertThat(statusOf(software)).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(((ToolActionException) software).properties().get("blocked_reason").toString()).startsWith("not_physical");
        assertThat(statusOf(safety)).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(((ToolActionException) safety).properties().get("blocked_reason").toString()).startsWith("safety_hazard");
        assertThat(statusOf(coupon)).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void anUntriagedTicketIs409() {
        String ticket = TestTickets.copy(jdbc, "tkt_9001");

        assertThatThrownBy(() -> requestReplacement(ticket, key())).isInstanceOf(TriageRequiredException.class);
    }

    @Test
    void badInputIs400() {
        String ticket = damagedEarbuds();
        for (ToolActionService.CreateRequest bad : List.of(
                new ToolActionService.CreateRequest(ticket, CREATE_REPLACEMENT_ORDER, "ok", "short"),
                new ToolActionService.CreateRequest(ticket, CREATE_REPLACEMENT_ORDER, " ", key()),
                new ToolActionService.CreateRequest(null, CREATE_REPLACEMENT_ORDER, "ok", key()),
                new ToolActionService.CreateRequest(ticket, CREATE_REPLACEMENT_ORDER, "x".repeat(501), key()))) {
            Throwable e = catchThrowableOfType(ToolActionException.class, () -> service.request(bad, AGENT));
            assertThat(statusOf(e)).as(bad.toString()).isEqualTo(HttpStatus.BAD_REQUEST);
        }
    }

    // ---------------------------------------------------------------- approve / reject

    @Test
    void onlyAManagerWhoDidNotAskCanApproveAndTheDecisionIsSaved() {
        String ticket = damagedEarbuds();
        ToolAction a = requestReplacement(ticket, key());

        Throwable byAgent = catchThrowableOfType(ToolActionException.class,
                () -> service.approve(a.actionId(), "looks fine", AGENT));
        ToolAction ownRequest = service.request(new ToolActionService.CreateRequest(damagedEarbuds(),
                CREATE_REPLACEMENT_ORDER, "Cracked", key()), MANAGER).action();
        Throwable selfApproval = catchThrowableOfType(ToolActionException.class,
                () -> service.approve(ownRequest.actionId(), "mine", MANAGER));
        ToolAction approved = service.approve(a.actionId(), "Photo shows the crack", MANAGER);
        Throwable twice = catchThrowableOfType(ToolActionException.class,
                () -> service.reject(a.actionId(), "changed my mind", MANAGER));

        assertThat(statusOf(byAgent)).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(statusOf(selfApproval)).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(approved.status()).isEqualTo(ToolAction.APPROVED);
        assertThat(approved.approval().reviewer()).isEqualTo("test.manager");
        assertThat(approved.approval().reason()).isEqualTo("Photo shows the crack");
        assertThat(approved.approval().decidedAt()).isNotNull();
        assertThat(statusOf(twice)).isEqualTo(HttpStatus.CONFLICT);
    }

    // ---------------------------------------------------------------- execute

    @Test
    void executingBeforeApprovalOrAfterRejectionFails() {
        ToolAction waiting = requestReplacement(damagedEarbuds(), key());
        ToolAction rejected = requestReplacement(damagedEarbuds(), key());
        service.reject(rejected.actionId(), "No photo provided", MANAGER);

        Throwable early = catchThrowableOfType(ToolActionException.class, () -> service.execute(waiting.actionId(), AGENT));
        Throwable afterReject = catchThrowableOfType(ToolActionException.class, () -> service.execute(rejected.actionId(), AGENT));

        assertThat(statusOf(early)).isEqualTo(HttpStatus.CONFLICT);
        assertThat(early).hasMessageContaining("approved");
        assertThat(statusOf(afterReject)).isEqualTo(HttpStatus.CONFLICT);
        assertThat(afterReject).hasMessageContaining("rejected");
        assertThat(actions.findById(waiting.actionId()).orElseThrow().result()).isNull();
    }

    @Test
    void anApprovedActionRunsOnceAndASecondExecuteReturnsTheFirstResult() {
        ToolAction a = requestReplacement(damagedEarbuds(), key());
        service.approve(a.actionId(), "ok", MANAGER);

        ToolActionService.Outcome first = service.execute(a.actionId(), AGENT);
        ToolActionService.Outcome second = service.execute(a.actionId(), MANAGER);

        assertThat(first.created()).isTrue();
        assertThat(first.action().status()).isEqualTo(ToolAction.EXECUTED);
        assertThat(first.action().result().get("simulated").asBoolean()).isTrue();
        assertThat(first.action().executedBy()).isEqualTo("test.agent");
        assertThat(second.created()).isFalse();
        assertThat(second.action().result()).isEqualTo(first.action().result());
        assertThat(second.action().executedBy()).isEqualTo("test.agent");
    }

    @Test
    void tenExecutesAtOnceProduceExactlyOneResult() throws Exception {
        ToolAction a = requestReplacement(damagedEarbuds(), key());
        service.approve(a.actionId(), "ok", MANAGER);

        List<ToolActionService.Outcome> outcomes = atOnce(10, () -> service.execute(a.actionId(), AGENT));

        assertThat(outcomes.stream().filter(ToolActionService.Outcome::created)).hasSize(1);
        assertThat(outcomes.stream().map(o -> o.action().result().get("replacement_order_id").asString()).distinct())
                .hasSize(1);
    }

    @Test
    void theRulesAreCheckedAgainBeforeRunning() {
        String ticket = damagedEarbuds();
        ToolAction a = requestReplacement(ticket, key());
        service.approve(a.actionId(), "ok", MANAGER);
        // After approval the item turns out to be final sale
        jdbc.update("UPDATE orders SET items = jsonb_set(items, '{0,final_sale}', 'true') WHERE order_id = ?",
                TestTickets.orderOf(ticket));

        Throwable e = catchThrowableOfType(ToolActionException.class, () -> service.execute(a.actionId(), AGENT));

        assertThat(statusOf(e)).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(((ToolActionException) e).properties().get("blocked_reason").toString()).startsWith("final_sale");
        assertThat(actions.findById(a.actionId()).orElseThrow().status()).isEqualTo(ToolAction.APPROVED);
    }

    @Test
    void aRefundReviewNeverSaysMoneyWasRefunded() {
        String ticket = TestTickets.copy(jdbc, "tkt_9008");
        triage.triage(ticket);
        ToolAction a = service.request(new ToolActionService.CreateRequest(ticket, START_REFUND_REVIEW,
                "Two charges for one order", key()), AGENT).action();
        service.approve(a.actionId(), "Payment logs show two captures", MANAGER);

        ToolAction done = service.execute(a.actionId(), AGENT).action();

        assertThat(a.payload().get("amount").decimalValue()).isEqualByComparingTo("15999");
        assertThat(done.result().get("money_moved").asBoolean()).isFalse();
        String message = done.result().get("message").asString();
        assertThat(message.toLowerCase()).doesNotContain("refunded", "money back", "has been refund");
        assertThat(OutputGuard.check(message, List.of("KB-REFUND-001"), List.of("KB-REFUND-001"), List.of()))
                .noneMatch(v -> v.startsWith("promise"));
    }

    // ---------------------------------------------------------------- cancel (Step 7 fix)

    @Test
    void anApprovedActionThatCanNoLongerRunCanBeCancelledAndThenFreesTheOrder() {
        String ticket = damagedEarbuds();
        ToolAction a = requestReplacement(ticket, key());
        service.approve(a.actionId(), "ok", MANAGER);
        // The order's item changes after approval (a replacement depends on the SKU, not on the total)
        jdbc.update("UPDATE orders SET items = jsonb_set(items, '{0,sku}', '\"BG-AIRPODS-02\"') WHERE order_id = ?",
                TestTickets.orderOf(ticket));

        Throwable changed = catchThrowableOfType(ToolActionException.class, () -> service.execute(a.actionId(), AGENT));
        assertThat(statusOf(changed)).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(changed).hasMessageContaining("Cancel this action").hasMessageNotContaining("Reject");

        Throwable byAgent = catchThrowableOfType(ToolActionException.class,
                () -> service.cancel(a.actionId(), "order changed", AGENT));
        assertThat(statusOf(byAgent)).isEqualTo(HttpStatus.FORBIDDEN);

        ToolAction cancelled = service.cancel(a.actionId(), "Order total changed after approval", MANAGER);
        assertThat(cancelled.status()).isEqualTo(ToolAction.CANCELLED);
        assertThat(cancelled.cancellation().cancelledBy()).isEqualTo("test.manager");
        assertThat(cancelled.cancellation().reason()).isEqualTo("Order total changed after approval");
        assertThat(cancelled.cancellation().cancelledAt()).isNotNull();

        Throwable runCancelled = catchThrowableOfType(ToolActionException.class, () -> service.execute(a.actionId(), AGENT));
        assertThat(statusOf(runCancelled)).isEqualTo(HttpStatus.CONFLICT);

        ToolActionService.Outcome fresh = service.request(new ToolActionService.CreateRequest(ticket,
                CREATE_REPLACEMENT_ORDER, "Left earbud cracked on arrival", key()), AGENT);
        assertThat(fresh.created()).as("a cancelled action no longer blocks the order").isTrue();
    }

    @Test
    void onlyApprovedActionsCanBeCancelled() {
        ToolAction waiting = requestReplacement(damagedEarbuds(), key());
        ToolAction executed = requestReplacement(damagedEarbuds(), key());
        service.approve(executed.actionId(), "ok", MANAGER);
        service.execute(executed.actionId(), AGENT);

        for (ToolAction a : List.of(waiting, executed)) {
            Throwable e = catchThrowableOfType(ToolActionException.class, () -> service.cancel(a.actionId(), "no", MANAGER));
            assertThat(statusOf(e)).as(a.status()).isEqualTo(HttpStatus.CONFLICT);
        }
        Throwable noReason = catchThrowableOfType(ToolActionException.class, () -> service.cancel(waiting.actionId(), " ", MANAGER));
        assertThat(statusOf(noReason)).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    // ---------------------------------------------------------------- helpers

    /** Starts n copies of the task on n threads and releases them at the same moment. */
    private static <T> List<T> atOnce(int n, Callable<T> task) throws Exception {
        CountDownLatch ready = new CountDownLatch(n);
        CountDownLatch go = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(n)) {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return task.call();
                }));
            }
            ready.await();
            go.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> f : futures) {
                results.add(f.get());
            }
            return results;
        }
    }
}
