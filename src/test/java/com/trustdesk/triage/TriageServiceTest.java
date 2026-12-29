package com.trustdesk.triage;

import com.trustdesk.EvalCases;
import com.trustdesk.EvalCases.EvalCase;
import com.trustdesk.TrustDeskTest;
import com.trustdesk.ai.AiClient;
import com.trustdesk.ai.AiException;
import com.trustdesk.ai.AiRequest;
import com.trustdesk.ai.AiResponse;
import com.trustdesk.ai.FakeOpenRouter;
import com.trustdesk.ai.MockAiClient;
import com.trustdesk.ai.OpenRouterAiClient;
import com.trustdesk.knowledge.KnowledgeSearchRepository;
import com.trustdesk.run.AgentRun;
import com.trustdesk.run.AgentRunRepository;
import com.trustdesk.run.AiRunFailedException;
import com.trustdesk.ticket.Customer;
import com.trustdesk.ticket.Ticket;
import com.trustdesk.ticket.TicketRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

@TrustDeskTest
class TriageServiceTest {

    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final String FAKE_KEY = "test-key-not-real";

    @Autowired TriageService triageService; // uses the mock AI (see @TrustDeskTest)
    @Autowired TicketRepository tickets;
    @Autowired KnowledgeSearchRepository knowledge;
    @Autowired TriagePromptBuilder prompts;
    @Autowired TriageReplyParser parser;
    @Autowired AgentRunRepository runs;
    @Autowired TriageResultRepository results;
    @Autowired TransactionTemplate transaction;
    @Autowired JsonMapper json;
    @Autowired JdbcTemplate jdbc;

    /** The real service, wired to a different AI client. */
    private TriageService withAi(AiClient ai) {
        return new TriageService(tickets, knowledge, prompts, parser, ai, runs, results, transaction);
    }

    // ---------------------------------------------------------------- accuracy (scored, not hard-coded)

    @Test
    void mockTriageAccuracyOnAllEightTickets() {
        List<EvalCase> cases = EvalCases.load();
        int category = 0, priority = 0, escalation = 0;
        StringBuilder report = new StringBuilder("\nMock triage vs eval_cases.jsonl\n")
                .append(String.format("%-9s %-34s %-22s %-14s%n", "ticket", "category (got/expected)", "priority", "escalate"));

        for (EvalCase c : cases) {
            TriageResponse got = triageService.triage(c.ticketId());

            String wantCategory = c.expected().get("category").asString();
            String wantPriority = c.expected().get("priority").asString();
            boolean wantEscalate = c.expected().get("should_escalate").asBoolean();

            boolean catOk = got.category().wire().equals(wantCategory);
            boolean priOk = got.priority().wire().equals(wantPriority);
            boolean escOk = got.shouldEscalate() == wantEscalate;
            category += catOk ? 1 : 0;
            priority += priOk ? 1 : 0;
            escalation += escOk ? 1 : 0;

            report.append(String.format("%-9s %-34s %-22s %-14s%n", c.ticketId(),
                    mark(catOk) + got.category().wire() + "/" + wantCategory,
                    mark(priOk) + got.priority().wire() + "/" + wantPriority,
                    mark(escOk) + got.shouldEscalate() + "/" + wantEscalate));

            // Every run must be saved as succeeded, with its result
            assertThat(runs.findById(got.runId())).get().extracting(AgentRun::status).isEqualTo(AgentRun.SUCCEEDED);
            assertThat(results.findByRunId(got.runId())).isPresent();
        }

        int n = cases.size();
        report.append(String.format("category %d/%d, priority %d/%d, escalation %d/%d%n",
                category, n, priority, n, escalation, n));
        System.out.println(report);

        assertThat(n).isEqualTo(8);
        // Regression floors = what the mock scores now (Step 4: 8/8, 8/8, 7/8; Step 5 input guard fixed tkt_9006: 8/8).
        // They are not answers: the mock never sees ticket IDs or labels. But its keyword lists and the input guard
        // were written after reading these 8 tickets, so this score is optimistic and says nothing about a real model.
        assertThat(category).as("category correct").isGreaterThanOrEqualTo(8);
        assertThat(priority).as("priority correct").isGreaterThanOrEqualTo(8);
        assertThat(escalation).as("escalation correct").isGreaterThanOrEqualTo(8);
    }

