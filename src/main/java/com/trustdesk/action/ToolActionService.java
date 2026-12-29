package com.trustdesk.action;

import com.trustdesk.auth.AuthUser;
import com.trustdesk.draft.TriageRequiredException;
import com.trustdesk.ticket.Ticket;
import com.trustdesk.ticket.TicketNotFoundException;
import com.trustdesk.ticket.TicketRepository;
import com.trustdesk.triage.TriageResult;
import com.trustdesk.triage.TriageResultRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Approval-gated actions. Only people start them; drafting and triage never call this class.
 *
 * request  -> approval_required   (rules checked, payload built from the order, idempotency key stored)
 * approve  -> approved            (managers only, not the person who asked)
 * reject   -> rejected
 * cancel   -> cancelled           (managers only, approved actions that can no longer run; frees the order)
 * execute  -> executed            (only when approved; the rules are checked again; the result is simulated)
 *
 * Safety comes from the database, not from timing: the idempotency key is UNIQUE, an order can have only
 * one live action (partial unique index), and approve/execute lock the row (SELECT ... FOR UPDATE).
 */
@Service
public class ToolActionService {

    /** The only tools a person can request as an action in this step. */
    public static final Set<String> ACTIONABLE = Set.of(ToolPolicy.CREATE_REPLACEMENT_ORDER, ToolPolicy.START_REFUND_REVIEW);

