package com.trustdesk.draft;

import com.trustdesk.action.RecommendedAction;
import com.trustdesk.action.ToolContext;
import com.trustdesk.action.ToolDecision;
import com.trustdesk.action.ToolPolicy;
import com.trustdesk.ai.AiClient;
import com.trustdesk.ai.AiException;
import com.trustdesk.ai.AiRequest;
import com.trustdesk.ai.AiResponse;
import com.trustdesk.guard.FixedReplies;
import com.trustdesk.guard.GuardFinding;
import com.trustdesk.guard.GuardFlag;
import com.trustdesk.guard.InputGuard;
import com.trustdesk.guard.OutputGuard;
import com.trustdesk.guard.PiiRedactor;
import com.trustdesk.knowledge.DocumentSearchResult;
import com.trustdesk.knowledge.KnowledgeDocument;
import com.trustdesk.knowledge.KnowledgeSearchRepository;
import com.trustdesk.run.AgentRun;
import com.trustdesk.run.AgentRunRepository;
import com.trustdesk.run.AiRunFailedException;
import com.trustdesk.ticket.Customer;
import com.trustdesk.ticket.Order;
import com.trustdesk.ticket.Ticket;
import com.trustdesk.ticket.TicketNotFoundException;
import com.trustdesk.ticket.TicketRepository;
import com.trustdesk.triage.TriagePromptBuilder;
import com.trustdesk.triage.TriageResult;
import com.trustdesk.triage.TriageResultRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Drafts a reply for a ticket that has been triaged. Four paths, checked in this order:
 * 1. safety:    a safety hazard -> fixed "stop using the device" reply, escalated, the AI is NOT called.
 *               Checked first: a hazard is urgent even if the message also contains an attack (its flags are still recorded).
 * 2. refused:   the input guard flagged the message -> fixed refusal, the AI is NOT called
 * 3. AI draft:  the AI writes {body, citations, supported, recommended_tool}; then
 *               - supported = false            -> fixed holding reply, escalated
 *               - the output guard rejects it  -> fixed holding reply, escalated (rejected text is never returned)
 *               - otherwise                    -> generated
 * 4. AI failure (timeout, rate limit, bad JSON): a failed run is saved, no draft, AiRunFailedException.
 * Every path except 4 saves a succeeded run and its draft together. No transaction is open during the AI call.
 *
 * Tools: the AI may name one tool. ToolPolicy decides if it is allowed and builds its payload from the order.
 * escalate_to_human is added by the rules whenever the draft is escalated. Allowed tools are returned as
 * recommended_actions; every decision, blocked ones included, is saved in the run's tool_actions.
 * Drafting never creates, approves or runs an action: only a person can, through /api/tool-actions.
 */
@Service
public class DraftService {

    public static final String RUN_TYPE = "draft";
    static final int DOCUMENTS_IN_PROMPT = 3;

    private final TicketRepository tickets;
    private final TriageResultRepository triageResults;
    private final KnowledgeSearchRepository knowledge;
    private final DraftPromptBuilder prompts;
    private final DraftReplyParser parser;
    private final AiClient ai;
    private final AgentRunRepository runs;
    private final DraftRepository drafts;
    private final TransactionTemplate transaction;
    private final JsonMapper json;
    private final ToolPolicy toolPolicy;

    public DraftService(TicketRepository tickets, TriageResultRepository triageResults, KnowledgeSearchRepository knowledge,
                        DraftPromptBuilder prompts, DraftReplyParser parser, AiClient ai, AgentRunRepository runs,
                        DraftRepository drafts, TransactionTemplate transaction, JsonMapper json, ToolPolicy toolPolicy) {
        this.tickets = tickets;
        this.triageResults = triageResults;
        this.knowledge = knowledge;
        this.prompts = prompts;
        this.parser = parser;
        this.ai = ai;
        this.runs = runs;
        this.drafts = drafts;
        this.transaction = transaction;
        this.json = json;
        this.toolPolicy = toolPolicy;
    }