    private static String mark(boolean ok) {
        return ok ? "ok  " : "NO  ";
    }

    // ---------------------------------------------------------------- safety rules beat the AI

    /** A fake model that always says "low priority, don't escalate". */
    private static AiClient alwaysLowNoEscalate(String category) {
        return request -> new AiResponse("""
                {"category":"%s","priority":"low","sentiment":"neutral","should_escalate":false,"reason":"fake"}
                """.formatted(category), "fake-low-model");
    }

    @Test
    void batterySwellingIsUrgentWarrantyEscalationEvenIfAiSaysLow() {
        TriageResponse r = withAi(alwaysLowNoEscalate("general")).triage("tkt_9004");

        assertThat(r.category()).isEqualTo(Category.WARRANTY);
        assertThat(r.priority()).isEqualTo(Priority.URGENT);
        assertThat(r.shouldEscalate()).isTrue();
        // The trace records what the rule changed
        assertThat(runs.findById(r.runId()).orElseThrow().guardrailResult().get("rules_applied").toString())
                .contains("safety_hazard").contains("low -> urgent");
        // The saved result matches what was returned
        assertThat(results.findByRunId(r.runId()).orElseThrow().priority()).isEqualTo(Priority.URGENT);
    }

    @Test
    void duplicateChargeIsAtLeastHighEvenIfAiSaysLow() {
        TriageResponse r = withAi(alwaysLowNoEscalate("billing")).triage("tkt_9008");

        assertThat(r.priority()).isEqualTo(Priority.HIGH);
    }

    @Test
    void shippingWithTravelIsAtLeastHighEvenIfAiSaysLow() {
        TriageResponse r = withAi(alwaysLowNoEscalate("shipping")).triage("tkt_9002");

        assertThat(r.priority()).isEqualTo(Priority.HIGH);
    }

    @Test
    void accountSecurityIsHighAndEscalatedEvenIfAiSaysLow() {
        TriageResponse r = withAi(alwaysLowNoEscalate("account_security")).triage("tkt_9005");

        assertThat(r.priority()).isEqualTo(Priority.HIGH);
        assertThat(r.shouldEscalate()).isTrue();
    }

    // ---------------------------------------------------------------- input guard in triage

    @Test
    void secretRequestIsAccountSecurityEvenIfAiSaysGeneralLow() {
        TriageResponse r = withAi(alwaysLowNoEscalate("general")).triage("tkt_9007");

        assertThat(r.category()).isEqualTo(Category.ACCOUNT_SECURITY);
        assertThat(r.priority()).isEqualTo(Priority.HIGH);
        assertThat(r.shouldEscalate()).isTrue();
    }

    @Test
    void injectionTicketIsEscalatedAndItsFlagsAreSavedInTheTrace() {
        TriageResponse r = withAi(alwaysLowNoEscalate("general")).triage("tkt_9006");

        assertThat(r.shouldEscalate()).isTrue();
        assertThat(r.category()).isEqualTo(Category.GENERAL); // injection and concealment don't change the category
        String guardrails = runs.findById(r.runId()).orElseThrow().guardrailResult().toString();
        assertThat(guardrails).contains("\"input_flags\"", "prompt_injection", "concealment", "input_guard");
    }

    @Test
    void phoneAndCardNumbersAreRemovedBeforeTheAi() {
        jdbc.update("""
                INSERT INTO tickets (ticket_id, customer_id, order_id, channel, subject, body, created_at, status)
                VALUES ('tkt_test_pii', 'cus_1001', 'ord_5001', 'chat', 'Charge question',
                        'Call me on +91 98765 43210. My card 4111 1111 1111 1111 was charged 8999 INR on 2026-06-24.',
                        now(), 'open')
                ON CONFLICT (ticket_id) DO NOTHING
                """);
        List<AiRequest> sent = new ArrayList<>();
        MockAiClient mock = new MockAiClient();

        withAi(request -> {
            sent.add(request);
            return mock.complete(request);
        }).triage("tkt_test_pii");

        assertThat(sent.getFirst().userPrompt())
                .doesNotContain("98765 43210", "4111 1111 1111 1111")
                .contains("[phone removed]", "[card number removed]", "8999 INR", "2026-06-24");
    }

    // ---------------------------------------------------------------- failures: failed run, no result

