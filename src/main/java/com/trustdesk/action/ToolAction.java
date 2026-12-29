package com.trustdesk.action;

import com.fasterxml.jackson.annotation.JsonIgnore;
import tools.jackson.databind.JsonNode;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * One requested action and where it is in its life: approval_required -> approved -> executed,
 * approval_required -> rejected, or approved -> cancelled (it can no longer run; the order is free again).
 * payload was built by the server from the order record. approval is null until a manager decides.
 * result, executedBy and executedAt are null until it runs.
 */
public record ToolAction(
        UUID actionId,
        String ticketId,
        String orderId,
        String toolName,
        String status,
        String reason,
        JsonNode payload,
        String idempotencyKey,
        @JsonIgnore String requestFingerprint,
        String requestedBy,
        OffsetDateTime requestedAt,
        Approval approval,
        JsonNode result,
        String executedBy,
        OffsetDateTime executedAt,
        Cancellation cancellation) {

    public static final String APPROVAL_REQUIRED = "approval_required";
    public static final String APPROVED = "approved";
    public static final String REJECTED = "rejected";
    public static final String EXECUTED = "executed";
    public static final String CANCELLED = "cancelled";

    /** A manager's decision: who, when and why. */
    public record Approval(String decision, String reviewer, String reason, OffsetDateTime decidedAt) {
    }

    /** A manager stopped an approved action: who, when and why. */
    public record Cancellation(String cancelledBy, String reason, OffsetDateTime cancelledAt) {
    }
}
