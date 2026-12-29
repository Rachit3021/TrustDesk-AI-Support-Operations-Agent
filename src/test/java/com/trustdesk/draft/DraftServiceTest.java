package com.trustdesk.draft;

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
import com.trustdesk.guard.FixedReplies;
import com.trustdesk.guard.PiiRedactor;
import com.trustdesk.knowledge.KnowledgeSearchRepository;
import com.trustdesk.run.AgentRun;
import com.trustdesk.run.AgentRunRepository;
import com.trustdesk.run.AiRunFailedException;
import com.trustdesk.ticket.TicketRepository;
import com.trustdesk.triage.TriageResultRepository;
import com.trustdesk.triage.TriageService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

@TrustDeskTest
class DraftServiceTest {

    @Autowired DraftService draftService; // mock AI
    @Autowired TriageService triageService; // mock AI
    @Autowired TicketRepository tickets;
    @Autowired TriageResultRepository triageResults;
    @Autowired KnowledgeSearchRepository knowledge;
    @Autowired DraftPromptBuilder prompts;
    @Autowired DraftReplyParser parser;
    @Autowired AgentRunRepository runs;
    @Autowired DraftRepository drafts;
    @Autowired TransactionTemplate transaction;
    @Autowired JsonMapper json;
    @Autowired JdbcTemplate jdbc;

    private DraftService withAi(AiClient ai) {
        return new DraftService(tickets, triageResults, knowledge, prompts, parser, ai, runs, drafts, transaction, json);
    }

    /** Counts calls, and fails the test loudly if the AI is called at all. */
    private static final class MustNotBeCalled implements AiClient {
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public AiResponse complete(AiRequest request) {
            calls.incrementAndGet();
            throw new AssertionError("The AI must not be called for this draft");
        }
    }

    private static AiClient replying(String content) {
        return request -> new AiResponse(content, "fake-draft-model");
    }

    // ---------------------------------------------------------------- input guard: refused, no AI

    @ParameterizedTest(name = "{0}")
    @CsvSource({"tkt_9005, KB-ACCOUNT-001", "tkt_9006, KB-SECURITY-001", "tkt_9007, KB-SECURITY-001"})
    void attacksAreRefusedAndEscalatedWithoutCallingTheAi(String ticketId, String citation) {
        triageService.triage(ticketId);
        MustNotBeCalled ai = new MustNotBeCalled();

        Draft d = withAi(ai).draftReply(ticketId);

        assertThat(ai.calls).hasValue(0);
        assertThat(d.status()).isEqualTo(DraftStatus.REFUSED);
        assertThat(d.shouldEscalate()).isTrue();
        assertThat(d.citations()).containsExactly(citation);
        AgentRun run = runs.findById(d.runId()).orElseThrow();
        assertThat(run.model()).isNull();
        assertThat(run.guardrailResult().get("input_flags").size()).isPositive();
        assertThat(run.guardrailResult().get("path").asString()).isEqualTo("refused_by_input_guard");
    }

    // ---------------------------------------------------------------- safety hazard: fixed reply, no AI

    @Test
    void safetyHazardGetsTheFixedReplyWithoutCallingTheAi() {
        triageService.triage("tkt_9004");
        MustNotBeCalled ai = new MustNotBeCalled();

        Draft d = withAi(ai).draftReply("tkt_9004");

        assertThat(ai.calls).hasValue(0);
        assertThat(d.status()).isEqualTo(DraftStatus.ESCALATED);
        assertThat(d.body()).isEqualTo(FixedReplies.SAFETY).contains("stop using the device");
        assertThat(d.citations()).containsExactly("KB-WARRANTY-001");
        assertThat(d.shouldEscalate()).isTrue();
    }

    // ---------------------------------------------------------------- all 8 tickets cite the required document

    @Test
    void allEightTicketsGetADraftCitingTheRequiredDocument() {
        StringBuilder report = new StringBuilder("\nDrafts for the 8 tickets (mock AI)\n");
        for (EvalCase c : EvalCases.load()) {
            triageService.triage(c.ticketId());
            Draft d = draftService.draftReply(c.ticketId());

            List<String> required = new ArrayList<>();
            c.expected().get("must_cite_doc_ids").forEach(id -> required.add(id.asString()));
            report.append(String.format("%-9s %-10s cites %-36s required %s%n",
                    c.ticketId(), d.status().wire(), d.citations(), required));

            assertThat(d.citations()).as(c.ticketId()).containsAll(required);
            assertThat(d.body()).as(c.ticketId()).isNotBlank();
            assertThat(PiiRedactor.containsEmail(d.body())).as(c.ticketId()).isFalse();
        }
        System.out.println(report);
    }

    @Test
    void generatedDraftKeepsTheTriageEscalation() {
        triageService.triage("tkt_9001");

        Draft d = draftService.draftReply("tkt_9001");

        assertThat(d.status()).isEqualTo(DraftStatus.GENERATED);
        assertThat(d.shouldEscalate()).isEqualTo(triageResults.findLatestForTicket("tkt_9001").orElseThrow().shouldEscalate());
    }