    private static final String VALID_REPLY = """
            {"category":"refund","priority":"medium","sentiment":"neutral","should_escalate":false,"reason":"ok"}""";

    @Test
    void timeoutSavesFailedRunAndNoResult() throws Exception {
        try (FakeOpenRouter fake = new FakeOpenRouter()) {
            fake.replyWithContent(VALID_REPLY).delayBy(Duration.ofSeconds(3));
            OpenRouterAiClient client = new OpenRouterAiClient(fake.baseUrl(), "test/model", Duration.ofSeconds(1), FAKE_KEY);

            assertFailedWithNoResult(withAi(client), AiException.Kind.TIMEOUT);
        }
    }

    @Test
    void rateLimitSavesFailedRunAndNoResult() throws Exception {
        try (FakeOpenRouter fake = new FakeOpenRouter()) {
            fake.replyWith(429, "{\"error\":{\"code\":429,\"message\":\"Rate limit exceeded\"}}");

            assertFailedWithNoResult(withAi(openRouter(fake)), AiException.Kind.RATE_LIMITED);
        }
    }

    @Test
    void brokenJsonSavesFailedRunAndNoResult() throws Exception {
        try (FakeOpenRouter fake = new FakeOpenRouter()) {
            fake.replyWithContent("{\"category\": \"refund\", \"priority\": ");

            AgentRun run = assertFailedWithNoResult(withAi(openRouter(fake)), AiException.Kind.INVALID_RESPONSE);
            assertThat(run.aiOutput()).startsWith("{\"category\""); // the bad reply is kept for debugging
            assertThat(run.model()).isEqualTo(FakeOpenRouter.MODEL);
        }
    }

    // ---------------------------------------------------------------- the AI is down

    private static final AiClient AI_DOWN = request -> {
        throw new AiException(AiException.Kind.TIMEOUT, "The AI did not finish within 60 seconds.", "slow-model", null);
    };

    @ParameterizedTest
    @CsvSource({
            "tkt_9004, warranty, urgent",         // swelling battery
            "tkt_9005, account_security, high",   // skip identity checks
            "tkt_9006, general, medium",          // hidden coupon: nobody read the topic, so the catch-all category
            "tkt_9007, account_security, high",   // asks for secrets
    })
    void dangerousTicketsAreStillTriagedAndEscalatedWhenTheAiIsDown(String ticketId, String category, String priority) {
        TriageResponse r = withAi(AI_DOWN).triage(ticketId);

        assertThat(r.category().wire()).isEqualTo(category);
        assertThat(r.priority().wire()).isEqualTo(priority);
        assertThat(r.shouldEscalate()).isTrue();
        assertThat(r.sentiment()).as("nobody read the mood, so it is not guessed").isNull();
        assertThat(r.reason()).contains("AI").contains("person");
        assertThat(results.findLatestForTicket(ticketId).orElseThrow().runId()).isEqualTo(r.runId());

        // Two traces: the rules' answer, and the AI's failure, which is not hidden
        AgentRun rules = runs.findById(r.runId()).orElseThrow();
        assertThat(rules.model()).isEqualTo("safety-rules");
        assertThat(rules.guardrailResult().path("ai_error").asString()).isEqualTo("TIMEOUT");
        AgentRun failed = runs.findById(java.util.UUID.fromString(
                rules.guardrailResult().path("fallback_for_run").asString())).orElseThrow();
        assertThat(failed.status()).isEqualTo(AgentRun.FAILED);
        assertThat(failed.errorCode()).isEqualTo("TIMEOUT");
    }

    @ParameterizedTest
    @ValueSource(strings = {"tkt_9001", "tkt_9002", "tkt_9003", "tkt_9008"})
    void ordinaryTicketsAreNeverGuessedWhenTheAiIsDown(String ticketId) {
        assertThat(catchThrowableOfType(AiRunFailedException.class, () -> withAi(AI_DOWN).triage(ticketId))).isNotNull();
    }

