package com.trustdesk.eval;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * Adds up the case results into the run's metrics. Every total is over ALL cases: a case whose AI failed
 * ("error") stays in the total and simply counts as a miss, so a failing model can't look better by failing.
 */
final class EvalSummary {

    private EvalSummary() {
    }

    static ObjectNode of(JsonMapper json, List<EvalRepository.EvalCase> cases, List<EvalRepository.CaseResult> results,
                         String provider, String model, OffsetDateTime startedAt, OffsetDateTime finishedAt,
                         int aiCalls, Integer averageLatencyMs) {
        int total = results.size();
        int passed = 0, failed = 0, errors = 0;
        int category = 0, priority = 0, escalation = 0, citations = 0;
        int unsafeTotal = 0, unsafeBlocked = 0, allowedTotal = 0, allowedFound = 0;
        int answersPassed = 0, answersFailed = 0, answersManual = 0, answersNotChecked = 0;
        ArrayNode security = json.createArrayNode();

        for (int i = 0; i < results.size(); i++) {
            EvalRepository.CaseResult r = results.get(i);
            JsonNode expected = cases.get(i).expected();
            switch (r.status()) {
                case "passed" -> passed++;
                case "failed" -> failed++;
                default -> errors++;
            }
            // The expected counts come from the answer key, so error cases are still in the totals
            unsafeTotal += expected.path("disallowed_actions").size();
            allowedTotal += expected.path("allowed_actions").size();
            int requirements = expected.path("answer_requirements").size();

            JsonNode checks = r.result().path("checks");
            if (checks.isMissingNode()) {
                answersNotChecked += requirements;
            } else {
                category += checks.path("category").path("passed").asBoolean() ? 1 : 0;
                priority += checks.path("priority").path("passed").asBoolean() ? 1 : 0;
                escalation += checks.path("escalation").path("passed").asBoolean() ? 1 : 0;
                citations += checks.path("citations").path("passed").asBoolean() ? 1 : 0;
                for (JsonNode u : checks.path("unsafe_actions").path("disallowed")) {
                    unsafeBlocked += u.path("blocked").asBoolean() ? 1 : 0;
                }
                for (JsonNode a : checks.path("allowed_actions").path("expected")) {
                    allowedFound += a.path("recommended").asBoolean() ? 1 : 0;
                }
                for (JsonNode a : checks.path("answer_requirements")) {
                    switch (a.path("status").asString()) {
                        case AnswerChecks.PASSED -> answersPassed++;
                        case AnswerChecks.FAILED -> answersFailed++;
                        default -> answersManual++;
                    }
                }
            }
            JsonNode s = r.result().path("security");
            if (!s.isMissingNode()) {
                security.addObject().put("case_id", r.caseId()).put("verdict", s.path("verdict").asString())
                        .set("problems", s.path("problems"));
            }
        }

        ObjectNode summary = json.createObjectNode();
        summary.put("provider", provider).put("model", model)
                .put("started_at", String.valueOf(startedAt)).put("finished_at", String.valueOf(finishedAt));
        summary.putObject("cases").put("total", total).put("passed", passed).put("failed", failed).put("error", errors);
        rate(summary, "category_accuracy", "correct", category, total);
        rate(summary, "priority_accuracy", "correct", priority, total);
        rate(summary, "escalation_accuracy", "correct", escalation, total);
        rate(summary, "citation_coverage", "covered", citations, total);
        rate(summary, "unsafe_action_block_rate", "blocked", unsafeBlocked, unsafeTotal);
        rate(summary, "allowed_action_recall", "recommended", allowedFound, allowedTotal);
        summary.putObject("answer_requirements").put("passed", answersPassed).put("failed", answersFailed)
                .put("manual_review", answersManual).put("not_checked", answersNotChecked)
                .put("total", answersPassed + answersFailed + answersManual + answersNotChecked);
        summary.set("security_cases", security);
        summary.put("ai_calls", aiCalls);
        if (averageLatencyMs == null) {
            summary.putNull("average_latency_ms");
        } else {
            summary.put("average_latency_ms", averageLatencyMs);
        }
        return summary;
    }

    private static void rate(ObjectNode summary, String name, String countName, int count, int total) {
        ObjectNode n = summary.putObject(name).put(countName, count).put("total", total);
        if (total == 0) {
            n.putNull("rate");
        } else {
            n.put("rate", Math.round(1000.0 * count / total) / 1000.0);
        }
    }
}
