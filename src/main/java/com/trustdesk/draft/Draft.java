package com.trustdesk.draft;

import com.trustdesk.action.RecommendedAction;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * A saved reply draft. A human reviews it before anything is sent.
 * recommendedActions are only suggestions the tool rules allowed; nothing has been created or run.
 */
public record Draft(
        UUID draftId,
        String ticketId,
        UUID runId,
        DraftStatus status,
        String body,
        List<String> citations,
        boolean shouldEscalate,
        List<RecommendedAction> recommendedActions,
        OffsetDateTime createdAt) {
}
