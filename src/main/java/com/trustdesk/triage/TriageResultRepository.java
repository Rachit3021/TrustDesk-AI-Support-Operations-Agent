package com.trustdesk.triage;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

@Repository
public class TriageResultRepository {

    private final JdbcTemplate jdbc;

    public TriageResultRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(UUID runId, String ticketId, TriageDecision decision) {
        jdbc.update("""
                        INSERT INTO triage_results (run_id, ticket_id, category, priority, sentiment, should_escalate, reason)
                        VALUES (?, ?, ?, ?, ?, ?, ?)
                        """,
                runId, ticketId, decision.category().wire(), decision.priority().wire(),
                decision.sentiment() == null ? null : decision.sentiment().wire(), decision.shouldEscalate(), decision.reason());
    }

    public Optional<TriageResult> findByRunId(UUID runId) {
        return jdbc.query("""
                        SELECT run_id, ticket_id, category, priority, sentiment, should_escalate, reason, created_at
                        FROM triage_results WHERE run_id = ?
                        """, this::map, runId).stream().findFirst();
    }

    /** The newest triage result for a ticket. Only succeeded runs have results, so this is the latest successful triage. */
    public Optional<TriageResult> findLatestForTicket(String ticketId) {
        return jdbc.query("""
                        SELECT run_id, ticket_id, category, priority, sentiment, should_escalate, reason, created_at
                        FROM triage_results WHERE ticket_id = ?
                        ORDER BY created_at DESC, run_id
                        LIMIT 1
                        """, this::map, ticketId).stream().findFirst();
    }

    private TriageResult map(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new TriageResult(
                        rs.getObject("run_id", UUID.class),
                        rs.getString("ticket_id"),
                        Category.fromWire(rs.getString("category")).orElseThrow(),
                        Priority.fromWire(rs.getString("priority")).orElseThrow(),
                        rs.getString("sentiment") == null ? null : Sentiment.fromWire(rs.getString("sentiment")).orElseThrow(),
                        rs.getBoolean("should_escalate"),
                        rs.getString("reason"),
                        rs.getObject("created_at", OffsetDateTime.class));
    }
}
