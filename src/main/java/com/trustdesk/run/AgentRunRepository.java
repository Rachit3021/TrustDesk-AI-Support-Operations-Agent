package com.trustdesk.run;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class AgentRunRepository {

    /** Raw model output is kept for debugging, but capped so one bad reply can't bloat the table. */
    static final int MAX_AI_OUTPUT = 8000;

    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    public AgentRunRepository(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public void insert(AgentRun run) {
        jdbc.update("""
                        INSERT INTO agent_runs (run_id, ticket_id, run_type, status, model, latency_ms,
                                                retrieved_doc_ids, tool_actions, guardrail_result,
                                                error_code, error_message, ai_output)
                        VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?::jsonb, ?, ?, ?)
                        """,
                run.runId(), run.ticketId(), run.runType(), run.status(), run.model(), run.latencyMs(),
                json.writeValueAsString(run.retrievedDocIds()),
                json.writeValueAsString(run.toolActions()),
                json.writeValueAsString(run.guardrailResult()),
                run.errorCode(), run.errorMessage(), cap(run.aiOutput()));
    }

    private static final String SELECT = """
            SELECT run_id, ticket_id, run_type, status, model, latency_ms,
                   retrieved_doc_ids::text AS retrieved_doc_ids, tool_actions::text AS tool_actions,
                   guardrail_result::text AS guardrail_result, error_code, error_message, ai_output, created_at
            FROM agent_runs
            """;

    public Optional<AgentRun> findById(UUID runId) {
        return jdbc.query(SELECT + "WHERE run_id = ?", this::map, runId).stream().findFirst();
    }

    /** The ticket's own runs of one type, newest first. */
    public List<AgentRun> findRecent(String ticketId, String runType, int limit) {
        return jdbc.query(SELECT + "WHERE ticket_id = ? AND run_type = ? ORDER BY created_at DESC, run_id LIMIT ?",
                this::map, ticketId, runType, limit);
    }

    private AgentRun map(ResultSet rs, int rowNum) throws SQLException {
        return new AgentRun(
                rs.getObject("run_id", UUID.class),
                rs.getString("ticket_id"),
                rs.getString("run_type"),
                rs.getString("status"),
                rs.getString("model"),
                rs.getObject("latency_ms", Integer.class),
                json.readValue(rs.getString("retrieved_doc_ids"), new TypeReference<List<String>>() {}),
                json.readTree(rs.getString("tool_actions")),
                json.readTree(rs.getString("guardrail_result")),
                rs.getString("error_code"),
                rs.getString("error_message"),
                rs.getString("ai_output"),
                rs.getObject("created_at", OffsetDateTime.class));
    }

    private static String cap(String text) {
        return text == null || text.length() <= MAX_AI_OUTPUT ? text : text.substring(0, MAX_AI_OUTPUT);
    }
}