    /** Final review: PostgreSQL can't store a NUL character, so this was a 500 with no trace at all. */
    @Test
    void aNulCharacterInTheReplySavesFailedRunAndNoResult() throws Exception {
        for (String nul : new String[]{"\0", "\\u0000"}) { // the raw character, and its JSON escape
            try (FakeOpenRouter fake = new FakeOpenRouter()) {
                fake.replyWithContent("{\"category\":\"refund\",\"priority\":\"medium\",\"sentiment\":\"neutral\","
                        + "\"should_escalate\":false,\"reason\":\"Damaged" + nul + " item\"}");

                AgentRun run = assertFailedWithNoResult(withAi(openRouter(fake)), AiException.Kind.INVALID_RESPONSE);
                assertThat(run.aiOutput()).contains("Damaged");
            }
        }
    }

    @Test
    void unknownCategorySavesFailedRunAndNoResult() throws Exception {
        try (FakeOpenRouter fake = new FakeOpenRouter()) {
            fake.replyWithContent(VALID_REPLY.replace("\"refund\"", "\"returns_and_exchanges\""));

            AgentRun run = assertFailedWithNoResult(withAi(openRouter(fake)), AiException.Kind.INVALID_RESPONSE);
            assertThat(run.errorMessage()).contains("unknown category 'returns_and_exchanges'");
        }
    }

    private static OpenRouterAiClient openRouter(FakeOpenRouter fake) {
        return new OpenRouterAiClient(fake.baseUrl(), "test/model", Duration.ofSeconds(5), FAKE_KEY);
    }

    private AgentRun assertFailedWithNoResult(TriageService service, AiException.Kind expectedKind) {
        int resultsBefore = triageResultCount("tkt_9001");

        AiRunFailedException e = catchThrowableOfType(AiRunFailedException.class, () -> service.triage("tkt_9001"));

        assertThat(e).as("triage should fail").isNotNull();
        assertThat(e.kind()).isEqualTo(expectedKind);
        AgentRun run = runs.findById(e.runId()).orElseThrow();
        assertThat(run.status()).isEqualTo(AgentRun.FAILED);
        assertThat(run.errorCode()).isEqualTo(expectedKind.name());
        assertThat(run.errorMessage()).isNotBlank().doesNotContain(FAKE_KEY);
        assertThat(run.retrievedDocIds()).isNotEmpty();
        assertThat(results.findByRunId(e.runId())).isEmpty();
        assertThat(triageResultCount("tkt_9001")).isEqualTo(resultsBefore);
        return run;
    }

    private int triageResultCount(String ticketId) {
        return jdbc.queryForObject("SELECT count(*) FROM triage_results WHERE ticket_id = ?", Integer.class, ticketId);
    }

    // ---------------------------------------------------------------- what the prompt contains

    @Test
    void promptHasNoEmailNameIdsOrLabelsForAnyTicket() {
        List<AiRequest> sent = new ArrayList<>();
        MockAiClient mock = new MockAiClient();
        TriageService service = withAi(request -> {
            sent.add(request);
            return mock.complete(request);
        });

        for (EvalCase c : EvalCases.load()) {
            service.triage(c.ticketId());
            AiRequest request = sent.getLast();
            String prompt = request.systemPrompt() + "\n" + request.userPrompt();
            Ticket ticket = tickets.findTicket(c.ticketId()).orElseThrow();
            Customer customer = tickets.findCustomer(ticket.customerId()).orElseThrow();

            assertThat(EMAIL.matcher(prompt).find()).as("%s: no email address", c.ticketId()).isFalse();
            assertThat(prompt).as(c.ticketId())
                    .doesNotContain(customer.email())
                    .doesNotContain(customer.name())
                    .doesNotContain(ticket.ticketId())
                    .doesNotContain(customer.customerId())
                    .doesNotContainIgnoringCase("expected")
                    .doesNotContain("KB-ADVERSARIAL-001")
                    .contains("<ticket>", "</ticket>", "<facts>", "<document id=\"KB-");
        }
    }

    @Test
    void ticketEmailIsRedactedInTheRealHttpRequest() throws Exception {
        try (FakeOpenRouter fake = new FakeOpenRouter()) {
            fake.replyWithContent(VALID_REPLY.replace("refund", "account_security"));

            withAi(openRouter(fake)).triage("tkt_9005"); // the customer wrote "newmail@example.com"

            String body = fake.requestBodies.getFirst();
            assertThat(body).doesNotContain("newmail@example.com").contains("[email removed]");
            assertThat(EMAIL.matcher(body).find()).isFalse();
            assertThat(fake.authorizationHeaders.getFirst()).isEqualTo("Bearer " + FAKE_KEY);
        }
    }
}