    static final int MAX_REASON_LENGTH = 500;
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9._:-]{8,100}");

    public record CreateRequest(String ticketId, String toolName, String reason, String idempotencyKey) {
    }

    /** created is false when the same request was sent again and the existing action is returned. */
    public record Outcome(ToolAction action, boolean created) {
    }

    private final TicketRepository tickets;
    private final TriageResultRepository triageResults;
    private final ToolPolicy policy;
    private final ToolActionRepository actions;
    private final SimulatedExecutor executor;
    private final TransactionTemplate transaction;

    public ToolActionService(TicketRepository tickets, TriageResultRepository triageResults, ToolPolicy policy,
                             ToolActionRepository actions, SimulatedExecutor executor, TransactionTemplate transaction) {
        this.tickets = tickets;
        this.triageResults = triageResults;
        this.policy = policy;
        this.actions = actions;
        this.executor = executor;
        this.transaction = transaction;
    }

    // ------------------------------------------------------------------ request

    public Outcome request(CreateRequest req, AuthUser user) {
        String ticketId = required(req.ticketId(), "ticket_id");
        String toolName = required(req.toolName(), "tool_name");
        String reason = reason(req.reason());
        String key = required(req.idempotencyKey(), "idempotency_key");
        if (!IDEMPOTENCY_KEY.matcher(key).matches()) {
            throw badRequest("idempotency_key must be 8 to 100 letters, digits or . _ : -");
        }
        if (!ACTIONABLE.contains(toolName)) {
            throw new ToolActionException(HttpStatus.BAD_REQUEST, "Tool not available",
                    "Only " + String.join(" and ", ACTIONABLE.stream().sorted().toList())
                            + " can be requested as actions.", Map.of("tool_name", toolName));
        }
        String fingerprint = fingerprint(ticketId, toolName, reason);

        // A retry with the same key: return what is already there, or refuse a different request
        var existing = actions.findByIdempotencyKey(key);
        if (existing.isPresent()) {
            return replay(existing.get(), fingerprint);
        }

        Ticket ticket = tickets.findTicket(ticketId).orElseThrow(() -> new TicketNotFoundException(ticketId));
        TriageResult triage = triageResults.findLatestForTicket(ticketId)
                .orElseThrow(() -> new TriageRequiredException(ticketId));
        ToolDecision decision = policy.check(toolName, policy.contextFor(ticket, triage.category()), reason);
        if (!decision.allowed()) {
            throw blocked(decision);
        }

        ObjectNode payload = decision.payload().deepCopy();
        payload.put("idempotency_key", key);
        ToolAction action = new ToolAction(UUID.randomUUID(), ticketId, ticket.orderId(), toolName,
                ToolAction.APPROVAL_REQUIRED, reason, payload, key, fingerprint, user.name(),
                null, null, null, null, null, null);
        if (actions.insertIfAbsent(action)) {
            return new Outcome(actions.findById(action.actionId()).orElseThrow(), true);
        }

        // A unique rule stopped the insert. Either the key was taken a moment ago (a concurrent retry),
        // or this order already has a live action.
        existing = actions.findByIdempotencyKey(key);
        if (existing.isPresent()) {
            return replay(existing.get(), fingerprint);
        }
        ToolAction live = actions.findLiveForOrder(ticket.orderId()).orElse(null);
        throw new ToolActionException(HttpStatus.CONFLICT, "Order already has an action",
                "Order " + ticket.orderId() + " already has a live action. Reject or cancel it before asking for another.",
                live == null ? Map.of("order_id", ticket.orderId())
                        : Map.of("order_id", ticket.orderId(), "live_action_id", live.actionId(),
                        "live_action_status", live.status()));
    }

    private Outcome replay(ToolAction existing, String fingerprint) {
        if (!existing.requestFingerprint().equals(fingerprint)) {
            throw new ToolActionException(HttpStatus.CONFLICT, "Idempotency key reused",
                    "This idempotency key was already used for a different request. Use a new key for a new request.",
                    Map.of("action_id", existing.actionId()));
        }
        return new Outcome(existing, false);
    }

    // ------------------------------------------------------------------ approve / reject

    public ToolAction approve(UUID actionId, String reason, AuthUser user) {
        return decide(actionId, ToolAction.APPROVED, reason, user);
    }

    public ToolAction reject(UUID actionId, String reason, AuthUser user) {
        return decide(actionId, ToolAction.REJECTED, reason, user);
    }

    private ToolAction decide(UUID actionId, String decision, String rawReason, AuthUser user) {
        if (!user.isManager()) {
            throw new ToolActionException(HttpStatus.FORBIDDEN, "Manager only",
                    "Only a manager can approve or reject actions.");
        }
        String reason = reason(rawReason);
        transaction.executeWithoutResult(tx -> {
            ToolAction action = actions.findByIdForUpdate(actionId).orElseThrow(() -> notFound(actionId));
            if (!ToolAction.APPROVAL_REQUIRED.equals(action.status())) {
                throw new ToolActionException(HttpStatus.CONFLICT, "Already decided",
                        "The action is " + action.status() + ", not waiting for approval.",
                        Map.of("action_status", action.status()));
            }
            if (ToolAction.APPROVED.equals(decision) && action.requestedBy().equals(user.name())) {
                throw new ToolActionException(HttpStatus.FORBIDDEN, "Second person needed",
                        "You requested this action, so someone else must approve it.");
            }
            actions.insertApproval(actionId, decision, user.name(), reason);
            actions.updateStatus(actionId, ToolAction.APPROVAL_REQUIRED, decision);
        });
        return actions.findById(actionId).orElseThrow();
    }

    // ------------------------------------------------------------------ cancel

    /**
     * Stops an approved action that can no longer run (the rules or the order changed after approval).
     * Without this, the approved action would block its order forever. Saves who, when and why.
     */
    public ToolAction cancel(UUID actionId, String rawReason, AuthUser user) {
        if (!user.isManager()) {
            throw new ToolActionException(HttpStatus.FORBIDDEN, "Manager only", "Only a manager can cancel actions.");
        }
        String reason = reason(rawReason);
        transaction.executeWithoutResult(tx -> {
            ToolAction action = actions.findByIdForUpdate(actionId).orElseThrow(() -> notFound(actionId));
            if (!ToolAction.APPROVED.equals(action.status())) {
                throw new ToolActionException(HttpStatus.CONFLICT, "Not cancellable",
                        "Only an approved action can be cancelled; this one is " + action.status() + "."
                                + (ToolAction.APPROVAL_REQUIRED.equals(action.status()) ? " Reject it instead." : ""),
                        Map.of("action_status", action.status()));
            }
            actions.markCancelled(actionId, user.name(), reason);
        });
        return actions.findById(actionId).orElseThrow();
    }

    // ------------------------------------------------------------------ execute

    /** created is false when the action had already run: the first result is returned again. */
    public Outcome execute(UUID actionId, AuthUser user) {
        return transaction.execute(tx -> {
            // The row lock makes concurrent executes wait here, one at a time
            ToolAction action = actions.findByIdForUpdate(actionId).orElseThrow(() -> notFound(actionId));
            switch (action.status()) {
                case ToolAction.EXECUTED -> {
                    return new Outcome(action, false);
                }
                case ToolAction.REJECTED -> throw new ToolActionException(HttpStatus.CONFLICT, "Action rejected",
                        "The action was rejected and can't be executed.", Map.of("action_status", action.status()));
                case ToolAction.CANCELLED -> throw new ToolActionException(HttpStatus.CONFLICT, "Action cancelled",
                        "The action was cancelled and can't be executed.", Map.of("action_status", action.status()));
                case ToolAction.APPROVAL_REQUIRED -> throw new ToolActionException(HttpStatus.CONFLICT,
                        "Approval required", "The action must be approved by a manager before it can run.",
                        Map.of("action_status", action.status()));
                default -> {
                    // approved: go on
                }
            }

            // Check the rules again: the ticket's triage or the order may have changed since approval
            Ticket ticket = tickets.findTicket(action.ticketId()).orElseThrow();
            TriageResult triage = triageResults.findLatestForTicket(action.ticketId())
                    .orElseThrow(() -> new TriageRequiredException(action.ticketId()));
            ToolDecision decision = policy.check(action.toolName(), policy.contextFor(ticket, triage.category()),
                    action.reason());
            if (!decision.allowed()) {
                throw new ToolActionException(HttpStatus.UNPROCESSABLE_CONTENT, "Action not allowed",
                        "The rules no longer allow " + decision.toolName() + " for this ticket. Cancel this action.",
                        Map.of("tool_name", decision.toolName(), "blocked_reason", decision.reason()));
            }
            if (!sameOrderFields(decision.payload(), action.payload())) {
                throw new ToolActionException(HttpStatus.UNPROCESSABLE_CONTENT, "Order changed",
                        "The order record changed after approval. Cancel this action and request a new one.");
            }

            ObjectNode result = executor.run(action);
            actions.markExecuted(actionId, result, user.name());
            return new Outcome(actions.findById(actionId).orElseThrow(), true);
        });
    }

    // ------------------------------------------------------------------ read

    public ToolAction get(UUID actionId) {
        return actions.findById(actionId).orElseThrow(() -> notFound(actionId));
    }

    public List<ToolAction> forTicket(String ticketId) {
        tickets.findTicket(ticketId).orElseThrow(() -> new TicketNotFoundException(ticketId));
        return actions.findByTicket(ticketId);
    }

    // ------------------------------------------------------------------ helpers

    /**
     * The approved payload must still match what the order record gives now (ignoring reason and key).
     * Numbers are compared by value: 15999 from the order and 15999.00 read back from JSONB are the same amount.
     */
    private static boolean sameOrderFields(JsonNode fresh, JsonNode approved) {
        ObjectNode a = ((ObjectNode) fresh).deepCopy();
        ObjectNode b = ((ObjectNode) approved).deepCopy();
        for (ObjectNode n : List.of(a, b)) {
            n.remove("reason");
            n.remove("idempotency_key");
        }
        return a.equals(SAME_VALUE, b);
    }

    private static final Comparator<JsonNode> SAME_VALUE = (x, y) -> {
        if (x.isNumber() && y.isNumber()) {
            return x.decimalValue().compareTo(y.decimalValue());
        }
        return x.equals(y) ? 0 : 1;
    };

    private static ToolActionException blocked(ToolDecision decision) {
        return new ToolActionException(HttpStatus.UNPROCESSABLE_CONTENT, "Action not allowed",
                "The rules don't allow " + decision.toolName() + " for this ticket.",
                Map.of("tool_name", decision.toolName(), "blocked_reason", decision.reason()));
    }

    private static ToolActionException notFound(UUID actionId) {
        return new ToolActionException(HttpStatus.NOT_FOUND, "Action not found",
                "No tool action with id '" + actionId + "'.", Map.of("action_id", actionId));
    }

    private static ToolActionException badRequest(String detail) {
        return new ToolActionException(HttpStatus.BAD_REQUEST, "Bad request", detail);
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw badRequest(field + " is required.");
        }
        return value.strip();
    }

    private static String reason(String value) {
        String reason = required(value, "reason");
        if (reason.length() > MAX_REASON_LENGTH) {
            throw badRequest("reason must be at most " + MAX_REASON_LENGTH + " characters.");
        }
        return reason;
    }

    static String fingerprint(String ticketId, String toolName, String reason) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest((ticketId + "\n" + toolName + "\n" + reason).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