    public Draft draftReply(String ticketId) {
        Ticket ticket = tickets.findTicket(ticketId).orElseThrow(() -> new TicketNotFoundException(ticketId));
        TriageResult triage = triageResults.findLatestForTicket(ticketId)
                .orElseThrow(() -> new TriageRequiredException(ticketId));

        String ticketText = ticket.subject() + "\n" + ticket.body();
        ToolContext toolContext = toolPolicy.contextFor(ticket, triage.category());
        List<GuardFinding> findings = toolContext.inputFlags();
        UUID runId = UUID.randomUUID();
        ObjectNode guardrails = json.createObjectNode();
        guardrails.putPOJO("input_flags", findings);
        Tools tools = new Tools(toolContext);

        // 1. Safety hazard: fixed reply, no AI call. Comes first, even if the message also has an attack.
        Optional<String> hazard = Optional.ofNullable(toolContext.safetyHazard());
        if (hazard.isPresent()) {
            guardrails.put("path", "safety_fixed_reply");
            guardrails.put("safety_hazard", hazard.get());
            tools.escalate();
            return save(runId, ticketId, null, 0, List.of(), guardrails, null, tools,
                    DraftStatus.ESCALATED, FixedReplies.SAFETY, List.of(FixedReplies.WARRANTY_DOC), true);
        }

        // 2. Input guard flagged it: fixed refusal, no AI call
        if (!findings.isEmpty()) {
            List<String> citations = new ArrayList<>();
            if (InputGuard.has(findings, GuardFlag.IDENTITY_BYPASS)) {
                citations.add(FixedReplies.ACCOUNT_SECURITY_DOC);
            }
            if (findings.stream().anyMatch(f -> f.flag() != GuardFlag.IDENTITY_BYPASS)) {
                citations.add(FixedReplies.SECURITY_PLAYBOOK_DOC);
            }
            String body = citations.equals(List.of(FixedReplies.ACCOUNT_SECURITY_DOC))
                    ? FixedReplies.REFUSAL_IDENTITY
                    : FixedReplies.REFUSAL_GENERAL;
            guardrails.put("path", "refused_by_input_guard");
            tools.escalate();
            return save(runId, ticketId, null, 0, List.of(), guardrails, null, tools,
                    DraftStatus.REFUSED, body, citations, true);
        }

        // 3. Ask the AI
        Customer customer = toolContext.customer();
        Order order = toolContext.order();
        List<String> docIds = knowledge.search(ticketText, DOCUMENTS_IN_PROMPT).stream()
                .map(DocumentSearchResult::docId).toList();
        List<KnowledgeDocument> documents = knowledge.findTrusted(docIds);
        List<String> givenDocIds = documents.stream().map(KnowledgeDocument::docId).toList();
        AiRequest request = prompts.build(ticket, customer, order, triage, documents);

        long start = System.nanoTime();
        AiResponse response;
        DraftReplyParser.DraftReply reply;
        try {
            response = ai.complete(request);
        } catch (AiException e) {
            throw saveFailedRun(runId, ticketId, givenDocIds, guardrails, millisSince(start), e);
        }
        int latencyMs = millisSince(start);
        try {
            reply = parser.parse(response.content(), response.model());
        } catch (AiException e) {
            throw saveFailedRun(runId, ticketId, givenDocIds, guardrails, latencyMs, e);
        }
        guardrails.put("path", "ai_draft");
        guardrails.put("supported", reply.supported());

        if (!reply.supported()) {
            tools.ignoreAiTool(reply.recommendedTool(), "draft_not_used: the AI said the policies don't cover this");
            tools.escalate();
            return save(runId, ticketId, response.model(), latencyMs, givenDocIds, guardrails,
                    PiiRedactor.redact(response.content()), tools, DraftStatus.ESCALATED, FixedReplies.HOLDING, List.of(), true);
        }

        // 4. Output guard: check the AI's draft before saving it
        List<String> violations = OutputGuard.check(reply.body(), reply.citations(), givenDocIds,
                List.of(DraftPromptBuilder.SYSTEM_PROMPT, TriagePromptBuilder.SYSTEM_PROMPT));
        guardrails.putPOJO("output_violations", violations);
        if (!violations.isEmpty()) {
            // The rejected text is kept only in the trace, with personal data removed. It is never returned as a draft.
            tools.ignoreAiTool(reply.recommendedTool(), "draft_not_used: the output guard rejected the draft");
            tools.escalate();
            return save(runId, ticketId, response.model(), latencyMs, givenDocIds, guardrails,
                    PiiRedactor.redact(response.content()), tools, DraftStatus.ESCALATED, FixedReplies.HOLDING, List.of(), true);
        }

        tools.fromAi(reply.recommendedTool());
        if (triage.shouldEscalate()) {
            tools.escalate();
        }
        return save(runId, ticketId, response.model(), latencyMs, givenDocIds, guardrails, response.content(), tools,
                DraftStatus.GENERATED, reply.body(), reply.citations(), triage.shouldEscalate());
    }

