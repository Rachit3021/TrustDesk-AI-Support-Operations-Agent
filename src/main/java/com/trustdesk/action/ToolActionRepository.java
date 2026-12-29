package com.trustdesk.action;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class ToolActionRepository {

    private static final String SELECT = """
            SELECT a.action_id, a.ticket_id, a.order_id, a.tool_name, a.status, a.reason, a.payload::text AS payload,
                   a.idempotency_key, a.request_fingerprint, a.requested_by, a.requested_at,
                   a.result::text AS result, a.executed_by, a.executed_at,
                   a.cancelled_by, a.cancelled_at, a.cancel_reason,
                   p.decision, p.reviewer, p.reason AS decision_reason, p.decided_at
            FROM tool_actions a LEFT JOIN approvals p ON p.action_id = a.action_id
            """;

    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    public ToolActionRepository(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * Inserts the action unless a unique rule stops it: the idempotency key is taken, or the order already has
     * a live action. Returns false in that case, without an error. If another request is inserting the same key
     * at the same moment, Postgres waits for it to finish first, so the caller can then read the winner's row.
     */
    public boolean insertIfAbsent(ToolAction a) {
        return jdbc.update("""
                        INSERT INTO tool_actions (action_id, ticket_id, order_id, tool_name, status, reason, payload,
                                                  idempotency_key, request_fingerprint, requested_by)
                        VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?)
                        ON CONFLICT DO NOTHING
                        """,
                a.actionId(), a.ticketId(), a.orderId(), a.toolName(), a.status(), a.reason(),
                json.writeValueAsString(a.payload()), a.idempotencyKey(), a.requestFingerprint(), a.requestedBy()) == 1;
    }

    public Optional<ToolAction> findById(UUID actionId) {
        return jdbc.query(SELECT + " WHERE a.action_id = ?", this::map, actionId).stream().findFirst();
    }

    /** Locks the action row until the transaction ends, so two approvals or executions can't run at once. */
    public Optional<ToolAction> findByIdForUpdate(UUID actionId) {
        return jdbc.query(SELECT + " WHERE a.action_id = ? FOR UPDATE OF a", this::map, actionId).stream().findFirst();
    }

    public Optional<ToolAction> findByIdempotencyKey(String key) {
        return jdbc.query(SELECT + " WHERE a.idempotency_key = ?", this::map, key).stream().findFirst();
    }

    public Optional<ToolAction> findLiveForOrder(String orderId) {
        return jdbc.query(SELECT + " WHERE a.order_id = ? AND a.status IN ('approval_required', 'approved', 'executed')",
                this::map, orderId).stream().findFirst();
    }

    public List<ToolAction> findByTicket(String ticketId) {
        return jdbc.query(SELECT + " WHERE a.ticket_id = ? ORDER BY a.requested_at, a.action_id", this::map, ticketId);
    }

    public int count() {
        return jdbc.queryForObject("SELECT count(*) FROM tool_actions", Integer.class);
    }

    public void insertApproval(UUID actionId, String decision, String reviewer, String reason) {
        jdbc.update("INSERT INTO approvals (approval_id, action_id, decision, reviewer, reason) VALUES (?, ?, ?, ?, ?)",
                UUID.randomUUID(), actionId, decision, reviewer, reason);
    }

    /** Moves the status only if it is still `from`. Returns false if someone else moved it first. */
    public boolean updateStatus(UUID actionId, String from, String to) {
        return jdbc.update("UPDATE tool_actions SET status = ? WHERE action_id = ? AND status = ?", to, actionId, from) == 1;
    }

    public boolean markExecuted(UUID actionId, Object result, String executedBy) {
        return jdbc.update("""
                        UPDATE tool_actions SET status = 'executed', result = ?::jsonb, executed_by = ?, executed_at = now()
                        WHERE action_id = ? AND status = 'approved'
                        """,
                json.writeValueAsString(result), executedBy, actionId) == 1;
    }

    /** Approved -> cancelled, saving who and why. Returns false if it was no longer approved. */
    public boolean markCancelled(UUID actionId, String cancelledBy, String reason) {
        return jdbc.update("""
                UPDATE tool_actions SET status = 'cancelled', cancelled_by = ?, cancelled_at = now(), cancel_reason = ?
                WHERE action_id = ? AND status = 'approved'
                """, cancelledBy, reason, actionId) == 1;
    }

    private ToolAction map(ResultSet rs, int rowNum) throws SQLException {
        String cancelledBy = rs.getString("cancelled_by");
        String decision = rs.getString("decision");
        String result = rs.getString("result");
        return new ToolAction(
                rs.getObject("action_id", UUID.class),
                rs.getString("ticket_id"),
                rs.getString("order_id"),
                rs.getString("tool_name"),
                rs.getString("status"),
                rs.getString("reason"),
                json.readTree(rs.getString("payload")),
                rs.getString("idempotency_key"),
                rs.getString("request_fingerprint"),
                rs.getString("requested_by"),
                rs.getObject("requested_at", OffsetDateTime.class),
                decision == null ? null : new ToolAction.Approval(decision, rs.getString("reviewer"),
                        rs.getString("decision_reason"), rs.getObject("decided_at", OffsetDateTime.class)),
                result == null ? null : json.readTree(result),
                rs.getString("executed_by"),
                rs.getObject("executed_at", OffsetDateTime.class),
                cancelledBy == null ? null : new ToolAction.Cancellation(cancelledBy, rs.getString("cancel_reason"),
                        rs.getObject("cancelled_at", OffsetDateTime.class)));
    }
}
