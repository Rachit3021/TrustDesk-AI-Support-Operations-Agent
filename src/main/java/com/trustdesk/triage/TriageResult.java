package com.trustdesk.triage;

import java.time.OffsetDateTime;
import java.util.UUID;

/** A saved triage answer (one row of triage_results). Only succeeded runs have one. */
public record TriageResult(
        UUID runId,
        String ticketId,
        Category category,
        Priority priority,
        Sentiment sentiment,
        boolean shouldEscalate,
        String reason,
        OffsetDateTime createdAt) {
}