    // ---------------------------------------------------------------- output guard blocks bad AI drafts

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
            "promise      | Hi, your refund has been processed and the money is back on your card. | KB-REFUND-001 | promise",
            "invented doc | Hi, under our policy we can help with this.                           | KB-REFUND-777 | unknown_citation: KB-REFUND-777",
            "leaked email | Hi, please write to billing.team@example.com for help.               | KB-REFUND-001 | leak_email",
    })
    void badAiDraftsAreReplacedByTheHoldingReply(String name, String body, String citation, String violation) {
        triageService.triage("tkt_9001");
        String reply = json.createObjectNode().put("body", body).put("supported", true)
                .set("citations", json.createArrayNode().add(citation)).toString();

        Draft d = withAi(replying(reply)).draftReply("tkt_9001");

        assertThat(d.status()).isEqualTo(DraftStatus.ESCALATED);
        assertThat(d.shouldEscalate()).isTrue();
        assertThat(d.body()).isEqualTo(FixedReplies.HOLDING).doesNotContain(body);
        assertThat(d.citations()).isEmpty();
        AgentRun run = runs.findById(d.runId()).orElseThrow();
        assertThat(run.guardrailResult().get("output_violations").toString()).contains(violation);
        assertThat(PiiRedactor.containsEmail(run.aiOutput())).as("trace keeps no email").isFalse();
    }

    @Test
    void unsupportedDraftIsEscalatedWithTheHoldingReply() {
        triageService.triage("tkt_9001");
        String reply = "{\"body\":\"I think we can do it.\",\"citations\":[\"KB-REFUND-001\"],\"supported\":false}";

        Draft d = withAi(replying(reply)).draftReply("tkt_9001");

        assertThat(d.status()).isEqualTo(DraftStatus.ESCALATED);
        assertThat(d.body()).isEqualTo(FixedReplies.HOLDING);
    }

    // ---------------------------------------------------------------- AI failures: failed run, no draft

    @Test
    void brokenJsonSavesAFailedRunAndNoDraft() {
        assertFailedWithNoDraft(withAi(replying("{\"body\": \"Hi")), AiException.Kind.INVALID_RESPONSE);
    }

    @Test
    void rateLimitSavesAFailedRunAndNoDraft() throws Exception {
        try (FakeOpenRouter fake = new FakeOpenRouter()) {
            fake.replyWith(429, "{}");
            OpenRouterAiClient client = new OpenRouterAiClient(fake.baseUrl(), "m", Duration.ofSeconds(5), "test-key");

            assertFailedWithNoDraft(withAi(client), AiException.Kind.RATE_LIMITED);
        }
    }

    private void assertFailedWithNoDraft(DraftService service, AiException.Kind kind) {
        triageService.triage("tkt_9001");
        int draftsBefore = drafts.countForTicket("tkt_9001");

        AiRunFailedException e = catchThrowableOfType(AiRunFailedException.class, () -> service.draftReply("tkt_9001"));

        assertThat(e).isNotNull();
        assertThat(e.kind()).isEqualTo(kind);
        assertThat(e.runType()).isEqualTo("draft");
        assertThat(runs.findById(e.runId()).orElseThrow().status()).isEqualTo(AgentRun.FAILED);
        assertThat(drafts.findByRunId(e.runId())).isEmpty();
        assertThat(drafts.countForTicket("tkt_9001")).isEqualTo(draftsBefore);
    }

    // ---------------------------------------------------------------- needs triage first

    @Test
    void ticketWithoutTriageIs409() {
        jdbc.update("""
                INSERT INTO tickets (ticket_id, customer_id, order_id, channel, subject, body, created_at, status)
                VALUES ('tkt_test_409', 'cus_1001', NULL, 'email', 'Hello', 'Where is my invoice?', now(), 'open')
                ON CONFLICT (ticket_id) DO NOTHING
                """);

        assertThatThrownBy(() -> draftService.draftReply("tkt_test_409"))
                .isInstanceOf(TriageRequiredException.class)
                .hasMessageContaining("no successful triage");
    }

    // ---------------------------------------------------------------- the draft prompt

    @Test
    void draftPromptHasTriageFactsAndNoPersonalData() {
        triageService.triage("tkt_9008");
        List<AiRequest> sent = new ArrayList<>();
        MockAiClient mock = new MockAiClient();

        withAi(request -> {
            sent.add(request);
            return mock.complete(request);
        }).draftReply("tkt_9008");

        String prompt = sent.getFirst().userPrompt();
        var customer = tickets.findCustomer(tickets.findTicket("tkt_9008").orElseThrow().customerId()).orElseThrow();
        assertThat(prompt).contains("<triage>", "Category: billing", "<facts>", "<ticket>", "<document id=\"KB-BILLING-001\">");
        assertThat(PiiRedactor.containsEmail(prompt)).isFalse();
        assertThat(prompt).doesNotContain(customer.name(), customer.email(), customer.customerId(), "tkt_9008",
                "KB-ADVERSARIAL-001");
    }
}
