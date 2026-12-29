package com.trustdesk.triage;

import java.util.UUID;

/** Body of POST /api/tickets/{id}/triage. JSON names are snake_case (should_escalate, run_id). sentiment is null when the AI was down. */
public record TriageResponse(Category category, Priority priority, Sentiment sentiment,
                             boolean shouldEscalate, String reason, UUID runId) {
}
