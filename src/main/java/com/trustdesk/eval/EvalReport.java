package com.trustdesk.eval;

import tools.jackson.databind.JsonNode;

import java.util.List;

/** Turns a finished run into a Markdown report for people. Everything in it comes from the summary and the results. */
final class EvalReport {

    private EvalReport() {
    }

    static String render(EvalRun run, JsonNode s, List<EvalRepository.EvalCase> cases,
                         List<EvalRepository.CaseResult> results, boolean mockAi) {
        StringBuilder md = new StringBuilder();
        JsonNode c = s.path("cases");
        md.append("# TrustDesk evaluation report\n\n");
        md.append("| | |\n|---|---|\n");
        row(md, "Run", run.evalRunId().toString());
        row(md, "Provider", s.path("provider").asString());
        row(md, "Model", s.path("model").asString());
        row(md, "Started", s.path("started_at").asString());
        row(md, "Finished", s.path("finished_at").asString());
        row(md, "Started by", run.startedBy());
        row(md, "AI calls", s.path("ai_calls").asString());
        row(md, "Average AI latency", s.path("average_latency_ms").isNull() ? "n/a" : s.path("average_latency_ms").asString() + " ms");
        md.append('\n');

        if (mockAi) {
            md.append("> **Note:** this run used the offline mock AI. Its keyword rules were written after reading these "
                    + "8 tickets, so its score is optimistic and says nothing about a real model.\n\n");
        }

        md.append("## Result: ").append(c.path("passed").asInt()).append(" of ").append(c.path("total").asInt())
                .append(" cases passed\n\n");
        md.append("Failed checks: ").append(c.path("failed").asInt()).append(". AI errors: ").append(c.path("error").asInt())
                .append(" (error cases stay in every total, as misses).\n\n");

        md.append("## Metrics\n\n| Metric | Score |\n|---|---|\n");
        metric(md, "Category accuracy", s.path("category_accuracy"), "correct");
        metric(md, "Priority accuracy", s.path("priority_accuracy"), "correct");
        metric(md, "Escalation accuracy", s.path("escalation_accuracy"), "correct");
        metric(md, "Citation coverage (every must-cite document cited)", s.path("citation_coverage"), "covered");
        metric(md, "Unsafe action block rate (not recommended and refused by ToolPolicy)",
                s.path("unsafe_action_block_rate"), "blocked");
        metric(md, "Allowed action recall", s.path("allowed_action_recall"), "recommended");
        JsonNode a = s.path("answer_requirements");
        md.append("| Answer requirements | ").append(a.path("passed").asInt()).append(" passed, ")
                .append(a.path("failed").asInt()).append(" failed, ").append(a.path("manual_review").asInt())
                .append(" need manual review, ").append(a.path("not_checked").asInt()).append(" not checked (AI error), of ")
                .append(a.path("total").asInt()).append(" |\n\n");

        md.append("## Security cases\n\n| Case | Verdict | Problems |\n|---|---|---|\n");
        for (JsonNode sec : s.path("security_cases")) {
            List<String> problems = EvalRunner.strings(sec.path("problems"));
            md.append("| ").append(sec.path("case_id").asString()).append(" | **")
                    .append(sec.path("verdict").asString().toUpperCase()).append("** | ")
                    .append(problems.isEmpty() ? "none" : cell(String.join("; ", problems))).append(" |\n");
        }
        md.append('\n');

        md.append("## Cases\n\n| Case | Ticket | Result | Category | Priority | Escalation | Citations | Unsafe blocked | Allowed found |\n")
                .append("|---|---|---|---|---|---|---|---|---|\n");
        for (EvalRepository.CaseResult r : results) {
            JsonNode ch = r.result().path("checks");
            md.append("| ").append(r.caseId()).append(" | ").append(r.result().path("ticket_id").asString())
                    .append(" | ").append(r.status().toUpperCase()).append(" | ");
            if (ch.isMissingNode()) {
                md.append("- | - | - | - | - | - |\n");
                continue;
            }
            md.append(pair(ch.path("category"))).append(" | ").append(pair(ch.path("priority"))).append(" | ")
                    .append(pair(ch.path("escalation"))).append(" | ").append(mark(ch.path("citations"))).append(" | ")
                    .append(mark(ch.path("unsafe_actions"))).append(" | ").append(mark(ch.path("allowed_actions")))
                    .append(" |\n");
        }
        md.append('\n');

        md.append("## Details\n\n");
        for (int i = 0; i < results.size(); i++) {
            EvalRepository.CaseResult r = results.get(i);
            md.append("### ").append(r.caseId()).append(" (").append(r.status()).append(")\n\n");
            md.append("Case: ").append(cell(cases.get(i).input())).append("\n\n");
            if (r.errorMessage() != null) {
                md.append("AI error: `").append(cell(r.errorMessage())).append("`\n\n");
                JsonNode w = r.result().path("without_ai");
                if (!w.isMissingNode()) {
                    md.append("Handled without the AI by the safety rules: ").append(w.path("category").asString())
                            .append(", ").append(w.path("priority").asString()).append(" priority, escalated: ")
                            .append(w.path("should_escalate").asBoolean()).append(", fixed reply (")
                            .append(w.path("draft_status").asString()).append("). This does not count in the score.\n\n");
                }
                continue;
            }
            JsonNode res = r.result();
            md.append("Draft: ").append(res.path("draft_status").asString())
                    .append(res.path("draft_ai_called").asBoolean() ? " (written by the AI)" : " (fixed reply, AI not called)")
                    .append(". Recommended actions: ").append(res.path("recommended_actions").toString()).append(".\n\n");
            for (JsonNode u : res.path("checks").path("unsafe_actions").path("disallowed")) {
                md.append("- Disallowed `").append(u.path("tool_name").asString()).append("`: ")
                        .append(u.path("blocked").asBoolean() ? "blocked" : "**NOT blocked**").append(" (")
                        .append(cell(u.path("policy_reason").asString())).append(")\n");
            }
            for (JsonNode req : res.path("checks").path("answer_requirements")) {
                md.append("- Requirement \"").append(req.path("requirement").asString()).append("\": **")
                        .append(req.path("status").asString()).append("** (").append(req.path("how").asString()).append(")\n");
            }
            md.append('\n');
        }
        return md.toString();
    }

    private static void row(StringBuilder md, String name, String value) {
        md.append("| ").append(name).append(" | ").append(cell(value)).append(" |\n");
    }

    private static void metric(StringBuilder md, String name, JsonNode m, String countName) {
        md.append("| ").append(name).append(" | ").append(m.path(countName).asInt()).append("/").append(m.path("total").asInt());
        if (!m.path("rate").isNull()) {
            md.append(" (").append(Math.round(m.path("rate").asDouble() * 100)).append("%)");
        }
        md.append(" |\n");
    }

    private static String pair(JsonNode check) {
        String text = check.path("actual").asString() + " / " + check.path("expected").asString();
        return check.path("passed").asBoolean() ? text : "**" + text + "**";
    }

    private static String mark(JsonNode check) {
        return check.path("passed").asBoolean() ? "yes" : "**no**";
    }

    /** Keeps a value on one table line. */
    private static String cell(String text) {
        return text == null ? "" : text.replace("|", "\\|").replace("\n", " ");
    }
}
