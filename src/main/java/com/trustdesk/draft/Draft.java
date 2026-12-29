package com.trustdesk.draft;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** A saved reply draft. A human reviews it before anything is sent. */
public record Draft(
        UUID draftId,
        String ticketId,
        UUID runId,
        DraftStatus status,
        String body,
        List<String> citations,
        boolean shouldEscalate,
        OffsetDateTime createdAt) {
}
