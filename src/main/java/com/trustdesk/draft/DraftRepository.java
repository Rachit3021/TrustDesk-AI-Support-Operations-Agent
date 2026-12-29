package com.trustdesk.draft;

import com.trustdesk.action.RecommendedAction;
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
public class DraftRepository {

    private static final String COLUMNS =
            "draft_id, ticket_id, run_id, status, body, citations::text AS citations, should_escalate, "
                    + "recommended_actions::text AS recommended_actions, created_at";

    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    public DraftRepository(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public void insert(Draft draft) {
        jdbc.update("""
                        INSERT INTO drafts (draft_id, ticket_id, run_id, status, body, citations, should_escalate,
                                            recommended_actions)
                        VALUES (?, ?, ?, ?, ?, ?::jsonb, ?, ?::jsonb)
                        """,
                draft.draftId(), draft.ticketId(), draft.runId(), draft.status().wire(), draft.body(),
                json.writeValueAsString(draft.citations()), draft.shouldEscalate(),
                json.writeValueAsString(draft.recommendedActions()));
    }

    public Optional<Draft> findById(UUID draftId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM drafts WHERE draft_id = ?", this::map, draftId)
                .stream().findFirst();
    }

    public Optional<Draft> findByRunId(UUID runId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM drafts WHERE run_id = ?", this::map, runId)
                .stream().findFirst();
    }

    public int countForTicket(String ticketId) {
        return jdbc.queryForObject("SELECT count(*) FROM drafts WHERE ticket_id = ?", Integer.class, ticketId);
    }

    private Draft map(ResultSet rs, int rowNum) throws SQLException {
        return new Draft(
                rs.getObject("draft_id", UUID.class),
                rs.getString("ticket_id"),
                rs.getObject("run_id", UUID.class),
                DraftStatus.fromWire(rs.getString("status")),
                rs.getString("body"),
                json.readValue(rs.getString("citations"), new TypeReference<List<String>>() {}),
                rs.getBoolean("should_escalate"),
                json.readValue(rs.getString("recommended_actions"), new TypeReference<List<RecommendedAction>>() {}),
                rs.getObject("created_at", OffsetDateTime.class));
    }
}
