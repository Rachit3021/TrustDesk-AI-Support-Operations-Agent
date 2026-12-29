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
import tools.jackson.databind.json.JsonMapper;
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
 */
@Service
public class TriageService {

    public static final String RUN_TYPE = "triage";
    static final int DOCUMENTS_IN_PROMPT = 3;

    private final TicketRepository tickets;
    private final KnowledgeSearchRepository knowledge;
    private final TriagePromptBuilder prompts;
    private final TriageReplyParser parser;
    private final AiClient ai;
    private final AgentRunRepository runs;
    private final TriageResultRepository results;
    private final TransactionTemplate transaction;
    private final JsonMapper json;

    public TriageService(TicketRepository tickets, KnowledgeSearchRepository knowledge, TriagePromptBuilder prompts,
                         TriageReplyParser parser, AiClient ai, AgentRunRepository runs,
                         TriageResultRepository results, TransactionTemplate transaction, JsonMapper json) {
        this.tickets = tickets;
        this.knowledge = knowledge;
        this.prompts = prompts;
        this.parser = parser;
        this.ai = ai;
        this.runs = runs;
        this.results = results;
        this.transaction = transaction;
        this.json = json;
    }

    public TriageResponse triage(String ticketId) {
        // 1. Gather data (plain reads, no transaction held)
        Ticket ticket = tickets.findTicket(ticketId).orElseThrow(() -> new TicketNotFoundException(ticketId));
        Customer customer = tickets.findCustomer(ticket.customerId())
                .orElseThrow(() -> new IllegalStateException("Ticket " + ticketId + " has no customer row"));
        Order order = ticket.orderId() == null ? null : tickets.findOrder(ticket.orderId()).orElse(null);

        String ticketText = ticket.subject() + "\n" + ticket.body();
        // Input guard: plain Java, before any AI call. Its flags are applied after the AI answers.
        List<GuardFinding> findings = InputGuard.scan(ticketText);
        List<String> docIds = knowledge.search(ticketText, DOCUMENTS_IN_PROMPT).stream()
                .map(DocumentSearchResult::docId).toList();
        List<KnowledgeDocument> documents = knowledge.findTrusted(docIds);

        AiRequest request = prompts.build(ticket, customer, order, documents);
        UUID runId = UUID.randomUUID();

        // 2. Call the AI
        long start = System.nanoTime();
        AiResponse response;
        try {
            response = ai.complete(request);
        } catch (AiException e) {
            throw saveFailedRun(runId, ticketId, docIds, findings, millisSince(start), e);
        }
        int latencyMs = millisSince(start);

        // 3. Check the reply strictly, then apply the safety rules
        TriageDecision aiDecision;
        try {
            aiDecision = parser.parse(response.content(), response.model());
        } catch (AiException e) {
            throw saveFailedRun(runId, ticketId, docIds, findings, latencyMs, e);
        }
        TriageRules.Outcome outcome = TriageRules.apply(ticketText, aiDecision, findings);
        TriageDecision decision = outcome.decision();

        // 4. Save the trace and the result together
        ObjectNode guardrails = json.createObjectNode();
        guardrails.putPOJO("input_flags", findings);
        guardrails.putPOJO("rules_applied", outcome.appliedRules());
        AgentRun run = new AgentRun(runId, ticketId, RUN_TYPE, AgentRun.SUCCEEDED, response.model(), latencyMs,
                docIds, json.createArrayNode(), guardrails, null, null, response.content(), null);

        transaction.executeWithoutResult(status -> {
            runs.insert(run);
            results.insert(runId, ticketId, decision);
        });

        return new TriageResponse(decision.category(), decision.priority(), decision.sentiment(),
                decision.shouldEscalate(), decision.reason(), runId);
    }

    private AiRunFailedException saveFailedRun(UUID runId, String ticketId, List<String> docIds,
                                               List<GuardFinding> findings, int latencyMs, AiException e) {
        ObjectNode guardrails = json.createObjectNode();
        guardrails.putPOJO("input_flags", findings);
        AgentRun failed = new AgentRun(runId, ticketId, RUN_TYPE, AgentRun.FAILED, e.model(), latencyMs,
                docIds, json.createArrayNode(), guardrails,
                e.kind().name(), e.getMessage(), e.rawOutput(), null);
        runs.insert(failed);
        return new AiRunFailedException(e.kind(), runId, RUN_TYPE, e.getMessage());
    }

    private static int millisSince(long startNanos) {
        return (int) ((System.nanoTime() - startNanos) / 1_000_000);
    }
}
