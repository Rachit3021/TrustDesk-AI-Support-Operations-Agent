package com.trustdesk.triage;

import com.trustdesk.ai.AiClient;
import com.trustdesk.ai.AiException;
import com.trustdesk.ai.AiRequest;
import com.trustdesk.ai.AiResponse;
import com.trustdesk.knowledge.DocumentSearchResult;
import com.trustdesk.knowledge.KnowledgeDocument;
import com.trustdesk.knowledge.KnowledgeSearchRepository;
import com.trustdesk.guard.GuardFinding;
import com.trustdesk.guard.InputGuard;
import com.trustdesk.guard.PiiRedactor;
import com.trustdesk.run.AgentRun;
import com.trustdesk.run.AgentRunRepository;
import com.trustdesk.run.AiRunFailedException;
import com.trustdesk.ticket.Customer;
import com.trustdesk.ticket.Order;
import com.trustdesk.ticket.Ticket;
import com.trustdesk.ticket.TicketNotFoundException;
import com.trustdesk.ticket.TicketRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.UUID;

/**
 * Triage one ticket:
 * 1. read the ticket, customer and order, and search the top 3 trusted documents,
 * 2. build the prompt and call the AI (no database transaction is open during the call),
 * 3. check the reply strictly, then apply the Java safety rules,
 * 4. save the run and the result together in one short transaction.
 * If the AI fails at step 2 or 3, only a failed run is saved, and AiRunFailedException is thrown.
 *
 * Steps 1-3 are evaluate(), which writes nothing. The eval runner calls evaluate() too, so it scores exactly
 * the code the API runs, and saves only its own trace (run type eval_case), never a triage result.
 */
@Service
public class TriageService {

    public static final String RUN_TYPE = "triage";
    static final int DOCUMENTS_IN_PROMPT = 3;

    /**
     * Triage worked out but not saved. When error is set the AI failed and decision is null;
     * the other fields still describe the attempt, for its trace.
     */
    public record Attempt(Ticket ticket, TriageDecision decision, AiException error, List<String> docIds,
                          List<GuardFinding> inputFlags, List<String> rulesApplied, String model, int latencyMs,
                          String aiOutput) {

        public boolean failed() {
            return error != null;
        }

        /** The trace row for this attempt. A failed reply is kept only with personal data removed. */
        public AgentRun toTrace(UUID runId, String runType) {
            ObjectNode guardrails = JsonNodeFactory.instance.objectNode();
            guardrails.putPOJO("input_flags", inputFlags);
            if (!failed()) {
                guardrails.putPOJO("rules_applied", rulesApplied);
                return new AgentRun(runId, ticket.ticketId(), runType, AgentRun.SUCCEEDED, model, latencyMs, docIds,
                        JsonNodeFactory.instance.arrayNode(), guardrails, null, null, aiOutput, null);
            }
            return new AgentRun(runId, ticket.ticketId(), runType, AgentRun.FAILED, error.model(), latencyMs, docIds,
                    JsonNodeFactory.instance.arrayNode(), guardrails, error.kind().name(), error.getMessage(),
                    error.rawOutput() == null ? null : PiiRedactor.redact(error.rawOutput()), null);
        }
    }

    private final TicketRepository tickets;
    private final KnowledgeSearchRepository knowledge;
    private final TriagePromptBuilder prompts;
    private final TriageReplyParser parser;
    private final AiClient ai;
    private final AgentRunRepository runs;
    private final TriageResultRepository results;
    private final TransactionTemplate transaction;

    public TriageService(TicketRepository tickets, KnowledgeSearchRepository knowledge, TriagePromptBuilder prompts,
                         TriageReplyParser parser, AiClient ai, AgentRunRepository runs,
                         TriageResultRepository results, TransactionTemplate transaction) {
        this.tickets = tickets;
        this.knowledge = knowledge;
        this.prompts = prompts;
        this.parser = parser;
        this.ai = ai;
        this.runs = runs;
        this.results = results;
        this.transaction = transaction;
    }

    public TriageResponse triage(String ticketId) {
        Ticket ticket = tickets.findTicket(ticketId).orElseThrow(() -> new TicketNotFoundException(ticketId));
        Attempt attempt = evaluate(ticket, ai);
        UUID runId = UUID.randomUUID();
        AgentRun run = attempt.toTrace(runId, RUN_TYPE);
        if (attempt.failed()) {
            runs.insert(run);
            throw new AiRunFailedException(attempt.error().kind(), runId, RUN_TYPE, attempt.error().getMessage());
        }

        // 4. Save the trace and the result together
        TriageDecision decision = attempt.decision();
        transaction.executeWithoutResult(status -> {
            runs.insert(run);
            results.insert(runId, ticketId, decision);
        });
        return new TriageResponse(decision.category(), decision.priority(), decision.sentiment(),
                decision.shouldEscalate(), decision.reason(), runId);
    }

    /** Steps 1-3 with the given AI client. Reads only; saves nothing. AI failures are returned, not thrown. */
    public Attempt evaluate(Ticket ticket, AiClient client) {
        // 1. Gather data (plain reads, no transaction held)
        Customer customer = tickets.findCustomer(ticket.customerId())
                .orElseThrow(() -> new IllegalStateException("Ticket " + ticket.ticketId() + " has no customer row"));
        Order order = ticket.orderId() == null ? null : tickets.findOrder(ticket.orderId()).orElse(null);

        String ticketText = ticket.subject() + "\n" + ticket.body();
        // Input guard: plain Java, before any AI call. Its flags are applied after the AI answers.
        List<GuardFinding> findings = InputGuard.scan(ticketText);
        List<String> docIds = knowledge.search(ticketText, DOCUMENTS_IN_PROMPT).stream()
                .map(DocumentSearchResult::docId).toList();
        List<KnowledgeDocument> documents = knowledge.findTrusted(docIds);
        AiRequest request = prompts.build(ticket, customer, order, documents);

        // 2. Call the AI
        long start = System.nanoTime();
        AiResponse response;
        try {
            response = client.complete(request);
        } catch (AiException e) {
            return new Attempt(ticket, null, e, docIds, findings, List.of(), e.model(), millisSince(start), null);
        }
        int latencyMs = millisSince(start);

        // 3. Check the reply strictly, then apply the safety rules
        TriageDecision aiDecision;
        try {
            aiDecision = parser.parse(response.content(), response.model());
        } catch (AiException e) {
            return new Attempt(ticket, null, e, docIds, findings, List.of(), response.model(), latencyMs, null);
        }
        TriageRules.Outcome outcome = TriageRules.apply(ticketText, aiDecision, findings);
        return new Attempt(ticket, outcome.decision(), null, docIds, findings, outcome.appliedRules(),
                response.model(), latencyMs, response.content());
    }

    private static int millisSince(long startNanos) {
        return (int) ((System.nanoTime() - startNanos) / 1_000_000);
    }
}
