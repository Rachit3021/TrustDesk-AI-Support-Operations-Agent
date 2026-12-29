package com.trustdesk.eval;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.JsonNode;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * One evaluation run: running, then succeeded (every case was tried, some may have failed) or failed
 * (the run itself broke, or a restart cut it off). summary is null until it finishes. cases is filled in
 * only for GET /api/eval-runs/{id}, together with caseCount (how many cases there are, for a progress bar).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record EvalRun(UUID evalRunId, String status, String provider, String model, String startedBy,
                      OffsetDateTime startedAt, OffsetDateTime finishedAt, String errorMessage, JsonNode summary,
                      boolean hasReport, Integer caseCount, List<EvalRepository.CaseResult> cases) {

    public static final String RUNNING = "running";
    public static final String SUCCEEDED = "succeeded";
    public static final String FAILED = "failed";

    EvalRun withCases(int caseCount, List<EvalRepository.CaseResult> results) {
        return new EvalRun(evalRunId, status, provider, model, startedBy, startedAt, finishedAt, errorMessage, summary,
                hasReport, caseCount, results);
    }
}