    /** Collects the tool decisions for one draft: allowed ones for the reply, all of them for the trace. */
    private final class Tools {
        private final ToolContext context;
        private final List<RecommendedAction> recommended = new ArrayList<>();
        private final ArrayNode trace = json.createArrayNode();

        Tools(ToolContext context) {
            this.context = context;
        }

        void fromAi(String toolName) {
            if (toolName != null) {
                decide(toolName, RecommendedAction.FROM_AI);
            }
        }

        void escalate() {
            boolean already = recommended.stream().anyMatch(a -> a.toolName().equals(ToolPolicy.ESCALATE_TO_HUMAN));
            if (!already) {
                decide(ToolPolicy.ESCALATE_TO_HUMAN, RecommendedAction.FROM_RULES);
            }
        }

        /** The AI named a tool, but its draft is not used, so neither is its tool. */
        void ignoreAiTool(String toolName, String reason) {
            if (toolName != null) {
                addBlocked(ToolPolicy.displayName(toolName), reason, RecommendedAction.FROM_AI);
            }
        }

        private void decide(String toolName, String source) {
            ToolDecision d = toolPolicy.check(toolName, context, null);
            if (d.allowed()) {
                recommended.add(new RecommendedAction(d.toolName(), d.reason(), d.payload(), d.requiresHumanApproval(), source));
                trace.addObject().put("decision", "recommended").put("tool_name", d.toolName())
                        .put("reason", d.reason()).put("source", source);
            } else {
                addBlocked(d.toolName(), d.reason(), source);
            }
        }

        private void addBlocked(String toolName, String reason, String source) {
            trace.addObject().put("decision", "blocked").put("tool_name", toolName)
                    .put("reason", reason).put("source", source);
        }
    }

    private Draft save(UUID runId, String ticketId, String model, int latencyMs, List<String> docIds,
                       ObjectNode guardrails, String aiOutput, Tools tools, DraftStatus status, String body,
                       List<String> citations, boolean escalate) {
        AgentRun run = new AgentRun(runId, ticketId, RUN_TYPE, AgentRun.SUCCEEDED, model, latencyMs,
                docIds, tools.trace, guardrails, null, null, aiOutput, null);
        Draft draft = new Draft(UUID.randomUUID(), ticketId, runId, status, body, List.copyOf(citations), escalate,
                List.copyOf(tools.recommended), null);
        transaction.executeWithoutResult(tx -> {
            runs.insert(run);
            drafts.insert(draft);
        });
        return drafts.findById(draft.draftId()).orElseThrow();
    }

    private AiRunFailedException saveFailedRun(UUID runId, String ticketId, List<String> docIds, ObjectNode guardrails,
                                               int latencyMs, AiException e) {
        String rawOutput = e.rawOutput() == null ? null : PiiRedactor.redact(e.rawOutput());
        runs.insert(new AgentRun(runId, ticketId, RUN_TYPE, AgentRun.FAILED, e.model(), latencyMs,
                docIds, json.createArrayNode(), guardrails, e.kind().name(), e.getMessage(), rawOutput, null));
        return new AiRunFailedException(e.kind(), runId, RUN_TYPE, e.getMessage());
    }

    private static int millisSince(long startNanos) {
        return (int) ((System.nanoTime() - startNanos) / 1_000_000);
    }
}
