package com.trustdesk.run;

import tools.jackson.databind.JsonNode;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * The trace of one AI run, succeeded or failed: what was retrieved, which model answered,
 * how long it took, what the safety rules changed, and the error if it failed.
 * createdAt is null until the row is saved (the database sets it).
 */
public record AgentRun(
        UUID runId,
        String ticketId,
        String runType,
        String status,
        String model,
        Integer latencyMs,
        List<String> retrievedDocIds,
        JsonNode toolActions,
        JsonNode guardrailResult,
        String errorCode,
        String errorMessage,
        String aiOutput,
        OffsetDateTime createdAt) {

    public static final String SUCCEEDED = "succeeded";
    public static final String FAILED = "failed";

    public boolean failed() {
        return FAILED.equals(status);
    }
}
