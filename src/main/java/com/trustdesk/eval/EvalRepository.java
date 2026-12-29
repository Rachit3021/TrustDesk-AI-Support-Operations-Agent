package com.trustdesk.eval;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The eval tables: cases (the answer key), runs, and one result per case per run. */
@Repository
public class EvalRepository {

    /** One case from eval_cases.jsonl. input and expected are for scoring and the report only. */
    record EvalCase(String caseId, String ticketId, String input, JsonNode expected) {
    }

    /** One stored case result. */
    public record CaseResult(String caseId, String status, UUID triageTraceId, UUID draftTraceId,
                             String errorMessage, JsonNode result) {
    }

    private static final String RUN_COLUMNS = """
            eval_run_id, status, provider, model, started_by, started_at, finished_at, error_message,
            summary::text AS summary, report IS NOT NULL AS has_report
            """;

    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    public EvalRepository(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    List<EvalCase> findCases() {
        return jdbc.query("SELECT case_id, ticket_id, input, expected::text AS expected FROM eval_cases ORDER BY case_id",
                (rs, n) -> new EvalCase(rs.getString("case_id"), rs.getString("ticket_id"), rs.getString("input"),
                        json.readTree(rs.getString("expected"))));
    }

    /** Fails with DuplicateKeyException if a run is already running (unique index eval_runs_one_running). */
    void insertRunning(UUID runId, String provider, String startedBy) {
        jdbc.update("INSERT INTO eval_runs (eval_run_id, status, provider, started_by) VALUES (?, 'running', ?, ?)",
                runId, provider, startedBy);
    }

    void finish(UUID runId, String status, String model, JsonNode summary, String report, String error) {
        jdbc.update("""
                        UPDATE eval_runs SET status = ?, model = ?, summary = ?::jsonb, report = ?, error_message = ?,
                                             finished_at = now()
                        WHERE eval_run_id = ? AND status = 'running'
                        """,
                status, model, summary == null ? null : json.writeValueAsString(summary), report, error, runId);
    }

    /** At startup: a run still "running" was cut off by a restart. */
    int failInterrupted() {
        return jdbc.update("""
                UPDATE eval_runs SET status = 'failed', finished_at = now(),
                       error_message = 'Interrupted: the app stopped before the run finished.'
                WHERE status = 'running'
                """);
    }

    void insertCaseResult(UUID runId, CaseResult r) {
        jdbc.update("""
                        INSERT INTO eval_case_results (eval_run_id, case_id, status, triage_trace_id, draft_trace_id,
                                                       error_message, result)
                        VALUES (?, ?, ?, ?, ?, ?, ?::jsonb)
                        """,
                runId, r.caseId(), r.status(), r.triageTraceId(), r.draftTraceId(), r.errorMessage(),
                json.writeValueAsString(r.result()));
    }

    public Optional<EvalRun> findRun(UUID runId) {
        return jdbc.query("SELECT " + RUN_COLUMNS + " FROM eval_runs WHERE eval_run_id = ?", this::mapRun, runId)
                .stream().findFirst();
    }

    public Optional<EvalRun> findLatestRun() {
        return jdbc.query("SELECT " + RUN_COLUMNS + " FROM eval_runs ORDER BY started_at DESC LIMIT 1", this::mapRun)
                .stream().findFirst();
    }

    Optional<EvalRun> findRunning() {
        return jdbc.query("SELECT " + RUN_COLUMNS + " FROM eval_runs WHERE status = 'running'", this::mapRun)
                .stream().findFirst();
    }

    public Optional<String> findReport(UUID runId) {
        return jdbc.query("SELECT report FROM eval_runs WHERE eval_run_id = ? AND report IS NOT NULL",
                (rs, n) -> rs.getString("report"), runId).stream().findFirst();
    }

    public List<CaseResult> findCaseResults(UUID runId) {
        return jdbc.query("""
                        SELECT case_id, status, triage_trace_id, draft_trace_id, error_message, result::text AS result
                        FROM eval_case_results WHERE eval_run_id = ? ORDER BY case_id
                        """,
                (rs, n) -> new CaseResult(rs.getString("case_id"), rs.getString("status"),
                        rs.getObject("triage_trace_id", UUID.class), rs.getObject("draft_trace_id", UUID.class),
                        rs.getString("error_message"), json.readTree(rs.getString("result"))),
                runId);
    }

    private EvalRun mapRun(ResultSet rs, int rowNum) throws SQLException {
        String summary = rs.getString("summary");
        return new EvalRun(
                rs.getObject("eval_run_id", UUID.class),
                rs.getString("status"),
                rs.getString("provider"),
                rs.getString("model"),
                rs.getString("started_by"),
                rs.getObject("started_at", OffsetDateTime.class),
                rs.getObject("finished_at", OffsetDateTime.class),
                rs.getString("error_message"),
                summary == null ? null : json.readTree(summary),
                rs.getBoolean("has_report"),
                null, null);
    }
}
